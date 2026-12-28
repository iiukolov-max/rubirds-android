package ru.rubirds.app.voice

import java.io.Closeable

/** A session accepts bounded mono PCM16 frames at 16 kHz. All calls are serialized by its owner. */
interface SpeechRecognitionEngine : Closeable {
    val engineId: String
    val modelVersion: String
    fun isAvailable(): Boolean
    fun availabilityDetails(): String
    fun initialize()
    fun open(options: RecognitionOptions = RecognitionOptions()): SpeechRecognitionSession
}

data class RecognitionOptions(
    /** Specialized Vosk grammar (species names, aliases, forms, commands, numbers, [unk]). */
    val grammar: List<String> = emptyList(),
)

interface SpeechRecognitionSession : Closeable {
    fun push(samples: ShortArray, size: Int): RecognitionFrame
    fun finish(): RecognitionFrame
}

data class RecognitionFrame(
    val partial: String = "",
    val committedText: String = "",
    val finalHypotheses: List<SpeechHypothesis> = emptyList(),
    val phraseEnded: Boolean = false,
    val endReason: String = "",
) {
    val displayText: String
        get() = listOf(committedText, partial)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(" ")
}

sealed class SpeechEngineState {
    object Idle : SpeechEngineState()
    object Preparing : SpeechEngineState()
    data class Listening(val partialText: String = "") : SpeechEngineState()
    object Processing : SpeechEngineState()
    object Speaking : SpeechEngineState()
    data class Error(val message: String, val isRecoverable: Boolean = true) : SpeechEngineState()
}
