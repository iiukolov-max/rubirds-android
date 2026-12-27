package ru.rubirds.app.voice

import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.util.TextNormalize
import kotlin.math.min

data class VoiceMatchResult(
    val taxon: TaxonEntity,
    val count: Int,
    val score: Double,
    val matchedTranscript: String,
)

/**
 * Matches offline Vosk Russian transcripts like:
 * - "большая синица два"
 * - "три зяблика"
 * - "зарянка пение"
 * against the RU-BIRDS taxonomic dictionary with seasonal priority and fuzzy Levenshtein matching.
 */
object BirdVoiceMatcher {

    private val numberWords = mapOf(
        "один" to 1, "одна" to 1, "одно" to 1,
        "два" to 2, "две" to 2, "пару" to 2, "пара" to 2,
        "три" to 3,
        "четыре" to 4,
        "пять" to 5,
        "шесть" to 6,
        "семь" to 7,
        "восемь" to 8,
        "девять" to 9,
        "десять" to 10,
        "пятнадцать" to 15,
        "двадцать" to 20,
        "тридцать" to 30,
        "сорок" to 40,
        "пятьдесят" to 50,
        "сто" to 100,
    )

    private val fillerWords = setOf(
        "плюс", "добавь", "добавить", "отметь", "отметить",
        "поет", "поёт", "кричит", "летит", "вижу", "слышу", "самец", "самка",
        "птица", "особь", "особи", "особей", "штук", "штуки",
    )


    private val numbers = numberWords + mapOf(
        "одиннадцать" to 11, "двенадцать" to 12, "тринадцать" to 13, "четырнадцать" to 14,
        "шестнадцать" to 16, "семнадцать" to 17, "восемнадцать" to 18, "девятнадцать" to 19,
        "шестьдесят" to 60, "семьдесят" to 70, "восемьдесят" to 80, "девяносто" to 90,
        "двести" to 200, "триста" to 300, "четыреста" to 400, "пятьсот" to 500,
        "шестьсот" to 600, "семьсот" to 700, "восемьсот" to 800, "девятьсот" to 900
    )
    private val aliases = mapOf(
        "большая синица" to listOf("большак", "большака", "большаков"),
        "зарянка" to listOf("малиновка", "малиновки", "малиновок"),
        "обыкновенная лазоревка" to listOf("лазоревка", "лазоревки", "лазоревок"),
        "обыкновенный скворец" to listOf("скворец", "скворца", "скворцов"),
        "зяблик" to listOf("зяблики"),
        "обыкновенный снегирь" to listOf("снегирь", "снегиря", "снегирей")
    )
    private fun forms(name: String): Set<String> {
        val words = name.split(' ')
        val stem = words.last().dropLast(1)
        val noun = words.last()
        val endings = when {
            noun.endsWith("ока") -> listOf(stem+"и",stem)
            noun.endsWith("ка") -> listOf(stem+"и",stem.dropLast(1)+"ок")
            noun.endsWith("ца") -> listOf(stem+"ы",stem)
            noun.endsWith("а") -> listOf(stem+"ы",stem)
            noun.endsWith("й") -> listOf(stem+"я",stem+"ев")
            noun.endsWith("ь") -> listOf(stem+"я",stem+"ей")
            noun.endsWith("ец") -> listOf(stem.dropLast(1)+"ца",stem.dropLast(1)+"цов")
            noun.lastOrNull() in "бвгджзклмнпрстфхцчшщ".toList() -> listOf(noun+"а",noun+"ов")
            else -> emptyList()
        }
        fun adjective(w: String, plural: Boolean): String {
            val root = w.dropLast(2)
            val soft = root.lastOrNull() in listOf('г','к','х','ж','ч','ш','щ')
            return when (w.takeLast(2)) {
                "ая" -> root + if (plural) (if (soft) "их" else "ых") else (if (soft) "ие" else "ые")
                "ый","ой" -> root + if (soft) "их" else "ых"
                "ий" -> root+"их"
                else -> w
            }
        }
        val result = mutableSetOf(name)
        result.addAll(aliases[name].orEmpty())
        endings.forEachIndexed { i, end ->
            val prefix = words.dropLast(1)
            result += (prefix.map { adjective(it,i==1) } + end).joinToString(" ")
            if (i==0) result += (prefix.map { adjective(it,true) } + end).joinToString(" ")
        }
        return result
    }

    val commands = listOf("отмени", "отменить", "отмени последнее", "повтори", "повторить", "еще", "плюс", "новая точка")
    fun grammar(species: List<TaxonEntity>, learned: Set<String>): List<String> =
        (species.flatMap { forms(it.ruNorm) + it.ru.lowercase().replace('-', ' ') } + numbers.keys + fillerWords + commands + learned + listOf("ещё", "пение", "зарядка", "зарядки", "зарядок", "[unk]"))
            .filter { it.isNotBlank() }.distinct()

    fun extractCountAndSpeciesPhrase(rawText: String): Pair<Int, String> {
        val tokens = TextNormalize.tokens(rawText)
        val kept = mutableListOf<String>()
        var count = 0
        var prev = 0
        var lastIndex = -1
        for ((i,tok) in tokens.withIndex()) {
            if (tok == "сорок" && count > 0 && prev !in 100..900 && kept.isEmpty()) {
                kept += tok
                continue
            }
            val n = numbers[tok] ?: tok.toIntOrNull()
            if (n == null) {
                if (tok !in fillerWords && tok != "пение") kept += tok
                continue
            }
            if (n !in 1..10000 || (prev != 0 && (i != lastIndex+1 ||
                !(prev in 100..900 && prev%100==0 && n<100 || prev in 20..90 && prev%10==0 && n<10))))
                return 0 to ""
            count += n
            prev = n
            lastIndex = i
        }
        return count.coerceAtLeast(1) to kept.joinToString(" ")
    }

    fun increment(text: String): Int? {
        val tokens = TextNormalize.tokens(text)
        if (tokens.firstOrNull() !in listOf("еще","плюс") || tokens.size < 2) return null
        val rest = tokens.drop(1)
        if (rest.any { it !in numbers && it.toIntOrNull() == null }) return null
        return extractCountAndSpeciesPhrase(rest.joinToString(" ")).first.takeIf { it > 0 }
    }

    private fun sound(text: String) = text.replace(" ","").replace("ь","").replace("ъ","")
        .map { c -> when(c) {
            'о' -> 'а'; 'е','ы' -> 'и'; 'з' -> 'с'; 'д' -> 'т'; 'б' -> 'п'
            'г' -> 'к'; 'в' -> 'ф'; 'ж' -> 'ш'; else -> c
        }}.joinToString("")

    fun findBestMatches(rawTranscript: String, species: List<TaxonEntity>,
                        seasonalPriorityCodes: Set<String>, limit: Int = 3,
                        learned: Map<String,String> = emptyMap(), regional: Set<String> = emptySet()): List<VoiceMatchResult> {
        val (count, phrase) = extractCountAndSpeciesPhrase(rawTranscript)
        if (phrase.length < 3 || rawTranscript.contains("[unk]")) return emptyList()
        val key = sound(phrase)
        return species.mapNotNull { sp ->
            val name = sp.ruNorm
            if (name.isBlank()) return@mapNotNull null
            val variants = forms(name)
            val score = when {
                phrase == name -> 110.0
                learned[phrase] == sp.code -> 105.0
                phrase in variants -> 100.0
                name == "зарянка" && phrase in listOf("зарядка","зарядки","зарядок") -> 96.0
                else -> {
                    val sim = variants.maxOf { v ->
                        val phonetic = sound(v)
                        val length = maxOf(phonetic.length,key.length)
                        if (length==0 || kotlin.math.abs(phonetic.length-key.length) > length/2) 0.0
                        else 1.0 - TextNormalize.levenshtein(key,phonetic).toDouble()/length
                    }
                    val partial = if (phrase in name.split(' ')) 68.0 else 0.0
                    maxOf(partial, sim*87) + (if (sp.code in seasonalPriorityCodes) 5 else 0) + (if (sp.code in regional) 3 else 0)
                }
            }
            if (score < 52) null else VoiceMatchResult(sp,count,score,phrase)
        }.sortedByDescending { it.score }.take(limit)
    }

    fun automatic(matches: List<VoiceMatchResult>): VoiceMatchResult? =
        matches.firstOrNull()?.takeIf { it.score >= 100 && matches.getOrNull(1)?.score != it.score }

    /**
     * Hands-free pick for driving / field dictation: immediately selects the best match
     * once confidence is above threshold (65.0) without blocking for manual finger confirmation.
     */
    fun handsFreePick(matches: List<VoiceMatchResult>): VoiceMatchResult? =
        matches.firstOrNull()?.takeIf { it.score >= 65.0 }
}
