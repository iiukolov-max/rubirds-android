package ru.rubirds.app.voice

import java.text.Normalizer
import java.util.Locale
import kotlin.math.min

/**
 * Pure-Kotlin Russian ornithological text normalizer and similarity helpers.
 * Zero Android framework dependencies.
 */
object VoiceTextNormalizer {

    private val ruLocale = Locale("ru", "RU")
    private val nonWordRegex = Regex("[^a-zа-я0-9\\s-]+")
    private val multiSpaceRegex = Regex("\\s+")
    private val hyphenRegex = Regex("[\\u2010-\\u2015\\u2212-]+")
    private val trailingPunctRegex = Regex("[,.;:!?()\\[\\]«»\"']+")

    /**
     * Normalized string preserving spaces and turning hyphens into spaces
     * (so "Пеночка-весничка" and "пеночка весничка" match identically).
     */
    fun normalize(input: String?): String {
        if (input.isNullOrBlank()) return ""
        val nfkc = Normalizer.normalize(input, Normalizer.Form.NFKC)
        return nfkc
            .trim()
            .lowercase(ruLocale)
            .replace('ё', 'е')
            .replace(hyphenRegex, " ")
            .replace(trailingPunctRegex, " ")
            .replace(nonWordRegex, " ")
            .replace(multiSpaceRegex, " ")
            .trim()
    }

    /** Normalized form keeping single hyphen for display or compound checks. */
    fun normalizeHyphen(input: String?): String {
        if (input.isNullOrBlank()) return ""
        val nfkc = Normalizer.normalize(input, Normalizer.Form.NFKC)
        return nfkc
            .trim()
            .lowercase(ruLocale)
            .replace('ё', 'е')
            .replace(hyphenRegex, "-")
            .replace(Regex("[^a-zа-я0-9\\s-]+"), " ")
            .replace(multiSpaceRegex, " ")
            .trim()
    }

    fun tokens(input: String?): List<String> =
        normalize(input).split(' ').filter { it.isNotEmpty() }

    /** Split raw speech text into rough clauses by strong punctuation only. */
    fun splitByPunctuation(input: String?): List<String> {
        if (input.isNullOrBlank()) return emptyList()
        return input
            .split(Regex("[,;\\n]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    /**
     * Context-aware filler/service words that do not carry species or count meaning.
     * Callers must NEVER strip a word if it belongs to a known taxon name.
     */
    val fillerWords: Set<String> = setOf(
        "значит", "так", "вот", "ну", "короче", "ээ", "э",
        "еще", "плюс", "запиши", "записать", "добавь", "добавить",
        "отметь", "отметить", "внеси", "внести", "поставь",
        "вижу", "увидел", "увидела", "слышу", "услышал", "услышала",
        "наблюдаю", "заметил", "заметила", "встретил", "встретила",
        "поет", "поют", "кричит", "кричат", "летит", "летят",
        "сидит", "сидят", "плавает", "плавают", "прыгает", "кормится",
        "самец", "самка", "самцы", "самки", "молодой", "молодая", "молодые",
        "птица", "птицы", "птиц", "птичку", "птичек",
        "особь", "особи", "особей",
        "штука", "штуки", "штук",
        "экземпляр", "экземпляра", "экземпляров",
        "пение", "голос", "позыв", "крик",
        "всего", "итого", "а", "тоже", "там", "тут", "здесь",
    )

    val conjunctionSeparators: Set<String> = setOf(
        "и", "затем", "потом", "далее", "плюс", "также",
    )

    /**
     * Russian phonetic key tuned for ornithological dictation errors:
     * - unstressed vowel reduction (о→а, е/э/ы/я→и or а, ю→у)
     * - final/assimilative devoicing/voicing (з→с, д→т, б→п, г→к, в→ф, ж→ш)
     * - soft/hard signs stripped
     * - consecutive duplicate characters collapsed
     */
    fun phoneticKey(input: String): String {
        val norm = normalize(input).replace(" ", "")
        if (norm.isEmpty()) return ""
        val sb = StringBuilder(norm.length)
        var last = '\u0000'
        for (ch in norm) {
            if (ch == 'ь' || ch == 'ъ') continue
            val mapped = when (ch) {
                'о' -> 'а'
                'е', 'э', 'ы', 'й' -> 'и'
                'ю' -> 'у'
                'я' -> 'а'
                'з' -> 'с'
                'д' -> 'т'
                'б' -> 'п'
                'г' -> 'к'
                'в' -> 'ф'
                'ж' -> 'ш'
                'щ' -> 'ш'
                else -> ch
            }
            if (mapped != last) {
                sb.append(mapped)
                last = mapped
            }
        }
        return sb.toString()
    }

    /** Optimal string alignment (Damerau-Levenshtein) distance with adjacent transposition cost 1. */
    fun damerauLevenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val n = a.length
        val m = b.length
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) dp[i][0] = i
        for (j in 0..m) dp[0][j] = j
        for (i in 1..n) {
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = min(
                    min(dp[i - 1][j] + 1, dp[i][j - 1] + 1),
                    dp[i - 1][j - 1] + cost,
                )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = min(best, dp[i - 2][j - 2] + 1)
                }
                dp[i][j] = best
            }
        }
        return dp[n][m]
    }

    /** Normalized Damerau-Levenshtein similarity in [0.0, 1.0]. */
    fun similarity(a: String, b: String): Double {
        if (a == b) return if (a.isEmpty()) 0.0 else 1.0
        val maxLen = maxOf(a.length, b.length)
        if (maxLen == 0) return 0.0
        return (1.0 - damerauLevenshtein(a, b).toDouble() / maxLen).coerceIn(0.0, 1.0)
    }

    /** Character bigram Dice coefficient in [0.0, 1.0]. */
    fun bigramSimilarity(a: String, b: String): Double {
        val ca = a.replace(" ", "")
        val cb = b.replace(" ", "")
        if (ca.length < 2 || cb.length < 2) return if (ca == cb) 1.0 else 0.0
        val sa = HashSet<String>(ca.length)
        for (i in 0 until ca.length - 1) sa.add(ca.substring(i, i + 2))
        val sb = HashSet<String>(cb.length)
        for (i in 0 until cb.length - 1) sb.add(cb.substring(i, i + 2))
        var common = 0
        for (bg in sa) if (bg in sb) common++
        return (2.0 * common) / (sa.size + sb.size)
    }
}
