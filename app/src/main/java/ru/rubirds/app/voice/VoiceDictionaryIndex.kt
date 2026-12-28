package ru.rubirds.app.voice

import ru.rubirds.app.data.local.TaxonEntity

private val latinCatalogSuffix = Regex("\\s*\\([A-Z][a-z]+(?:\\s+[a-z][a-z-]+){0,2}\\)\\s*$")

internal fun russianCatalogName(label: String): String = label.replace(latinCatalogSuffix, "").trim()

/**
 * Reproducible voice dictionary and fast search index built directly from the
 * authoritative RU-BIRDS [TaxonEntity] catalog plus editable alias/error maps.
 *
 * Pure Kotlin (zero Android dependencies) so it can be unit-tested on the JVM
 * against the entire species catalog.
 */
class VoiceDictionaryIndex(
    val species: List<TaxonEntity>,
    aliasesByCanonical: Map<String, List<String>> = emptyMap(),
    recognitionErrorsByHeard: Map<String, String> = emptyMap(),
) {
    val exactCanonical = HashMap<String, MutableList<TaxonEntity>>()
    val exactAlias = HashMap<String, MutableList<TaxonEntity>>()
    val morphForms = HashMap<String, MutableList<TaxonEntity>>()
    val wordOrderKeys = HashMap<String, MutableList<TaxonEntity>>()
    val errorForms = HashMap<String, MutableList<TaxonEntity>>()
    val phoneticIndex = HashMap<String, MutableList<TaxonEntity>>()
    val bigramBuckets = HashMap<String, MutableList<TaxonEntity>>()
    val genusIndex = HashMap<String, MutableList<TaxonEntity>>()
    val taxonWords = HashSet<String>()
    val entriesByTaxon = HashMap<String, TaxonEntry>()
    val maxPhraseTokens: Int
    val stats: VoiceDictionaryStats

    data class TaxonEntry(
        val taxon: TaxonEntity,
        val normName: String,
        val tokens: List<String>,
        val sortedKey: String,
        val aliases: Set<String>,
        val forms: Set<String>,
        val phoneticKeys: Set<String>,
    )

    init {
        val namedSpecies = species.map { taxon ->
            // Catalog labels can append a scientific name to the Russian name used in speech.
            taxon to VoiceTextNormalizer.normalize(russianCatalogName(taxon.ru))
        }
        val byNorm = HashMap<String, MutableList<TaxonEntity>>()
        var aliasTotal = 0
        var formsTotal = 0
        var longest = 1

        // Precompute word-order-independent alias map so "большая синица" attaches to "синица большая"
        val aliasesBySorted = HashMap<String, MutableList<String>>()
        for ((k, list) in aliasesByCanonical) {
            val kn = VoiceTextNormalizer.normalize(k)
            val ks = kn.split(' ').filter { it.isNotEmpty() }.sorted().joinToString(" ")
            aliasesBySorted.getOrPut(ks) { mutableListOf() }.addAll(list)
        }

        // 1. Index canonical names first
        for ((sp, norm) in namedSpecies) {
            if (norm.isBlank()) continue
            byNorm.getOrPut(norm) { mutableListOf() }.add(sp)
            exactCanonical.getOrPut(norm) { mutableListOf() }.add(sp)
            val toks = norm.split(' ').filter { it.isNotEmpty() }
            if (toks.size > longest) longest = toks.size
            taxonWords.addAll(toks)
            if (toks.size > 1) {
                val sorted = toks.sorted().joinToString(" ")
                wordOrderKeys.getOrPut(sorted) { mutableListOf() }.addUnique(sp)
                // Index each significant word for ambiguity/genus lookup
                for (t in toks) {
                    if (t.length >= 3) {
                        genusIndex.getOrPut(t) { mutableListOf() }.addUnique(sp)
                    }
                }
                val nounWord = pickHeadNoun(toks)
                val (g1, g2, g3) = inflectNoun(nounWord)
                for (nf in g1 + g2 + g3) {
                    if (nf.length >= 3) {
                        genusIndex.getOrPut(nf) { mutableListOf() }.addUnique(sp)
                    }
                }
            } else if (toks.size == 1 && toks[0].length >= 3) {
                genusIndex.getOrPut(toks[0]) { mutableListOf() }.addUnique(sp)
            }
        }

        // 2. Attach verified aliases and generate morphological forms for every species
        for ((sp, norm) in namedSpecies) {
            if (norm.isBlank()) continue
            val toks = norm.split(' ').filter { it.isNotEmpty() }
            val sortedKey = if (toks.size > 1) toks.sorted().joinToString(" ") else norm

            val spAliases = linkedSetOf<String>()
            aliasesByCanonical[norm]?.forEach { raw ->
                val a = VoiceTextNormalizer.normalize(raw)
                if (a.isNotBlank() && a != norm) spAliases += a
            }
            aliasesBySorted[sortedKey]?.forEach { raw ->
                val a = VoiceTextNormalizer.normalize(raw)
                if (a.isNotBlank() && a != norm) spAliases += a
            }
            aliasTotal += spAliases.size

            val spForms = linkedSetOf<String>()
            spForms += norm
            spForms.addAll(generateForms(norm))
            for (a in spAliases) {
                exactAlias.getOrPut(a) { mutableListOf() }.addUnique(sp)
                val aToks = a.split(' ').filter { it.isNotEmpty() }
                if (aToks.size > longest) longest = aToks.size
                taxonWords.addAll(aToks)
                if (aToks.size > 1) {
                    wordOrderKeys.getOrPut(aToks.sorted().joinToString(" ")) { mutableListOf() }.addUnique(sp)
                }
                for (t in aToks) {
                    if (t.length >= 3) {
                        genusIndex.getOrPut(t) { mutableListOf() }.addUnique(sp)
                    }
                }
                spForms += a
                spForms.addAll(generateForms(a))
            }
            formsTotal += spForms.size

            val pKeys = HashSet<String>(spForms.size)
            for (f in spForms) {
                morphForms.getOrPut(f) { mutableListOf() }.addUnique(sp)
                val pk = VoiceTextNormalizer.phoneticKey(f)
                if (pk.length >= 3) {
                    pKeys += pk
                    phoneticIndex.getOrPut(pk) { mutableListOf() }.addUnique(sp)
                }
                val fToks = f.split(' ').filter { it.isNotEmpty() }
                if (fToks.size > longest) longest = fToks.size
                if (fToks.size > 1) {
                    wordOrderKeys.getOrPut(fToks.sorted().joinToString(" ")) { mutableListOf() }.addUnique(sp)
                }
            }

            // Index character trigrams of canonical name for fast fuzzy candidate narrowing
            val compact = norm.replace(" ", "")
            if (compact.length >= 3) {
                for (i in 0..compact.length - 3) {
                    val tg = compact.substring(i, i + 3)
                    bigramBuckets.getOrPut(tg) { mutableListOf() }.addUnique(sp)
                }
            }

            entriesByTaxon[sp.code] = TaxonEntry(
                taxon = sp,
                normName = norm,
                tokens = toks,
                sortedKey = sortedKey,
                aliases = spAliases,
                forms = spForms,
                phoneticKeys = pKeys,
            )
        }

        // 3. Attach known speech-to-text recognition errors
        for ((heardRaw, canonicalRaw) in recognitionErrorsByHeard) {
            val heard = VoiceTextNormalizer.normalize(heardRaw)
            val target = VoiceTextNormalizer.normalize(canonicalRaw)
            if (heard.isBlank() || target.isBlank()) continue
            val exactTargets = (exactCanonical[target].orEmpty() + exactAlias[target].orEmpty()).distinctBy { it.code }
            val reorderedTargets = wordOrderKeys[target.split(' ').sorted().joinToString(" ")].orEmpty()
                .distinctBy { it.code }
            // Correction values can use natural word order while the catalog stores noun first.
            val matchedSpecies = exactTargets.ifEmpty { reorderedTargets.takeIf { it.size == 1 }.orEmpty() }
            for (sp in matchedSpecies.distinctBy { it.code }) {
                errorForms.getOrPut(heard) { mutableListOf() }.addUnique(sp)
                val hToks = heard.split(' ').filter { it.isNotEmpty() }
                if (hToks.size > longest) longest = hToks.size
            }
        }

        // 4. Detect conflicting aliases (same alias pointing to 2+ distinct species)
        val conflicts = mutableListOf<String>()
        for ((alias, list) in exactAlias) {
            val distinct = list.distinctBy { it.code }
            if (distinct.size > 1) {
                conflicts += "$alias -> ${distinct.joinToString(", ") { it.ru }}"
            }
        }

        val total = species.size
        val covered = entriesByTaxon.size
        val pct = if (total == 0) 0.0 else (covered * 100.0) / total
        maxPhraseTokens = longest.coerceAtMost(5)
        stats = VoiceDictionaryStats(
            totalSpecies = total,
            coveredSpecies = covered,
            coveragePercent = pct,
            aliasCount = aliasTotal,
            generatedFormsCount = formsTotal,
            conflictCount = conflicts.size,
            conflicts = conflicts,
        )
    }

    /** Check whether a normalized phrase exactly matches any canonical, alias, morph, word-order, or error entry. */
    fun hasDirectPhrase(phrase: String): Boolean =
        phrase in exactCanonical ||
            phrase in exactAlias ||
            phrase in morphForms ||
            phrase in errorForms ||
            (phrase.contains(' ') && phrase.split(' ').sorted().joinToString(" ") in wordOrderKeys)

    /** Fast candidate narrowing for fuzzy/phonetic matching using trigram overlap. */
    fun fuzzyCandidates(phrase: String, maxCandidates: Int = 80): List<TaxonEntity> {
        val compact = phrase.replace(" ", "")
        if (compact.length < 3) return emptyList()
        val counts = HashMap<String, Pair<TaxonEntity, Int>>()
        for (i in 0..compact.length - 3) {
            val tg = compact.substring(i, i + 3)
            val list = bigramBuckets[tg] ?: continue
            // Skip overly generic trigrams to stay fast
            if (list.size > 400) continue
            for (sp in list) {
                val prev = counts[sp.code]
                counts[sp.code] = sp to ((prev?.second ?: 0) + 1)
            }
        }
        if (counts.isEmpty()) return emptyList()
        return counts.values
            .sortedByDescending { it.second }
            .take(maxCandidates)
            .map { it.first }
    }

    /**
     * Compact contextual biasing list (up to [limit] entries) for Android 13+ EXTRA_BIASING_STRINGS.
     * Prioritizes active card species, recent species, regional species, and error-prone names.
     */
    fun biasingStrings(
        regionalCodes: Set<String> = emptySet(),
        recentCodes: Set<String> = emptySet(),
        activeCodes: Set<String> = emptySet(),
        limit: Int = 100,
    ): List<String> {
        val out = linkedSetOf<String>()
        val byCode = species.associateBy { it.code }
        for (code in activeCodes) byCode[code]?.ru?.let { out += it }
        for (code in recentCodes) byCode[code]?.ru?.let { out += it }
        for (code in regionalCodes) {
            if (out.size >= limit) break
            byCode[code]?.ru?.let { out += it }
        }
        for (sp in species) {
            if (out.size >= limit) break
            out += sp.ru
        }
        return out.take(limit)
    }

    /**
     * Builds a Vosk grammar list directly from this [VoiceDictionaryIndex] instead of legacy BirdVoiceMatcher.
     * Includes canonical names, word-order permutations, verified aliases, morphological forms,
     * Russian numerals, control commands, and `[unk]`.
     */
    fun buildVoskGrammar(
        personalPhrases: Collection<String> = emptyList(),
        includeCommands: Boolean = true,
        includeNumbers: Boolean = true,
    ): List<String> {
        val out = linkedSetOf<String>()
        for (entry in entriesByTaxon.values) {
            out += entry.normName
            out.addAll(entry.aliases)
            out.addAll(entry.forms)
        }
        for (raw in personalPhrases) {
            val n = VoiceTextNormalizer.normalize(raw)
            if (n.isNotBlank()) out += n
        }
        // Multi-species phrases ("большая синица и поползень") need conjunction/preposition words in the grammar.
        out.addAll(listOf("и", "а", "с", "в", "на", "по"))
        if (includeNumbers) {
            out.addAll(
                listOf(
                    "ноль", "один", "одна", "одно", "одну", "два", "две", "двух",
                    "три", "трех", "четыре", "четырех", "пять", "шесть", "семь",
                    "восемь", "девять", "десять", "одиннадцать", "двенадцать",
                    "тринадцать", "четырнадцать", "пятнадцать", "шестнадцать",
                    "семнадцать", "восемнадцать", "девятнадцать", "двадцать",
                    "тридцать", "сорок", "пятьдесят", "шестьдесят", "семьдесят",
                    "восемьдесят", "девяносто", "сто", "двести", "триста",
                    "четыреста", "пятьсот", "тысяча", "пара", "пару", "десяток",
                    "несколько", "много", "стая", "около", "примерно", "штук", "штуки",
                )
            )
        }
        if (includeCommands) {
            out.addAll(
                listOf(
                    "еще одна", "еще две", "еще три", "еще пять", "добавь", "плюс",
                    "отмени", "отменить", "отмена", "отмени последнее", "удали последнее",
                    "повтори", "повторить", "что записано",
                    "сколько всего", "сколько видов", "сколько", "итог", "итого",
                    "исправь на", "замени на", "всего", "должно быть",
                    "пауза", "продолжить", "продолжи",
                    "завершить", "заверши", "остановить", "останови", "стоп",
                    "новая точка",
                )
            )
        }
        out += "[unk]"
        return out.toList()
    }

    /** Returns true if [word] is an ambiguous single word shared by 2+ species (not an unambiguous canonical/alias). */
    fun isAmbiguousSingleWord(word: String): Boolean {
        val exactCount = (exactCanonical[word].orEmpty() + exactAlias[word].orEmpty()).distinctBy { it.code }.size
        if (exactCount == 1) return false
        val genusCount = genusIndex[word]?.size ?: 0
        return genusCount >= 2 || exactCount >= 2
    }

    /** Returns true if [word] looks like a Russian adjective ("большая", "малый", "серая", etc.). */
    fun isAdjectiveToken(word: String): Boolean = isAdjectiveLike(word)

    companion object {
        private val sibilants = setOf('г', 'к', 'х', 'ж', 'ч', 'ш', 'щ')
        private val consonants = "бвгджзклмнпрстфхцчшщ".toSet()

        /** Named Russian noun paradigm avoiding fragile positional lists. */
        data class NounForms(
            val genSg: String? = null,
            val nomPl: String? = null,
            val genPl: String? = null,
            val accSg: String? = null,
        )

        private val nounOverrides: Map<String, NounForms> = mapOf(
            "воробей" to NounForms(genSg = "воробья", nomPl = "воробьи", genPl = "воробьев", accSg = "воробья"),
            "соловей" to NounForms(genSg = "соловья", nomPl = "соловьи", genPl = "соловьев", accSg = "соловья"),
            "орел" to NounForms(genSg = "орла", nomPl = "орлы", genPl = "орлов", accSg = "орла"),
            "щегол" to NounForms(genSg = "щегла", nomPl = "щеглы", genPl = "щеглов", accSg = "щегла"),
            "дятел" to NounForms(genSg = "дятла", nomPl = "дятлы", genPl = "дятлов", accSg = "дятла"),
            "перепел" to NounForms(genSg = "перепела", nomPl = "перепелы", genPl = "перепелов", accSg = "перепела"),
            "поползень" to NounForms(genSg = "поползня", nomPl = "поползни", genPl = "поползней", accSg = "поползня"),
            "королек" to NounForms(genSg = "королька", nomPl = "корольки", genPl = "корольков", accSg = "королька"),
            "конек" to NounForms(genSg = "конька", nomPl = "коньки", genPl = "коньков", accSg = "конька"),
            "чирок" to NounForms(genSg = "чирка", nomPl = "чирки", genPl = "чирков", accSg = "чирка"),
            "черныш" to NounForms(genSg = "черныша", nomPl = "черныши", genPl = "чернышей", accSg = "черныша"),
            "грач" to NounForms(genSg = "грача", nomPl = "грачи", genPl = "грачей", accSg = "грача"),
            "чиж" to NounForms(genSg = "чижа", nomPl = "чижи", genPl = "чижей", accSg = "чижа"),
            "стриж" to NounForms(genSg = "стрижа", nomPl = "стрижи", genPl = "стрижей", accSg = "стрижа"),
            "сыч" to NounForms(genSg = "сыча", nomPl = "сычи", genPl = "сычей", accSg = "сыча"),
            "дергач" to NounForms(genSg = "дергача", nomPl = "дергачи", genPl = "дергачей", accSg = "дергача"),
            "чеглок" to NounForms(genSg = "чеглока", nomPl = "чеглоки", genPl = "чеглоков", accSg = "чеглока"),
            "выпь" to NounForms(genSg = "выпи", nomPl = "выпи", genPl = "выпей", accSg = "выпь"),
            "неясыть" to NounForms(genSg = "неясыти", nomPl = "неясыти", genPl = "неясытей", accSg = "неясыть"),
            "желна" to NounForms(genSg = "желны", nomPl = "желны", genPl = "желн", accSg = "желну"),
            "цапля" to NounForms(genSg = "цапли", nomPl = "цапли", genPl = "цапель", accSg = "цаплю"),
            "зяблик" to NounForms(genSg = "зяблика", nomPl = "зяблики", genPl = "зябликов", accSg = "зяблика"),
            "скворец" to NounForms(genSg = "скворца", nomPl = "скворцы", genPl = "скворцов", accSg = "скворца"),
            "снегирь" to NounForms(genSg = "снегиря", nomPl = "снегири", genPl = "снегирей", accSg = "снегиря"),
            "свиристель" to NounForms(genSg = "свиристеля", nomPl = "свиристели", genPl = "свиристелей", accSg = "свиристеля"),
            "лебедь" to NounForms(genSg = "лебедя", nomPl = "лебеди", genPl = "лебедей", accSg = "лебедя"),
            "гусь" to NounForms(genSg = "гуся", nomPl = "гуси", genPl = "гусей", accSg = "гуся"),
            "журавль" to NounForms(genSg = "журавля", nomPl = "журавли", genPl = "журавлей", accSg = "журавля"),
            "голубь" to NounForms(genSg = "голубя", nomPl = "голуби", genPl = "голубей", accSg = "голубя"),
            "пустельга" to NounForms(genSg = "пустельги", nomPl = "пустельги", genPl = "пустельг", accSg = "пустельгу"),
            "олуша" to NounForms(genSg = "олуши", nomPl = "олуши", genPl = "олуш", accSg = "олушу"),
            "кряква" to NounForms(genSg = "кряквы", nomPl = "кряквы", genPl = "крякв", accSg = "крякву"),
            "чайка" to NounForms(genSg = "чайки", nomPl = "чайки", genPl = "чаек", accSg = "чайку"),
            "крачка" to NounForms(genSg = "крачки", nomPl = "крачки", genPl = "крачек", accSg = "крачку"),
            "галка" to NounForms(genSg = "галки", nomPl = "галки", genPl = "галок", accSg = "галку"),
            "сойка" to NounForms(genSg = "сойки", nomPl = "сойки", genPl = "соек", accSg = "сойку"),
            "утка" to NounForms(genSg = "утки", nomPl = "утки", genPl = "уток", accSg = "утку"),
            "поганка" to NounForms(genSg = "поганки", nomPl = "поганки", genPl = "поганок", accSg = "поганку"),
            "кукушка" to NounForms(genSg = "кукушки", nomPl = "кукушки", genPl = "кукушек", accSg = "кукушку"),
            "синица" to NounForms(genSg = "синицы", nomPl = "синицы", genPl = "синиц", accSg = "синицу"),
            "сорока" to NounForms(genSg = "сороки", nomPl = "сороки", genPl = "сорок", accSg = "сороку"),
            "ворона" to NounForms(genSg = "вороны", nomPl = "вороны", genPl = "ворон", accSg = "ворону"),
            "гаичка" to NounForms(genSg = "гаички", nomPl = "гаички", genPl = "гаичек", accSg = "гаичку"),
            "пухляк" to NounForms(genSg = "пухляка", nomPl = "пухляки", genPl = "пухляков", accSg = "пухляка"),
            "юрок" to NounForms(genSg = "юрка", nomPl = "юрки", genPl = "юрков", accSg = "юрка"),
            "вьюрок" to NounForms(genSg = "вьюрка", nomPl = "вьюрки", genPl = "вьюрков", accSg = "вьюрка"),
            "подорлик" to NounForms(genSg = "подорлика", nomPl = "подорлики", genPl = "подорликов", accSg = "подорлика"),
            "кроншнеп" to NounForms(genSg = "кроншнепа", nomPl = "кроншнепы", genPl = "кроншнепов", accSg = "кроншнепа"),
            "московка" to NounForms(genSg = "московки", nomPl = "московки", genPl = "московок", accSg = "московку"),
            "дрозд" to NounForms(genSg = "дрозда", nomPl = "дрозды", genPl = "дроздов", accSg = "дрозда"),
            "весничка" to NounForms(genSg = "веснички", nomPl = "веснички", genPl = "весничек", accSg = "весничку"),
            "теньковка" to NounForms(genSg = "теньковки", nomPl = "теньковки", genPl = "теньковок", accSg = "теньковку"),
            "трещотка" to NounForms(genSg = "трещотки", nomPl = "трещотки", genPl = "трещоток", accSg = "трещотку"),
            "зарянка" to NounForms(genSg = "зарянки", nomPl = "зарянки", genPl = "зарянок", accSg = "зарянку"),
            "мандаринка" to NounForms(genSg = "мандаринки", nomPl = "мандаринки", genPl = "мандаринок", accSg = "мандаринку"),
            "кулик" to NounForms(genSg = "кулика", nomPl = "кулики", genPl = "куликов", accSg = "кулика"),
            "пеночка" to NounForms(genSg = "пеночки", nomPl = "пеночки", genPl = "пеночек", accSg = "пеночку"),
        )

        private fun isAdjectiveLike(w: String): Boolean {
            if (w.length < 4) return false
            val suf = w.takeLast(2)
            return suf == "ая" || suf == "яя" || suf == "ый" || suf == "ой" || suf == "ий"
        }

        /** Picks the head noun in both "Синица большая" (noun-first, 1C/RU-BIRDS order) and "Большая синица" (adj-first). */
        private fun pickHeadNoun(words: List<String>): String =
            if (words.size >= 2 && !isAdjectiveLike(words.first()) && isAdjectiveLike(words.last())) words.first()
            else words.last()

        fun generateForms(normName: String): Set<String> {
            val words = normName.split(' ').filter { it.isNotEmpty() }
            if (words.isEmpty()) return emptySet()
            val result = linkedSetOf<String>()

            // Compound two-noun names (e.g. "пеночка весничка", "кулик сорока", "утка мандаринка"):
            // inflect BOTH nouns in parallel instead of treating the first word as an adjective!
            if (words.size == 2 && !isAdjectiveLike(words[0]) && !isAdjectiveLike(words[1])) {
                val n1 = words[0]
                val n2 = words[1]
                val (g1, p1, a1) = inflectNoun(n1)
                val (g2, p2, a2) = inflectNoun(n2)
                result += "$n2 $n1"
                g1.zip(g2).forEach { (f1, f2) ->
                    result += "$f1 $f2"
                    result += "$f2 $f1"
                }
                p1.zip(p2).forEach { (f1, f2) ->
                    result += "$f1 $f2"
                    result += "$f2 $f1"
                }
                a1.zip(a2).forEach { (f1, f2) ->
                    result += "$f1 $f2"
                }
                return result
            }

            // Detect noun-first order used in the real RU-BIRDS database ("Синица большая", "Ворона серая", "Дятел большой пестрый").
            val nounFirst = words.size >= 2 && !isAdjectiveLike(words.first()) && isAdjectiveLike(words.last())
            val noun = if (nounFirst) words.first() else words.last()
            val adjs = if (nounFirst) words.drop(1) else words.dropLast(1)

            // Emit canonical natural adjective-first form when catalog is noun-first
            if (nounFirst) {
                result += (adjs + noun).joinToString(" ")
            } else if (adjs.size == 1) {
                result += "$noun ${adjs[0]}"
            } else if (adjs.size == 2) {
                result += "$noun ${adjs[0]} ${adjs[1]}"
            }

            val (gsAndPn, genPl, accSg) = inflectNoun(noun)

            // Genitive singular & nominative plural (both orders)
            for (end in gsAndPn) {
                val adjPn = adjs.map { inflectAdjective(it, "pl_nom") }
                val adjPg = adjs.map { inflectAdjective(it, "pl_gen") }
                val adjGs = adjs.map { inflectAdjective(it, "gen_sg") }
                result += (adjPn + end).joinToString(" ")
                result += (adjPg + end).joinToString(" ")
                result += (adjGs + end).joinToString(" ")
                if (adjs.isNotEmpty()) {
                    result += (listOf(end) + adjPn).joinToString(" ")
                    result += (listOf(end) + adjGs).joinToString(" ")
                }
            }
            // Genitive plural (both orders)
            for (end in genPl) {
                val adjPg = adjs.map { inflectAdjective(it, "pl_gen") }
                result += (adjPg + end).joinToString(" ")
                if (adjs.isNotEmpty()) {
                    result += (listOf(end) + adjPg).joinToString(" ")
                }
            }
            // Accusative singular (both orders)
            for (end in accSg) {
                val adjAs = adjs.map { inflectAdjective(it, "acc_sg") }
                result += (adjAs + end).joinToString(" ")
                if (adjs.isNotEmpty()) {
                    result += (listOf(end) + adjAs).joinToString(" ")
                }
            }
            return result
        }

        private fun inflectNoun(noun: String): Triple<List<String>, List<String>, List<String>> {
            nounOverrides[noun]?.let { nf ->
                return Triple(
                    listOfNotNull(nf.genSg, nf.nomPl).distinct(),
                    listOfNotNull(nf.genPl),
                    listOfNotNull(nf.accSg),
                )
            }
            val stem = noun.dropLast(1)
            val prev = stem.lastOrNull()
            return when {
                noun.endsWith("ока") -> Triple(listOf(stem + "и"), listOf(stem), listOf(stem + "у"))
                noun.endsWith("ка") && stem.length >= 2 -> {
                    val base = stem.dropLast(1)
                    val genPl = when {
                        base.endsWith("й") || base.endsWith("ь") -> base.dropLast(1) + "ек"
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
                    "gen_sg" -> root + "ой"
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

        private fun MutableList<TaxonEntity>.addUnique(sp: TaxonEntity) {
            if (none { it.code == sp.code }) add(sp)
        }
    }
}
