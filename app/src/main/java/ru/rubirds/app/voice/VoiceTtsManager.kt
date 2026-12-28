package ru.rubirds.app.voice

import java.util.concurrent.atomic.AtomicReference

/**
 * Pure-Kotlin guard for TTS playback lifecycle:
 * - Pauses speech recognition before speaking.
 * - Resumes speech recognition exactly ONCE when either UtteranceProgressListener fires OR timeout triggers.
 * - Checks session validity before speaking and before resuming recognition.
 */
class VoiceTtsGuard {
    class Utterance internal constructor(val sessionToken: Int)

    private val active = AtomicReference<Utterance?>()

    fun beginUtterance(sessionToken: Int): Utterance =
        Utterance(sessionToken).also(active::set)

    /**
     * Attempts to claim the single resume action for [utterance].
     * Returns true ONLY for the first caller (callback OR timeout) while [utterance] is still active.
     */
    fun claimResume(utterance: Utterance, isSessionValid: (Int) -> Boolean): Boolean =
        isSessionValid(utterance.sessionToken) && active.compareAndSet(utterance, null)

    /** True only while [utterance] is the active utterance and resume has not been claimed yet. */
    fun isActive(utterance: Utterance): Boolean = utterance === active.get()

    fun invalidate() {
        active.set(null)
    }
}

/** Platform-agnostic TTS interface so [VoiceCommandExecutor] can be integration-tested on the JVM. */
interface VoiceTtsSpeaker {
    /** Speaks [text] for [sessionToken]. Must pause recognition while speaking and call [onFinished] exactly once. */
    fun speak(
        text: String,
        sessionToken: Int,
        isSessionValid: (Int) -> Boolean,
        onFinished: () -> Unit,
    )

    fun stop()
    fun shutdown()
}

/** Helper to format natural Russian speech confirmations. */
object VoiceSpeechFormatter {
    private val smallWords = mapOf(
        1 to "один",
        2 to "два",
        3 to "три",
        4 to "четыре",
        5 to "пять",
        6 to "шесть",
        7 to "семь",
        8 to "восемь",
        9 to "девять",
        10 to "десять",
        11 to "одиннадцать",
        12 to "двенадцать",
        13 to "тринадцать",
        14 to "четырнадцать",
        15 to "пятнадцать",
        16 to "шестнадцать",
        17 to "семнадцать",
        18 to "восемнадцать",
        19 to "девятнадцать",
        20 to "двадцать",
    )

    fun countToSpeech(n: Int): String = smallWords[n] ?: n.toString()

    fun confirmAdded(taxonRu: String, count: Int): String = "${russianCatalogName(taxonRu)}, ${countToSpeech(count)}."

    fun confirmReplaced(taxonRu: String, count: Int): String = "Исправлено: ${russianCatalogName(taxonRu)}, ${countToSpeech(count)}."

    fun confirmSummary(speciesCount: Int, totalIndividuals: Int): String =
        if (speciesCount == 0) "В карточке пока нет наблюдений."
        else "Записано видов: $speciesCount, особей: $totalIndividuals."

    fun confirmSpeciesOnlyCount(speciesCount: Int): String =
        if (speciesCount == 0) "В карточке пока нет видов."
        else "Записано видов: $speciesCount."

    fun confirmUndo(undoneNames: List<String>): String =
        if (undoneNames.isEmpty()) "Нет голосового действия для отмены."
        else "Отменено: ${undoneNames.joinToString(", ", transform = ::russianCatalogName)}."
}
