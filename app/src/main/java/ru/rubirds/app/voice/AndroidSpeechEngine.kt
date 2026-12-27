package ru.rubirds.app.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed class SpeechEngineState {
    object Idle : SpeechEngineState()
    data class Listening(val partialText: String = "") : SpeechEngineState()
    object Processing : SpeechEngineState()
    data class Error(val message: String, val isRecoverable: Boolean = true) : SpeechEngineState()
}

/**
 * Android SpeechRecognizer wrapper configured for Russian ornithological dictation:
 * - Locale ru-RU
 * - LANGUAGE_MODEL_FREE_FORM
 * - Up to 10 alternative hypotheses (EXTRA_MAX_RESULTS = 10)
 * - Optional confidence scores (missing scores are NOT treated as errors)
 * - Partial results strictly for live display (never create observations)
 * - Compact contextual biasing strings on API 33+ (EXTRA_BIASING_STRINGS)
 * - No mandatory dependency on Google Play Services; degrades gracefully when unavailable.
 */
class AndroidSpeechEngine(private val context: Context) {

    private val _state = MutableStateFlow<SpeechEngineState>(SpeechEngineState.Idle)
    val state: StateFlow<SpeechEngineState> = _state.asStateFlow()

    private var recognizer: SpeechRecognizer? = null
    private var deliveredForSession = false
    private var activeSessionId = 0

    fun isAvailable(): Boolean = runCatching {
        SpeechRecognizer.isRecognitionAvailable(context)
    }.getOrDefault(false)

    fun startListening(
        biasingStrings: List<String> = emptyList(),
        preferOffline: Boolean = false,
        onHypotheses: (List<SpeechHypothesis>) -> Unit,
    ) {
        if (!isAvailable()) {
            _state.value = SpeechEngineState.Error(
                message = "На устройстве не найден голосовой движок распознавания речи",
                isRecoverable = false,
            )
            return
        }

        stop()
        val sessionId = ++activeSessionId
        deliveredForSession = false

        try {
            val sr = SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (sessionId != activeSessionId) return
                    _state.value = SpeechEngineState.Listening("")
                }

                override fun onBeginningOfSpeech() {}

                override fun onRmsChanged(rmsdB: Float) {}

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    if (sessionId != activeSessionId) return
                    _state.value = SpeechEngineState.Processing
                }

                override fun onError(error: Int) {
                    if (sessionId != activeSessionId) return
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH -> "Речь не распознана. Повторите фразу"
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Нет речи. Нажмите на микрофон ещё раз"
                        SpeechRecognizer.ERROR_AUDIO -> "Ошибка записи с микрофона"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Нет разрешения на использование микрофона"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                            "Нет связи с голосовым сервисом. Проверьте интернет или офлайн-пакет русского языка"
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Голосовой движок занят. Попробуйте ещё раз"
                        SpeechRecognizer.ERROR_CLIENT -> "Распознавание отменено"
                        else -> "Не удалось распознать речь (код $error)"
                    }
                    _state.value = SpeechEngineState.Error(msg, isRecoverable = error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
                }

                override fun onResults(results: Bundle?) {
                    if (sessionId != activeSessionId || deliveredForSession) return
                    deliveredForSession = true
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                    val hypotheses = matches.mapIndexedNotNull { idx, text ->
                        val cleaned = text.trim()
                        if (cleaned.isEmpty()) null
                        else SpeechHypothesis(
                            text = cleaned,
                            confidence = scores?.getOrNull(idx)?.takeIf { it >= 0f },
                            rank = idx,
                        )
                    }
                    _state.value = SpeechEngineState.Idle
                    if (hypotheses.isNotEmpty()) {
                        onHypotheses(hypotheses)
                    } else {
                        _state.value = SpeechEngineState.Error("Речь не распознана. Повторите фразу")
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (sessionId != activeSessionId) return
                    val first = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (first.isNotEmpty()) {
                        _state.value = SpeechEngineState.Listening(first)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU")
                putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 10)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                if (preferOffline && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && biasingStrings.isNotEmpty()) {
                    putStringArrayListExtra(
                        RecognizerIntent.EXTRA_BIASING_STRINGS,
                        ArrayList(biasingStrings.take(100)),
                    )
                }
            }
            _state.value = SpeechEngineState.Listening("")
            sr.startListening(intent)
        } catch (e: Exception) {
            _state.value = SpeechEngineState.Error(
                message = e.localizedMessage ?: "Не удалось запустить распознавание речи",
                isRecoverable = true,
            )
        }
    }

    fun finishListening() {
        runCatching { recognizer?.stopListening() }
    }

    fun stop() {
        activeSessionId++
        val sr = recognizer
        recognizer = null
        runCatching { sr?.cancel() }
        runCatching { sr?.destroy() }
        if (_state.value is SpeechEngineState.Listening || _state.value is SpeechEngineState.Processing) {
            _state.value = SpeechEngineState.Idle
        }
    }

    fun release() {
        stop()
    }
}
