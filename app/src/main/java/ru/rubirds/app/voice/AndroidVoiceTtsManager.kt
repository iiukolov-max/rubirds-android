package ru.rubirds.app.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Reusable Android TextToSpeech manager. Each utterance owns its completion and timeout.
 *
 * - Never recreates TextToSpeech per observation.
 * - Pauses speech recognition before speaking so TTS output is never self-recognized.
 * - Uses [VoiceTtsGuard] so callback and safety timeout can NEVER resume recognition twice.
 * - Verifies session validity before speaking and before resuming recognition.
 * - Always reports completion (done/error/no voice/timeout) so callers can never wait forever.
 */
class AndroidVoiceTtsManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val timeoutMs: Long = 10_000L,
) : VoiceTtsSpeaker {

    private val guard = VoiceTtsGuard()
    private var watchdog: Job? = null
    private var utteranceSequence = 0L
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var initializing = false
    private var pendingSpeak: (() -> Unit)? = null

    private fun ensureInitialized(onReady: () -> Unit) {
        if (ttsReady && tts != null) {
            onReady()
            return
        }
        pendingSpeak = onReady
        if (initializing) return
        initializing = true
        VoiceDiag.log("TTS", "TextToSpeech init started")
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                initializing = false
                if (status == TextToSpeech.SUCCESS) {
                    val engine = tts
                    val offlineRu = engine?.voices?.firstOrNull {
                        it.locale.language == "ru" && !it.isNetworkConnectionRequired && "notInstalled" !in it.features
                    }
                    if (engine != null && offlineRu != null && engine.setVoice(offlineRu) == TextToSpeech.SUCCESS) {
                        ttsReady = true
                        VoiceDiag.log("TTS", "init success voice=${offlineRu.name} locale=${offlineRu.locale} offline=true")
                        val pending = pendingSpeak
                        pendingSpeak = null
                        pending?.invoke()
                        return@TextToSpeech
                    }
                    VoiceDiag.log("TTS", "offline Russian voice unavailable (status=$status, voices=${engine?.voices?.size ?: 0}, candidate=${offlineRu?.name})")
                } else {
                    VoiceDiag.log("TTS", "init failed status=$status")
                }
                ttsReady = false
                val pending = pendingSpeak
                pendingSpeak = null
                pending?.invoke()
            }
        }.onFailure { err ->
            VoiceDiag.log("ERROR", "TextToSpeech init exception: ${err.javaClass.simpleName}: ${err.message}")
            initializing = false
            ttsReady = false
            val pending = pendingSpeak
            pendingSpeak = null
            pending?.invoke()
        }
    }

    override fun speak(
        text: String,
        sessionToken: Int,
        isSessionValid: (Int) -> Boolean,
        onFinished: () -> Unit,
    ) {
        VoiceDiag.log("TTS", "speak requested token=$sessionToken text='$text'")
        if (text.isBlank() || !isSessionValid(sessionToken)) {
            VoiceDiag.log("TTS", "speak skipped (blank text or stale session)")
            onFinished()
            return
        }
        watchdog?.cancel()
        val utterance = guard.beginUtterance(sessionToken)
        val utteranceId = "rubirds_utt_${sessionToken}_${++utteranceSequence}"

        fun finishOnce() {
            scope.launch {
                if (guard.claimResume(utterance, isSessionValid)) {
                    watchdog?.cancel()
                    watchdog = null
                    VoiceDiag.log("TTS", "utterance finished id=$utteranceId")
                    onFinished()
                }
            }
        }

        watchdog = scope.launch {
            delay(timeoutMs)
            if (guard.claimResume(utterance, isSessionValid)) {
                watchdog = null
                pendingSpeak = null
                VoiceDiag.log("TTS", "SAFETY TIMEOUT ${timeoutMs}ms id=$utteranceId; stopping TTS")
                runCatching { tts?.stop() }
                onFinished()
            }
        }

        ensureInitialized {
            if (!guard.isActive(utterance) || !isSessionValid(sessionToken)) {
                VoiceDiag.log("TTS", "pending speak skipped: inactive guard or stale session")
                return@ensureInitialized
            }
            val engine = tts
            if (!ttsReady || engine == null) {
                VoiceDiag.log("TTS", "no ready Russian voice; finishing immediately")
                finishOnce()
                return@ensureInitialized
            }
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {
                    if (id == utteranceId) VoiceDiag.log("TTS", "onStart id=$utteranceId")
                }

                override fun onDone(id: String?) {
                    if (id == utteranceId) {
                        VoiceDiag.log("TTS", "onDone id=$utteranceId")
                        finishOnce()
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id == utteranceId) {
                        VoiceDiag.log("ERROR", "TTS onError id=$utteranceId")
                        finishOnce()
                    }
                }

                override fun onError(id: String?, errorCode: Int) {
                    if (id == utteranceId) {
                        VoiceDiag.log("ERROR", "TTS onError id=$utteranceId code=$errorCode")
                        finishOnce()
                    }
                }

                override fun onStop(id: String?, interrupted: Boolean) {
                    if (id == utteranceId) finishOnce()
                }
            })
            val res = runCatching {
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            }.getOrDefault(TextToSpeech.ERROR)
            VoiceDiag.log("TTS", "engine.speak result=$res id=$utteranceId")
            if (res == TextToSpeech.ERROR) {
                finishOnce()
            }
        }

    }

    override fun stop() {
        VoiceDiag.log("TTS", "stop")
        guard.invalidate()
        watchdog?.cancel()
        watchdog = null
        pendingSpeak = null
        runCatching { tts?.stop() }
    }

    override fun shutdown() {
        VoiceDiag.log("TTS", "shutdown")
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
        initializing = false
    }
}
