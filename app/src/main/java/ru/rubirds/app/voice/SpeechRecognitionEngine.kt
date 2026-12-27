package ru.rubirds.app.voice

import java.io.Closeable

/** A session accepts bounded mono PCM16 frames at 16 kHz. All calls are serialized by its owner. */
interface SpeechRecognitionEngine : Closeable {
    val modelVersion: String
    fun isAvailable(): Boolean
    fun initialize()
    fun open(): SpeechRecognitionSession
}

interface SpeechRecognitionSession : Closeable {
    fun push(samples: ShortArray, size: Int): RecognitionFrame
    fun finish(): RecognitionFrame
}

data class RecognitionFrame(
    val partial: String = "",
    val finalHypotheses: List<SpeechHypothesis> = emptyList(),
)
