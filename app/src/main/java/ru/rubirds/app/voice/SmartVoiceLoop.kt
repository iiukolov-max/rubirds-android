package ru.rubirds.app.voice

import java.util.concurrent.atomic.AtomicBoolean

data class HeardPhrase(
    val hypotheses: List<SpeechHypothesis>,
    val transcript: String,
    val endReason: PhraseEndReason,
    val engineReason: String,
    val samples: Long,
    val durationMs: Long,
    val rmsPeak: Int,
    val rmsAvg: Int,
    val partialEvents: Int,
)

/**
 * Continuous "listening -> phrase -> processing/TTS -> listening again" loop shared by
 * the ViewModel and the end-to-end audio pipeline tests.
 *
 * requestFinish() is a graceful stop: the current phrase is flushed via session.finish(),
 * passed to onPhrase (so the last phrase is never lost) and the loop stops afterwards.
 * Cancellation of the calling coroutine is an immediate cancel: audio is discarded.
 */
class SmartVoiceLoop(
    private val mic: OfflineMicrophone,
    private val grammarProvider: () -> List<String> = { emptyList() },
    private val onBeforeListen: (suspend (Long) -> Unit)? = null,
    private val onEmptyPhrase: ((ListenResult) -> Unit)? = null,
    private val onPhrase: suspend (HeardPhrase, Long) -> Boolean,
) {
    private val finishRequested = AtomicBoolean(false)

    fun requestFinish() {
        finishRequested.set(true)
    }

    fun isFinishRequested(): Boolean = finishRequested.get()

    suspend fun run(engine: SpeechRecognitionEngine, isSessionValid: () -> Boolean) {
        var round = 0L
        while (isSessionValid() && !finishRequested.get()) {
            onBeforeListen?.invoke(round)
            val grammar = if (engine.engineId == "vosk") grammarProvider() else emptyList()
            VoiceDiag.log("LOOP", "round=${round + 1} engine=${engine.engineId} grammarWords=${grammar.size} listen")
            val heard = mic.listen(engine, RecognitionOptions(grammar = grammar), ::isFinishRequested)
            if (!isSessionValid()) return
            VoiceDiag.log(
                "LOOP",
                "round=${round + 1} end=${heard.endReason.label}/${heard.engineReason} samples=${heard.samples} " +
                    "durationMs=${heard.durationMs} rmsPeak=${heard.rmsPeak} rmsAvg=${heard.rmsAvg} " +
                    "partialEvents=${heard.partialEvents} text='${heard.frame.finalHypotheses.firstOrNull()?.text.orEmpty()}'",
            )
            if (heard.frame.finalHypotheses.isEmpty()) {
                onEmptyPhrase?.invoke(heard)
                if (finishRequested.get()) break
                continue
            }
            round++
            val hypotheses = heard.frame.finalHypotheses
            val phrase = HeardPhrase(
                hypotheses = hypotheses,
                transcript = hypotheses.firstOrNull()?.text.orEmpty(),
                endReason = heard.endReason,
                engineReason = heard.engineReason,
                samples = heard.samples,
                durationMs = heard.durationMs,
                rmsPeak = heard.rmsPeak,
                rmsAvg = heard.rmsAvg,
                partialEvents = heard.partialEvents,
            )
            val keepGoing = onPhrase(phrase, round)
            if (!keepGoing || finishRequested.get()) break
        }
    }
}
