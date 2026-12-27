package ru.rubirds.app.voice

import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.util.TextNormalize

data class VoiceMatchResult(
    val taxon: TaxonEntity,
    val count: Int,
    val score: Double,
    val matchedTranscript: String,
)

/**
 * Matches offline Vosk Russian transcripts like:
 * - "большая синица одна"
 * - "одна большая синица"
 * - "синица большая две"
 * - "три зяблика"
 * - "двух крякв вижу"
 * - "зарянка пение"
 * against the RU-BIRDS taxonomic dictionary with Russian morphology,
 * common birder aliases, reversed word order, seasonal/regional priority,
 * and phonetic Levenshtein matching.
 */
object BirdVoiceMatcher {

    private val numberWords = mapOf(
        "один" to 1, "одна" to 1, "одно" to 1, "одну" to 1, "одной" to 1, "одного" to 1, "раз" to 1,
        "два" to 2, "две" to 2, "двух" to 2, "двое" to 2, "пара" to 2, "пару" to 2, "пары" to 2,
        "три" to 3, "трех" to 3, "трёх" to 3, "трое" to 3,
        "четыре" to 4, "четырех" to 4, "четырёх" to 4, "четверо" to 4,
        "пять" to 5, "пяти" to 5,
        "шесть" to 6, "шести" to 6,
        "семь" to 7, "семи" to 7,
        "восемь" to 8, "восьми" to 8,
        "девять" to 9, "девяти" to 9,
        "десять" to 10, "десяти" to 10,
        "дюжина" to 12,
        "пятнадцать" to 15,
        "двадцать" to 20,
        "тридцать" to 30,
        "сорок" to 40,
        "пятьдесят" to 50,
        "полсотни" to 50,
        "сто" to 100,
        "сотня" to 100,
        "тысяча" to 1000, "тысячи" to 1000, "тысяч" to 1000,
    )

    private val numbers = numberWords + mapOf(
        "одиннадцать" to 11, "двенадцать" to 12, "тринадцать" to 13, "четырнадцать" to 14,
        "шестнадцать" to 16, "семнадцать" to 17, "восемнадцать" to 18, "девятнадцать" to 19,
        "шестьдесят" to 60, "семьдесят" to 70, "восемьдесят" to 80, "девяносто" to 90,
        "двести" to 200, "триста" to 300, "четыреста" to 400, "пятьсот" to 500,
        "шестьсот" to 600, "семьсот" to 700, "восемьсот" to 800, "девятьсот" to 900,
    )

    private val fillerWords = setOf(
        "плюс", "добавь", "добавить", "отметь", "отметить",
        "поет", "поёт", "поют", "кричит", "кричат", "летит", "летят",
        "вижу", "слышу", "сидит", "сидят", "плавает", "плавают",
        "самец", "самка", "самцы", "самки", "молодой", "молодая", "молодые",
        "птица", "птицы", "птиц", "особь", "особи", "особей",
        "штук", "штуки", "штука", "пение", "голос", "стая", "стайка",
    )

    // Frequent unambiguous colloquial/short names and irregular stems for birds of Russia.
    private val aliases = mapOf(
        "большая синица" to listOf("большак", "большака", "большаков", "большаки"),
        "зарянка" to listOf("малиновка", "малиновки", "малиновку", "малиновок"),
        "обыкновенная лазоревка" to listOf("лазоревка", "лазоревки", "лазоревку", "лазоревок"),
        "обыкновенный скворец" to listOf("скворец", "скворца", "скворцов", "скворцы"),
        "обыкновенный снегирь" to listOf("снегирь", "снегиря", "снегирей", "снегири"),
        "обыкновенная сорока" to listOf("сорока", "сороки", "сороку", "сорок"),
        "обыкновенный соловей" to listOf("соловей", "соловья", "соловьев", "соловьи"),
        "обыкновенный поползень" to listOf("поползень", "поползня", "поползней", "поползни"),
        "обыкновенный зяблик" to listOf("зяблик", "зяблика", "зябликов", "зяблики"),
        "обыкновенная чечетка" to listOf("чечетка", "чечетки", "чечетку", "чечеток"),
        "обыкновенная овсянка" to listOf("овсянка", "овсянки", "овсянку", "овсянок"),
        "обыкновенная зеленушка" to listOf("зеленушка", "зеленушки", "зеленушку", "зеленушек"),
        "обыкновенная пищуха" to listOf("пищуха", "пищухи", "пищуху", "пищух"),
        "обыкновенная горихвостка" to listOf("горихвостка", "горихвостки", "горихвостку", "горихвосток"),
        "обыкновенная кукушка" to listOf("кукушка", "кукушки", "кукушку", "кукушек"),
        "обыкновенная иволга" to listOf("иволга", "иволги", "иволгу", "иволг"),
        "обыкновенный дубонос" to listOf("дубонос", "дубоноса", "дубоносов", "дубоносы"),
        "обыкновенный свиристель" to listOf("свиристель", "свиристеля", "свиристелей", "свиристели"),
        "обыкновенный канюк" to listOf("канюк", "канюка", "канюков", "канюки"),
        "обыкновенный козодой" to listOf("козодой", "козодоя", "козодоев", "козодои"),
        "обыкновенный зимородок" to listOf("зимородок", "зимородка", "зимородков", "зимородки"),
        "обыкновенный жулан" to listOf("жулан", "жулана", "жуланов", "жуланы"),
        "обыкновенная пустельга" to listOf("пустельга", "пустельги", "пустельгу", "пустельг"),
        "обыкновенный ремез" to listOf("ремез", "ремеза", "ремезов", "ремезы"),
        "обыкновенная чечевица" to listOf("чечевица", "чечевицы", "чечевицу", "чечевиц"),
        "обыкновенный чиж" to listOf("чиж", "чижа", "чижей", "чижи"),
        "обыкновенный щегол" to listOf("щегол", "щегла", "щеглов", "щеглы"),
        "черноголовый щегол" to listOf("щегол", "щегла", "щеглов", "щеглы"),
        "большой пестрый дятел" to listOf("бпд", "пестрый дятел", "дятел"),
        "малый пестрый дятел" to listOf("мпд"),
        "пеночка теньковка" to listOf("теньковка", "теньковки", "теньковку", "теньковок"),
        "пеночка весничка" to listOf("весничка", "веснички", "весничку", "весничек"),
        "пеночка трещотка" to listOf("трещотка", "трещотки", "трещотку", "трещоток"),
        "зяблик" to listOf("зяблики", "зяблика", "зябликов"),
        "кряква" to listOf("кряквы", "крякву", "крякв"),
        "грач" to listOf("грача", "грачей", "грачи"),
        "чиж" to listOf("чижа", "чижей", "чижи"),
        "щегол" to listOf("щегла", "щеглов", "щеглы"),
        "снегирь" to listOf("снегиря", "снегирей", "снегири"),
        "свиристель" to listOf("свиристеля", "свиристелей", "свиристели"),
        "соловей" to listOf("соловья", "соловьев", "соловьи"),
        "воробей" to listOf("воробья", "воробьев", "воробьи"),
        "домовый воробей" to listOf("домовой воробей", "домовых воробьев", "домовые воробьи"),
        "полевой воробей" to listOf("полевых воробьев", "полевые воробьи"),
        "черный дрозд" to listOf("черного дрозда", "черных дроздов", "черные дрозды"),
        "певчий дрозд" to listOf("певчего дрозда", "певчих дроздов", "певчие дрозды"),
        "белая трясогузка" to listOf("трясогузка", "трясогузки", "трясогузку", "трясогузок"),
        "серая ворона" to listOf("ворона", "вороны", "ворону", "ворон"),
        "черная ворона" to listOf("ворона", "вороны", "ворону", "ворон"),
        "желтоголовый королек" to listOf("королек", "королька", "корольков", "корольки"),
        "желтоголовый королёк" to listOf("королек", "королька", "корольков", "корольки"),
        "длиннохвостая синица" to listOf("ополовник", "ополовника", "ополовников", "ополовники"),
        "озерная чайка" to listOf("озерка", "озерки", "озерок"),
        "сизая чайка" to listOf("сизая", "сизых чаек", "сизые чайки"),
        "красноголовый нырок" to listOf("красноголовик", "красноголовика", "красноголовиков"),
        "хохлатая чернеть" to listOf("хохлуша", "хохлатых чернетей"),
        "чирок трескунок" to listOf("трескунок", "трескунка", "трескунков"),
        "чирок свистунок" to listOf("свистунок", "свистунка", "свистунков"),
        "серая неясыть" to listOf("неясыть", "неясыти", "неясытей"),
        "ушастая сова" to listOf("ушастик", "ушастика", "ушастиков"),
        "белоспинный дятел" to listOf("белоспинник", "белоспинника", "белоспинников"),
        "средний пестрый дятел" to listOf("спд"),
    )

    // Common Vosk mishearings for birds of Russia (score 96: hands-free adds, automatic asks confirmation).
    private val voskMishearings = mapOf(
        "зарянка" to listOf("зарядка", "зарядки", "зарядок", "зарядку"),
        "большая синица" to listOf("большая снится", "больше синица", "большие снится"),
        "зяблик" to listOf("зяблек", "зяблека", "зяблеков"),
        "лазоревка" to listOf("лазаревка", "лазаревки", "лазаревок"),
        "обыкновенная лазоревка" to listOf("лазаревка", "лазаревки", "лазаревок"),
        "пеночка теньковка" to listOf("тень ковка", "пень ковка", "теньковка"),
        "поползень" to listOf("пополз инь", "пополз не"),
        "королек" to listOf("коралек", "каралек"),
        "желтоголовый королек" to listOf("желтоголовый коралек", "коралек"),
    )

    private val sibilants = setOf('г', 'к', 'х', 'ж', 'ч', 'ш', 'щ')
    private val consonants = "бвгджзклмнпрстфхцчшщ".toSet()

    // Irregular stems / fleeted vowels frequent in Russian bird names.
    private val nounOverrides = mapOf(
        "воробей" to listOf("воробья", "воробьев", "воробьи"),
        "соловей" to listOf("соловья", "соловьев", "соловьи"),
        "орел" to listOf("орла", "орлов", "орлы"),
        "орёл" to listOf("орла", "орлов", "орлы"),
        "щегол" to listOf("щегла", "щеглов", "щеглы"),
        "дятел" to listOf("дятла", "дятлов", "дятлы"),
        "перепел" to listOf("перепела", "перепелов", "перепелы"),
        "поползень" to listOf("поползня", "поползней", "поползни"),
        "королек" to listOf("королька", "корольков", "корольки"),
        "королёк" to listOf("королька", "корольков", "корольки"),
        "конек" to listOf("конька", "коньков", "коньки"),
        "конёк" to listOf("конька", "коньков", "коньки"),
        "чирок" to listOf("чирка", "чирков", "чирки"),
        "песочник" to listOf("песочника", "песочников", "песочники"),
        "черныш" to listOf("черныша", "чернышей", "черныши"),
        "грач" to listOf("грача", "грачей", "грачи"),
        "чиж" to listOf("чижа", "чижей", "чижи"),
        "стриж" to listOf("стрижа", "стрижей", "стрижи"),
        "сыч" to listOf("сыча", "сычей", "сычи"),
        "дергач" to listOf("дергача", "дергачей", "дергачи"),
        "чеглок" to listOf("чеглока", "чеглоков", "чеглоки"),
        "выпь" to listOf("выпи", "выпей", "выпи"),
        "неясыть" to listOf("неясыти", "неясытей"),
        "желна" to listOf("желны", "желну", "желн"),
        "цапля" to listOf("цапли", "цаплю", "цапель"),
        "зяблик" to listOf("зяблика", "зябликов", "зяблики"),
        "скворец" to listOf("скворца", "скворцов", "скворцы"),
        "снегирь" to listOf("снегиря", "снегирей", "снегири"),
        "свиристель" to listOf("свиристеля", "свиристелей", "свиристели"),
        "лебедь" to listOf("лебедя", "лебедей", "лебеди"),
        "гусь" to listOf("гуся", "гусей", "гуси"),
        "журавль" to listOf("журавля", "журавлей", "журавли"),
        "голубь" to listOf("голубя", "голубей", "голуби"),
        "пустельга" to listOf("пустельги", "пустельгу", "пустельг"),
        "олуша" to listOf("олуши", "олушу", "олуш"),
        "кряква" to listOf("кряквы", "крякву", "крякв"),
        "чайка" to listOf("чайки", "чайку", "чаек"),
        "галка" to listOf("галки", "галку", "галок"),
        "сойка" to listOf("сойки", "сойку", "соек"),
        "утка" to listOf("утки", "утку", "уток"),
        "поганка" to listOf("поганки", "поганку", "поганок"),
        "кукушка" to listOf("кукушки", "кукушку", "кукушек"),
        "синица" to listOf("синицы", "синицу", "синиц"),
        "сорока" to listOf("сороки", "сороку", "сорок"),
        "ворона" to listOf("вороны", "ворону", "ворон"),
    )

    private fun inflectNoun(noun: String): Triple<List<String>, List<String>, List<String>> {
        // Returns (genitive/plural-nom, genitive-plural, accusative-singular)
        nounOverrides[noun]?.let { list ->
            val gs = list.getOrNull(0)
            val gp = list.getOrNull(1)
            val pn = list.getOrNull(2)
            return Triple(
                listOfNotNull(gs, pn).distinct(),
                listOfNotNull(gp),
                listOfNotNull(if (noun.endsWith("а")) noun.dropLast(1) + "у" else if (noun.endsWith("я")) noun.dropLast(1) + "ю" else gs),
            )
        }
        val stem = noun.dropLast(1)
        val prev = stem.lastOrNull()
        return when {
            noun.endsWith("ока") -> Triple(listOf(stem + "и"), listOf(stem), listOf(stem + "у"))
            noun.endsWith("ка") && stem.length >= 2 -> {
                val base = stem.dropLast(1)
                val genPl = when {
                    base.endsWith("й") -> base.dropLast(1) + "ек"
                    base.endsWith("ь") -> base.dropLast(1) + "ек"
                    base.lastOrNull() in sibilants -> base + "ек"
                    else -> base + "ок"
                }
                Triple(listOf(stem + "и"), listOf(genPl), listOf(stem + "у"))
            }
            noun.endsWith("ца") -> Triple(listOf(stem + "ы"), listOf(stem), listOf(stem + "у"))
            noun.endsWith("а") -> {
                val plEnd = if (prev in sibilants) "и" else "ы"
                Triple(listOf(stem + plEnd), listOf(stem), listOf(stem + "у"))
            }
            noun.endsWith("я") -> Triple(listOf(stem + "и"), listOf(stem + "ь", stem + "ей"), listOf(stem + "ю"))
            noun.endsWith("й") -> Triple(listOf(stem + "я", stem + "и"), listOf(stem + "ев"), listOf(stem + "я"))
            noun.endsWith("ь") -> Triple(listOf(stem + "я", stem + "и"), listOf(stem + "ей"), listOf(stem + "я"))
            noun.endsWith("ец") && noun.length > 3 -> {
                val b = noun.dropLast(2)
                Triple(listOf(b + "ца", b + "цы"), listOf(b + "цов"), listOf(b + "ца"))
            }
            noun.endsWith("ок") && noun.length > 4 -> {
                val b = noun.dropLast(2)
                Triple(listOf(b + "ка", b + "ки"), listOf(b + "ков"), listOf(b + "ка"))
            }
            noun.endsWith("ч") || noun.endsWith("ж") || noun.endsWith("ш") || noun.endsWith("щ") ->
                Triple(listOf(noun + "а", noun + "и"), listOf(noun + "ей"), listOf(noun + "а"))
            noun.lastOrNull() in consonants -> {
                val plNomEnd = if (noun.lastOrNull() in sibilants) "и" else "ы"
                Triple(listOf(noun + "а", noun + plNomEnd), listOf(noun + "ов"), listOf(noun + "а"))
            }
            else -> Triple(emptyList(), emptyList(), emptyList())
        }
    }

    private fun inflectAdjective(w: String, mode: String): String {
        if (w.length < 4) return w
        val root = w.dropLast(2)
        val soft = root.lastOrNull() in sibilants
        return when (w.takeLast(2)) {
            "ая" -> when (mode) {
                "acc_sg" -> root + "ую"
                "gen_sg" -> root + if (soft) "ой" else "ой"
                "pl_nom" -> root + if (soft) "ие" else "ые"
                "pl_gen" -> root + if (soft) "их" else "ых"
                else -> w
            }
            "яя" -> when (mode) {
                "acc_sg" -> root + "юю"
                "gen_sg" -> root + "ей"
                "pl_nom" -> root + "ие"
                "pl_gen" -> root + "их"
                else -> w
            }
            "ый", "ой" -> when (mode) {
                "acc_sg", "gen_sg" -> root + if (soft) "его" else "ого"
                "pl_nom" -> root + if (soft) "ие" else "ые"
                "pl_gen" -> root + if (soft) "их" else "ых"
                else -> w
            }
            "ий" -> when (mode) {
                "acc_sg", "gen_sg" -> root + "его"
                "pl_nom" -> root + "ие"
                "pl_gen" -> root + "их"
                else -> w
            }
            else -> w
        }
    }

    private fun forms(name: String): Set<String> {
        val result = mutableSetOf(name)
        aliases[name]?.let { result.addAll(it) }
        val words = name.split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return result

        val noun = words.last()
        val prefix = words.dropLast(1)
        val (gsAndPn, genPl, accSg) = inflectNoun(noun)

        // Singular nominative + reversed word order (e.g., "синица большая")
        if (prefix.size == 1) {
            result += "$noun ${prefix[0]}"
        } else if (prefix.size == 2) {
            result += "$noun ${prefix[0]} ${prefix[1]}"
        }

        // Genitive singular / nominative plural forms
        for (end in gsAndPn) {
            result += (prefix.map { inflectAdjective(it, "pl_nom") } + end).joinToString(" ")
            result += (prefix.map { inflectAdjective(it, "pl_gen") } + end).joinToString(" ")
            result += (prefix.map { inflectAdjective(it, "gen_sg") } + end).joinToString(" ")
        }
        // Genitive plural forms ("пять больших синиц", "три зяблика")
        for (end in genPl) {
            result += (prefix.map { inflectAdjective(it, "pl_gen") } + end).joinToString(" ")
        }
        // Accusative singular ("одну большую синицу")
        for (end in accSg) {
            result += (prefix.map { inflectAdjective(it, "acc_sg") } + end).joinToString(" ")
        }
        return result
    }

    val commands = listOf("отмени", "отменить", "отмени последнее", "повтори", "повторить", "еще", "плюс", "новая точка")

    /**
     * Builds a compact single-word grammar for Vosk.
     * Single tokens keep Kaldi's runtime G.fst smaller and allow free word order
     * ("большая синица одна", "одна большая синица", "синица большая 1").
     */
    fun grammar(species: List<TaxonEntity>, learned: Set<String>): List<String> {
        val tokens = linkedSetOf<String>()
        fun addPhraseWords(text: String) {
            for (tok in TextNormalize.tokens(text)) {
                if (tok.isNotBlank()) tokens += tok
            }
        }
        for (sp in species) {
            val norm = sp.ruNorm
            if (norm.isBlank()) continue
            addPhraseWords(norm)
            addPhraseWords(sp.ru)
            for (form in forms(norm)) addPhraseWords(form)
            voskMishearings[norm]?.forEach { addPhraseWords(it) }
        }
        tokens.addAll(numbers.keys)
        tokens.addAll(fillerWords)
        for (cmd in commands) addPhraseWords(cmd)
        for (l in learned) addPhraseWords(l)
        tokens += "ещё"
        tokens += "[unk]"
        return tokens.toList()
    }

    fun extractCountAndSpeciesPhrase(rawText: String): Pair<Int, String> {
        val tokens = TextNormalize.tokens(rawText).filter { it != "unk" }
        val kept = mutableListOf<String>()
        var count = 0
        var prev = 0
        var lastIndex = -1
        for ((i, tok) in tokens.withIndex()) {
            // "сорок" after a count when no species word has appeared yet may be the bird "сорока" in genitive plural ("две сорок").
            if (tok == "сорок" && count > 0 && prev !in 100..900 && kept.isEmpty()) {
                kept += tok
                continue
            }
            val n = numbers[tok] ?: tok.toIntOrNull()
            if (n == null) {
                if (tok !in fillerWords) kept += tok
                continue
            }
            if (n !in 1..10000 || (prev != 0 && (i != lastIndex + 1 ||
                    !(prev in 100..900 && prev % 100 == 0 && n < 100 ||
                        prev in 20..90 && prev % 10 == 0 && n < 10 ||
                        n == 1000 && prev in 1..999)))
            ) {
                return 0 to ""
            }
            if (n == 1000 && prev in 1..999) {
                count = (count - prev) + prev * 1000
                prev *= 1000
            } else {
                count += n
                prev = n
            }
            lastIndex = i
        }
        return count.coerceAtLeast(1) to kept.joinToString(" ")
    }

    fun increment(text: String): Int? {
        val tokens = TextNormalize.tokens(text).filter { it != "unk" }
        if (tokens.firstOrNull() !in listOf("еще", "плюс") || tokens.size < 2) return null
        val rest = tokens.drop(1)
        if (rest.any { it !in numbers && it.toIntOrNull() == null }) return null
        return extractCountAndSpeciesPhrase(rest.joinToString(" ")).first.takeIf { it > 0 }
    }

    private fun sound(text: String): String {
        val raw = text.replace(" ", "").replace("-", "").replace("ь", "").replace("ъ", "")
            .map { c ->
                when (c) {
                    'ё' -> 'и'; 'е', 'э', 'ы' -> 'и'; 'й' -> 'и'
                    'о' -> 'а'; 'ю' -> 'у'; 'я' -> 'а'
                    'з' -> 'с'; 'д' -> 'т'; 'б' -> 'п'
                    'г' -> 'к'; 'в' -> 'ф'; 'ж' -> 'ш'
                    else -> c
                }
            }
        val sb = StringBuilder(raw.size)
        var last = '\u0000'
        for (c in raw) {
            if (c != last) {
                sb.append(c)
                last = c
            }
        }
        return sb.toString()
    }

    fun findBestMatches(
        rawTranscript: String,
        species: List<TaxonEntity>,
        seasonalPriorityCodes: Set<String>,
        limit: Int = 3,
        learned: Map<String, String> = emptyMap(),
        regional: Set<String> = emptySet(),
    ): List<VoiceMatchResult> {
        val (count, phrase) = extractCountAndSpeciesPhrase(rawTranscript)
        if (phrase.length < 3 || rawTranscript.contains("[unk]")) return emptyList()
        val key = sound(phrase)
        val phraseTokens = phrase.split(' ').filter { it.isNotBlank() }
        val phraseSorted = if (phraseTokens.size > 1) phraseTokens.sorted().joinToString(" ") else ""

        return species.mapNotNull { sp ->
            val name = sp.ruNorm
            if (name.isBlank()) return@mapNotNull null
            val variants = forms(name)
            val nameTokens = name.split(' ').filter { it.isNotBlank() }
            val nameSorted = if (nameTokens.size > 1) nameTokens.sorted().joinToString(" ") else ""
            val mishearings = voskMishearings[name].orEmpty()

            val score = when {
                phrase == name -> 110.0
                learned[phrase] == sp.code -> 105.0
                phrase in variants -> 100.0
                phraseSorted.isNotEmpty() && phraseSorted == nameSorted -> 100.0
                phrase in mishearings -> 96.0
                else -> {
                    val sim = variants.maxOf { v ->
                        val phonetic = sound(v)
                        val length = maxOf(phonetic.length, key.length)
                        if (length == 0 || kotlin.math.abs(phonetic.length - key.length) > length / 2) 0.0
                        else 1.0 - TextNormalize.levenshtein(key, phonetic).toDouble() / length
                    }
                    val partial = if (phraseTokens.size == 1 && phrase in nameTokens) 68.0 else 0.0
                    val bonus = (if (sp.code in seasonalPriorityCodes) 5 else 0) + (if (sp.code in regional) 3 else 0)
                    maxOf(partial, sim * 87) + bonus
                }
            }
            if (score < 52) null else VoiceMatchResult(sp, count, score, phrase)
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
