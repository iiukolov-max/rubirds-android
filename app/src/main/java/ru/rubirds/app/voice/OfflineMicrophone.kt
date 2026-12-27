package ru.rubirds.app.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** One bounded capture loop, with one active recognizer. Cancel and join before starting another. */
class OfflineMicrophone {
    private val _state = MutableStateFlow<SpeechEngineState>(SpeechEngineState.Idle)
    val state = _state.asStateFlow()

    @SuppressLint("MissingPermission")
    suspend fun listen(engine: SpeechRecognitionEngine): RecognitionFrame = withContext(Dispatchers.IO) {
        _state.value = SpeechEngineState.Processing
        engine.initialize()
        currentCoroutineContext().ensureActive()
        val rate = 16000
        val minimum = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "Микрофон недоступен." }
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 6400),
        )
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "Микрофон недоступен." }
            engine.open().use { session ->
                recorder.startRecording()
                check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Микрофон не запустился." }
                _state.value = SpeechEngineState.Listening()
                val pcm = ShortArray(1600)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = recorder.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
                    currentCoroutineContext().ensureActive()
                    check(n >= 0) { "Чтение микрофона прервано." }
                    if (n == 0) continue
                    val frame = session.push(pcm, n)
                    if (frame.finalHypotheses.isNotEmpty()) return@withContext frame
                    _state.value = SpeechEngineState.Listening(frame.partial)
                }
                @Suppress("UNREACHABLE_CODE")
                error("Unreachable")
            }
        } finally {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) runCatching { recorder.stop() }
            recorder.release()
            _state.value = SpeechEngineState.Idle
        }
    }
}
