package ru.rubirds.app.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Single reusable Android TextToSpeech manager shared by AndroidSpeechRecognizer and Vosk.
 *
 * - Never recreates TextToSpeech per observation.
 * - Pauses speech recognition before speaking so TTS output is never self-recognized.
 * - Uses [VoiceTtsGuard] so callback and safety timeout can NEVER resume recognition twice.
 * - Verifies session validity before speaking and before resuming recognition.
 */
class AndroidVoiceTtsManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onPauseRecognition: () -> Unit,
    private val onResumeRecognition: (Int) -> Unit,
    private val timeoutMs: Long = 10_000L,
) : VoiceTtsSpeaker {

    private val guard = VoiceTtsGuard()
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
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                initializing = false
                if (status == TextToSpeech.SUCCESS) {
                    val engine = tts
                    val offlineRu = engine?.voices?.firstOrNull {
                        it.locale.language == "ru" && !it.isNetworkConnectionRequired
                    }
                    val anyRu = offlineRu?.takeUnless { "notInstalled" in it.features }
                    if (engine != null && anyRu != null) {
                        engine.voice = anyRu
                        ttsReady = true
                        val pending = pendingSpeak
                        pendingSpeak = null
                        pending?.invoke()
                        return@TextToSpeech
                    }
                }
                ttsReady = false
                val pending = pendingSpeak
                pendingSpeak = null
                pending?.invoke()
            }
        }.onFailure {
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
        if (text.isBlank() || !isSessionValid(sessionToken)) {
            onFinished()
            return
        }
        val uttToken = guard.beginUtterance(sessionToken)
        onPauseRecognition()

        fun finishOnce() {
            scope.launch {
                if (guard.claimResume(uttToken, isSessionValid)) {
                    onFinished()
                    onResumeRecognition(uttToken)
                }
            }
        }

        ensureInitialized {
            if (!isSessionValid(uttToken)) return@ensureInitialized
            val engine = tts
            if (!ttsReady || engine == null) {
                finishOnce()
                return@ensureInitialized
            }
            val utteranceId = "rubirds_utt_${uttToken}_${System.currentTimeMillis()}"
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    if (id == utteranceId) finishOnce()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id == utteranceId) finishOnce()
                }

                override fun onError(id: String?, errorCode: Int) {
                    if (id == utteranceId) finishOnce()
                }
            })
            val res = runCatching {
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            }.getOrDefault(TextToSpeech.ERROR)
            if (res == TextToSpeech.ERROR) {
                finishOnce()
            }
        }

        scope.launch {
            delay(timeoutMs)
            if (guard.claimResume(uttToken, isSessionValid)) {
                runCatching { tts?.stop() }
                onFinished()
                onResumeRecognition(uttToken)
            }
        }
    }

    override fun stop() {
        guard.invalidate()
        pendingSpeak = null
        runCatching { tts?.stop() }
    }

    override fun shutdown() {
        guard.invalidate()
        pendingSpeak = null
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
        initializing = false
    }
}
