package ru.rubirds.app.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

enum class PhraseEndReason(val label: String) {
    ENGINE_PHRASE_END("engine_phrase_end"),
    FINISH_REQUESTED("finish_requested"),
    SILENCE_TIMEOUT("silence_timeout"),
    NO_SPEECH_TIMEOUT("no_speech_timeout"),
    MAX_DURATION("max_duration"),
    STREAM_END("stream_end"),
    CANCELLED("cancelled"),
    ERROR("error"),
}

data class ListenResult(
    val frame: RecognitionFrame,
    val endReason: PhraseEndReason,
    val engineReason: String,
    val samples: Long,
    val durationMs: Long,
    val rmsPeak: Int,
    val rmsAvg: Int,
    val speechDetected: Boolean,
    val partialEvents: Int,
)

interface PcmFrameSource {
    val name: String
    fun start()
    /** Returns >0 samples read, 0 to retry, -1 for end of stream, < -1 for a read error. */
    fun read(buffer: ShortArray, offset: Int, size: Int): Int
    fun stop()
    fun release()
}

/** Production microphone source: 16 kHz mono PCM16 from VOICE_RECOGNITION. */
class AudioRecordFrameSource(
    private val sampleRate: Int = 16000,
    private val frameSamples: Int = 1600,
) : PcmFrameSource {
    override val name = "AudioRecord(VOICE_RECOGNITION,16000,PCM16,MONO)"
    private var recorder: AudioRecord? = null

    @SuppressLint("MissingPermission")
    override fun start() {
        val minimum = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        check(minimum > 0) { "Микрофон недоступен: minBuffer=$minimum" }
        val bufferBytes = maxOf(minimum, frameSamples * 2 * 4)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferBytes,
        )
        VoiceDiag.log("AUDIO", "AudioRecord created source=$name state=${rec.state} minBuffer=$minimum bufferBytes=$bufferBytes")
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            throw IllegalStateException("AudioRecord не инициализирован (state=${rec.state})")
        }
        try {
            rec.startRecording()
        } catch (e: Throwable) {
            VoiceDiag.log("ERROR", "AudioRecord.startRecording failed: ${e.javaClass.simpleName}: ${e.message}")
            runCatching { rec.release() }
            throw e
        }
        VoiceDiag.log("AUDIO", "AudioRecord started recordingState=${rec.recordingState}")
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            runCatching { rec.release() }
            throw IllegalStateException("AudioRecord не запустился (recordingState=${rec.recordingState})")
        }
        recorder = rec
    }

    override fun read(buffer: ShortArray, offset: Int, size: Int): Int {
        val rec = recorder ?: return -2
        val count = rec.read(buffer, offset, size, AudioRecord.READ_NON_BLOCKING)
        check(count >= 0) { "Ошибка чтения AudioRecord: код $count" }
        return count
    }

    override fun stop() {
        val rec = recorder ?: return
        recorder = null
        runCatching { if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec.stop() }
        VoiceDiag.log("AUDIO", "AudioRecord stopped")
        runCatching { rec.release() }
        VoiceDiag.log("AUDIO", "AudioRecord released")
    }

    override fun release() = stop()
}

data class OfflineMicConfig(
    val sampleRate: Int = 16000,
    val frameSamples: Int = 1600,
    val noSpeechTimeoutMs: Long = 8_000L,
    val silenceAfterSpeechMs: Long = 2_500L,
    val maxPhraseMs: Long = 25_000L,
    val speechRmsThreshold: Int = 350,
)

interface MicClock {
    fun nowMs(): Long
}

object SystemMicClock : MicClock {
    override fun nowMs(): Long = System.nanoTime() / 1_000_000L
}

/**
 * One bounded capture loop with one active recognizer. The global capture gate guarantees
 * that at most one microphone capture is active in the process at any moment.
 */
class OfflineMicrophone(
    private val config: OfflineMicConfig = OfflineMicConfig(),
    private val sourceFactory: (OfflineMicConfig) -> PcmFrameSource = { c -> AudioRecordFrameSource(c.sampleRate, c.frameSamples) },
    private val clock: MicClock = SystemMicClock,
) {
    private val _state = MutableStateFlow<SpeechEngineState>(SpeechEngineState.Idle)
    val state = _state.asStateFlow()

    private val finishRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)

    fun requestFinish() {
        finishRequested.set(true)
    }

    fun requestCancel() {
        cancelRequested.set(true)
    }

    suspend fun listen(
        engine: SpeechRecognitionEngine,
        options: RecognitionOptions = RecognitionOptions(),
        shouldFinish: () -> Boolean = { false },
    ): ListenResult = captureGate.withLock {
        finishRequested.set(false)
        cancelRequested.set(false)
        withContext(Dispatchers.IO) {
            var source: PcmFrameSource? = null
            var session: SpeechRecognitionSession? = null
            var finishCache: RecognitionFrame? = null
            fun finishOnce(): RecognitionFrame {
                finishCache?.let { return it }
                val s = session ?: return RecognitionFrame(phraseEnded = true, endReason = "no_session").also { finishCache = it }
                val frame = runCatching { s.finish() }.onFailure { err ->
                    VoiceDiag.log("ERROR", "session.finish failed: ${err.javaClass.simpleName}: ${err.message}")
                }.getOrElse { RecognitionFrame(phraseEnded = true, endReason = "finish_error") }
                finishCache = frame
                return frame
            }

            _state.value = SpeechEngineState.Preparing
            val startedAt = clock.nowMs()
            var samplesTotal = 0L
            var sqSum = 0.0
            var rmsPeak = 0
            var speechDetected = false
            var partialEvents = 0
            var lastPartial = ""
            var lastCommitted = ""
            var lastActivityAt = startedAt
            var result: ListenResult? = null
            VoiceDiag.log(
                "AUDIO",
                "listen start engine=${engine.engineId} version=${engine.modelVersion} available=${engine.isAvailable()} " +
                    "grammarWords=${options.grammar.size} details=${engine.availabilityDetails()}",
            )
            try {
                engine.initialize()
                currentCoroutineContext().ensureActive()
                // Open the recognizer before starting AudioRecord: building a Vosk grammar recognizer
                // can take noticeable time and the microphone must not lose the first words meanwhile.
                val opened = engine.open(options)
                session = opened
                currentCoroutineContext().ensureActive()
                val src = sourceFactory(config)
                source = src
                VoiceDiag.log("AUDIO", "source=${src.name} starting; engine init ${clock.nowMs() - startedAt}ms")
                src.start()
                _state.value = SpeechEngineState.Listening()
                val frameBuffer = ShortArray(config.frameSamples)
                val audioStartedAt = clock.nowMs()
                lastActivityAt = audioStartedAt
                var lastSamplesAt = audioStartedAt
                var lastPeriodicLogAt = audioStartedAt
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (cancelRequested.get()) throw CancellationException("Голосовой ввод отменён")
                    if (shouldFinish() || finishRequested.get()) {
                        val fin = finishOnce()
                        val now = clock.nowMs()
                        result = ListenResult(
                            frame = fin.copy(phraseEnded = true, endReason = fin.endReason.ifBlank { "finish_requested" }),
                            endReason = PhraseEndReason.FINISH_REQUESTED,
                            engineReason = fin.endReason.ifBlank { "finish_requested" },
                            samples = samplesTotal,
                            durationMs = now - audioStartedAt,
                            rmsPeak = rmsPeak,
                            rmsAvg = averageRms(sqSum, samplesTotal),
                            speechDetected = speechDetected,
                            partialEvents = partialEvents,
                        )
                        VoiceDiag.log(
                            "ASR",
                            "finish requested; flushed final='${fin.finalHypotheses.firstOrNull()?.text.orEmpty()}' " +
                                "partial='${lastPartial}' committed='${lastCommitted}' samples=$samplesTotal",
                        )
                        break
                    }
                    val n = src.read(frameBuffer, 0, config.frameSamples)
                    currentCoroutineContext().ensureActive()
                    if (n < -1) throw IllegalStateException("Ошибка чтения микрофона: код $n")
                    if (n == -1) {
                        val fin = finishOnce()
                        val now = clock.nowMs()
                        result = ListenResult(
                            frame = fin,
                            endReason = PhraseEndReason.STREAM_END,
                            engineReason = fin.endReason.ifBlank { "stream_end" },
                            samples = samplesTotal,
                            durationMs = now - audioStartedAt,
                            rmsPeak = rmsPeak,
                            rmsAvg = averageRms(sqSum, samplesTotal),
                            speechDetected = speechDetected,
                            partialEvents = partialEvents,
                        )
                        VoiceDiag.log("ASR", "stream end; flushed final='${fin.finalHypotheses.firstOrNull()?.text.orEmpty()}' samples=$samplesTotal")
                        break
                    }
                    if (n == 0) {
                        check(clock.nowMs() - lastSamplesAt < config.noSpeechTimeoutMs) {
                            "Микрофон не передаёт аудио: source=${src.name}, samples=$samplesTotal"
                        }
                        delay(10L)
                        continue
                    }
                    lastSamplesAt = clock.nowMs()
                    if (n > config.frameSamples) throw IllegalStateException("Некорректный размер кадра PCM: $n")

                    var frameSq = 0.0
                    for (i in 0 until n) {
                        val v = frameBuffer[i].toDouble()
                        frameSq += v * v
                    }
                    val frameRms = sqrt(frameSq / n).toInt()
                    samplesTotal += n
                    sqSum += frameSq
                    if (frameRms > rmsPeak) rmsPeak = frameRms
                    if (frameRms >= config.speechRmsThreshold) speechDetected = true

                    val nowBeforePush = clock.nowMs()
                    val frame = opened.push(frameBuffer, n)
                    if (frame.partial != lastPartial || frame.committedText != lastCommitted) {
                        if (frame.partial != lastPartial && frame.partial.isNotBlank()) partialEvents++
                        lastPartial = frame.partial
                        lastCommitted = frame.committedText
                        if (frame.partial.isNotBlank() || frame.committedText.isNotBlank()) lastActivityAt = nowBeforePush
                        VoiceDiag.log("ASR", "partial='${frame.displayText}' samples=$samplesTotal rms=$frameRms")
                    }
                    _state.value = SpeechEngineState.Listening(frame.displayText)

                    if (frame.phraseEnded && frame.finalHypotheses.isNotEmpty()) {
                        // Flush the recognizer session explicitly; its extra output is empty for both engines here.
                        finishOnce()
                        val now = clock.nowMs()
                        result = ListenResult(
                            frame = frame.copy(
                                phraseEnded = true,
                                endReason = frame.endReason.ifBlank { "engine_phrase_end" },
                            ),
                            endReason = PhraseEndReason.ENGINE_PHRASE_END,
                            engineReason = frame.endReason.ifBlank { "engine_phrase_end" },
                            samples = samplesTotal,
                            durationMs = now - audioStartedAt,
                            rmsPeak = rmsPeak,
                            rmsAvg = averageRms(sqSum, samplesTotal),
                            speechDetected = speechDetected,
                            partialEvents = partialEvents,
                        )
                        VoiceDiag.log(
                            "ASR",
                            "engine phrase end reason=${result.engineReason} text='${frame.finalHypotheses.firstOrNull()?.text.orEmpty()}' " +
                                "samples=$samplesTotal rmsPeak=$rmsPeak",
                        )
                        break
                    }

                    val now = clock.nowMs()
                    val hasText = lastPartial.isNotBlank() || lastCommitted.isNotBlank()
                    val elapsed = now - audioStartedAt
                    val silenceMs = now - lastActivityAt
                    val timeoutReason = when {
                        elapsed >= config.maxPhraseMs -> PhraseEndReason.MAX_DURATION
                        hasText && silenceMs >= config.silenceAfterSpeechMs -> PhraseEndReason.SILENCE_TIMEOUT
                        !hasText && elapsed >= config.noSpeechTimeoutMs -> PhraseEndReason.NO_SPEECH_TIMEOUT
                        else -> null
                    }
                    if (timeoutReason != null) {
                        val fin = finishOnce()
                        result = ListenResult(
                            frame = fin,
                            endReason = timeoutReason,
                            engineReason = fin.endReason.ifBlank { timeoutReason.label },
                            samples = samplesTotal,
                            durationMs = elapsed,
                            rmsPeak = rmsPeak,
                            rmsAvg = averageRms(sqSum, samplesTotal),
                            speechDetected = speechDetected,
                            partialEvents = partialEvents,
                        )
                        VoiceDiag.log(
                            "ASR",
                            "timeout reason=${timeoutReason.label} elapsedMs=$elapsed silenceMs=$silenceMs hasText=$hasText " +
                                "final='${fin.finalHypotheses.firstOrNull()?.text.orEmpty()}' samples=$samplesTotal rmsPeak=$rmsPeak",
                        )
                        break
                    }

                    if (now - lastPeriodicLogAt >= 1_000L) {
                        lastPeriodicLogAt = now
                        VoiceDiag.log(
                            "AUDIO",
                            "samples=$samplesTotal rmsNow=$frameRms rmsPeak=$rmsPeak rmsAvg=${averageRms(sqSum, samplesTotal)} " +
                                "speechDetected=$speechDetected partialEvents=$partialEvents text='${frame.displayText}'",
                        )
                    }
                }
                result ?: ListenResult(
                    frame = RecognitionFrame(phraseEnded = true, endReason = "empty_loop"),
                    endReason = PhraseEndReason.ERROR,
                    engineReason = "empty_loop",
                    samples = samplesTotal,
                    durationMs = clock.nowMs() - audioStartedAt,
                    rmsPeak = rmsPeak,
                    rmsAvg = averageRms(sqSum, samplesTotal),
                    speechDetected = speechDetected,
                    partialEvents = partialEvents,
                )
            } catch (cancelled: CancellationException) {
                VoiceDiag.log(
                    "AUDIO",
                    "listen cancelled samples=$samplesTotal durationMs=${clock.nowMs() - startedAt} rmsPeak=$rmsPeak " +
                        "speechDetected=$speechDetected partial='$lastPartial' committed='$lastCommitted'",
                )
                throw cancelled
            } catch (err: Throwable) {
                VoiceDiag.log("ERROR", "listen failed: ${err.javaClass.simpleName}: ${err.message}")
                throw err
            } finally {
                runCatching { session?.close() }
                runCatching { source?.release() }
                _state.value = SpeechEngineState.Idle
                VoiceDiag.log(
                    "AUDIO",
                    "listen end reason=${result?.endReason?.label ?: "cancelled_or_error"} samples=$samplesTotal " +
                        "rmsPeak=$rmsPeak speechDetected=$speechDetected",
                )
            }
        }
    }

    private fun averageRms(sqSum: Double, samples: Long): Int =
        if (samples <= 0L) 0 else sqrt(sqSum / samples).toInt()

    companion object {
        /** Process-wide gate: only one microphone capture (any OfflineMicrophone instance) may run at once. */
        private val captureGate = Mutex()
    }
}
