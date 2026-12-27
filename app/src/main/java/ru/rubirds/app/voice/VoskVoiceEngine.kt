package ru.rubirds.app.voice

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService
import java.io.IOException

sealed class VoiceEngineState {
    object Uninitialized : VoiceEngineState()
    object LoadingModel : VoiceEngineState()
    object Ready : VoiceEngineState()
    data class Listening(val partialText: String = "") : VoiceEngineState()
    data class Error(val message: String) : VoiceEngineState()
}

class VoskVoiceEngine(private val context: Context) {

    private val _state = MutableStateFlow<VoiceEngineState>(VoiceEngineState.Uninitialized)
    val state: StateFlow<VoiceEngineState> = _state.asStateFlow()

    private var model: Model? = null
    private var decoder: Recognizer? = null
    private var speechService: SpeechService? = null
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun ensureModelLoaded(): Boolean = withContext(Dispatchers.IO) {
        if (model != null) {
            if (_state.value is VoiceEngineState.Uninitialized || _state.value is VoiceEngineState.Error) {
                _state.value = VoiceEngineState.Ready
            }
            return@withContext true
        }
        _state.value = VoiceEngineState.LoadingModel
        var loaded: Model? = null
        var errMsg = ""
        val lock = Object()
        StorageService.unpack(
            context,
            "model-ru",
            "model-ru",
            { unpackedModel ->
                synchronized(lock) {
                    loaded = unpackedModel
                    lock.notifyAll()
                }
            },
            { exc: IOException ->
                synchronized(lock) {
                    errMsg = exc.localizedMessage ?: "Ошибка распаковки модели Vosk"
                    lock.notifyAll()
                }
            }
        )
        synchronized(lock) {
            if (loaded == null && errMsg.isEmpty()) {
                runCatching { lock.wait(30_000L) }
            }
        }
        return@withContext if (loaded != null) {
            model = loaded
            _state.value = VoiceEngineState.Ready
            true
        } else {
            _state.value = VoiceEngineState.Error(errMsg.ifBlank { "Не удалось загрузить офлайн-модель Vosk RU" })
            false
        }
    }

    fun startListening(
        grammar: List<String>,
        onFinalPhrase: (String) -> Unit,
    ) {
        val m = model ?: run {
            _state.value = VoiceEngineState.Error("Модель Vosk не загружена")
            return
        }
        stopListening()
        try {
            val recognizer = if (grammar.isEmpty()) Recognizer(m, 16000.0f) else
                Recognizer(m, 16000.0f, org.json.JSONArray(grammar).toString())
            decoder = recognizer
            val svc = SpeechService(recognizer, 16000.0f)
            speechService = svc
            _state.value = VoiceEngineState.Listening("")
            svc.startListening(object : RecognitionListener {
                override fun onPartialResult(hypothesis: String?) {
                    if (speechService !== svc) return
                    val partial = extractField(hypothesis, "partial")
                    if (partial.isNotBlank()) {
                        _state.value = VoiceEngineState.Listening(partial)
                    }
                }

                override fun onResult(hypothesis: String?) {
                    if (speechService !== svc) return
                    val text = extractField(hypothesis, "text")
                    if (text.isNotBlank()) {
                        _state.value = VoiceEngineState.Listening(text)
                        onFinalPhrase(text)
                    }
                }

                override fun onFinalResult(hypothesis: String?) {
                    if (speechService !== svc) return
                    val text = extractField(hypothesis, "text")
                    if (text.isNotBlank()) {
                        onFinalPhrase(text)
                    }
                }

                override fun onError(exception: Exception?) {
                    if (speechService !== svc) return
                    _state.value = VoiceEngineState.Error(
                        exception?.localizedMessage ?: "Ошибка микрофона"
                    )
                }

                override fun onTimeout() {
                    if (speechService !== svc) return
                    _state.value = VoiceEngineState.Ready
                }
            })
        } catch (e: Exception) {
            _state.value = VoiceEngineState.Error(e.localizedMessage ?: "Не удалось запустить распознавание")
        }
    }

    fun stopListening() {
        val previous = speechService
        speechService = null
        runCatching { previous?.stop() }
        runCatching { previous?.shutdown() }
        runCatching { decoder?.close() }
        decoder = null
        if (model != null && _state.value is VoiceEngineState.Listening) {
            _state.value = VoiceEngineState.Ready
        }
    }

    fun release() {
        stopListening()
        runCatching { model?.close() }
        model = null
        _state.value = VoiceEngineState.Uninitialized
    }

    private fun extractField(rawJson: String?, key: String): String {
        if (rawJson.isNullOrBlank()) return ""
        return runCatching {
            json.parseToJsonElement(rawJson).jsonObject[key]?.jsonPrimitive?.content.orEmpty().trim()
        }.getOrDefault("")
    }
}
