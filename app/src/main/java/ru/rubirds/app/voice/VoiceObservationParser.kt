package ru.rubirds.app.voice

import ru.rubirds.app.data.local.TaxonEntity

/**
 * Pure-Kotlin multi-stage ornithological voice observation parser.
 *
 * Independent of Android UI and any specific speech recognition engine.
 * Handles:
 * - Multiple alternative hypotheses from SpeechRecognizer (up to 10) + optional confidence scores
 * - Single & multi-species utterances with or without commas
 * - Numbers before or after species, compound numerals, colloquial/unknown/approximate/range counts
 * - 7-level matching: exact > learned > alias > morph > word-order > mishearing > fuzzy > phonetic
 * - Ambiguity protection for genus-level names (preserves parsed count & offers candidates)
 * - Strict protection so exact rare species ALWAYS outrank approximate common species
 * - Partial success preservation when part of a phrase is unrecognized
 */
class VoiceObservationParser(
    private val index: VoiceDictionaryIndex,
    private val automatic: Boolean = false,
    private val regionalFrequency: Map<String, Double> = emptyMap(),
) {
    /** Parse a single transcript string. */
    fun parse(
        rawTranscript: String,
        regionalCodes: Set<String> = emptySet(),
        seasonalPriorityCodes: Set<String> = emptySet(),
        recentCodes: Set<String> = emptySet(),
        learned: Map<String, String> = emptyMap(),
        existingCountsByTaxon: Map<String, Int> = emptyMap(),
    ): VoiceParseReport = parseHypotheses(
        hypotheses = listOf(SpeechHypothesis(text = rawTranscript, confidence = null, rank = 0)),
        regionalCodes = regionalCodes,
        seasonalPriorityCodes = seasonalPriorityCodes,
        recentCodes = recentCodes,
        learned = learned,
        existingCountsByTaxon = existingCountsByTaxon,
    )

    /** Parse up to 10 alternative hypotheses returned by SpeechRecognizer and pick the best interpretation. */
    fun parseHypotheses(
        hypotheses: List<SpeechHypothesis>,
        regionalCodes: Set<String> = emptySet(),
        seasonalPriorityCodes: Set<String> = emptySet(),
        recentCodes: Set<String> = emptySet(),
        learned: Map<String, String> = emptyMap(),
        existingCountsByTaxon: Map<String, Int> = emptyMap(),
    ): VoiceParseReport {
        val startedNs = System.nanoTime()
        val nonEmpty = hypotheses.filter { it.text.replace("[unk]", "").trim().isNotEmpty() }
        if (nonEmpty.isEmpty()) {
            return VoiceParseReport(
                rawTranscript = hypotheses.firstOrNull()?.text.orEmpty(),
                chosenHypothesis = "",
                items = emptyList(),
                unrecognizedFragments = emptyList(),
                elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L,
            )
        }

        var bestReport: VoiceParseReport? = null
        var bestTotalScore = Double.NEGATIVE_INFINITY

        for ((idx, hyp) in nonEmpty.take(10).withIndex()) {
            val rank = if (hyp.rank >= 0) hyp.rank else idx
            val report = parseSingle(
                rawText = hyp.text,
                regionalCodes = regionalCodes,
                seasonalPriorityCodes = seasonalPriorityCodes,
                recentCodes = recentCodes,
                learned = learned,
                existingCountsByTaxon = existingCountsByTaxon,
                hypothesisRank = rank,
                hypothesisConfidence = hyp.confidence,
            )
            // Aggregate score: do NOT blindly reward extracting more species.
            // Balance engine confidence, rank, actual token coverage, match quality, count validity, and ambiguity.
            val coverageRatio = report.coverageRatio
            val avgMatchScore = if (report.items.isNotEmpty()) report.items.map { it.score }.average() else 0.0
            val invalidCountPenalty = report.items.count { it.count.kind == VoiceCountKind.INVALID } * 30.0
            val ambigPenalty = report.items.count { it.isAmbiguous } * 18.0
            val unrecPenalty = report.unrecognizedFragments.size * 28.0
            val rankBonus = (10 - rank.coerceAtMost(10)) * 1.2
            val confBonus = (hyp.confidence?.coerceIn(0f, 1f) ?: 0f) * 14.0
            val total = avgMatchScore + coverageRatio * 30.0 + rankBonus + confBonus - unrecPenalty - ambigPenalty - invalidCountPenalty

            if (total > bestTotalScore) {
                bestTotalScore = total
                bestReport = report
            }
        }

        val finalReport = bestReport!!
        return finalReport.copy(
            rawTranscript = nonEmpty.first().text,
            elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L,
        )
    }

    private fun parseSingle(
        rawText: String,
        regionalCodes: Set<String>,
        seasonalPriorityCodes: Set<String>,
        recentCodes: Set<String>,
        learned: Map<String, String>,
        existingCountsByTaxon: Map<String, Int>,
        hypothesisRank: Int,
        hypothesisConfidence: Float?,
    ): VoiceParseReport {
        val cleaned = rawText.replace("[unk]", " ").trim()
        val clauses = buildList<String> {
            for (clause in VoiceTextNormalizer.splitByPunctuation(cleaned)) {
                val previous = lastOrNull()
                if (previous != null && index.hasDirectPhrase(VoiceTextNormalizer.normalize(previous)) &&
                    RussianNumberParser.parseExactValue(clause) != null
                ) {
                    // ASR can insert a comma between a species and its trailing count.
                    set(lastIndex, "$previous $clause")
                } else {
                    add(clause)
                }
            }
        }
        val items = mutableListOf<VoiceParsedItem>()
        val unrecognized = mutableListOf<String>()
        var seq = 0

        var totalTokens = 0
        var consumedTokens = 0
        for (clause in clauses) {
            // Preserve inline negative numbers ("-5") and numeric ranges ("10-15") BEFORE hyphen normalization!
            val preservedClause = clause
                .replace(Regex("(?<!\\S)-(\\d+)(?!\\S)"), "NEGNUM$1")
                .replace(Regex("(?<!\\S)(\\d+)\\s*[-–—]\\s*(\\d+)(?!\\S)"), "RNGNUM$1TO$2")
            val tokens = VoiceTextNormalizer.tokens(preservedClause).map { tok ->
                when {
                    tok.startsWith("negnum") -> "-" + tok.removePrefix("negnum")
                    tok.startsWith("rngnum") && tok.contains("to") -> {
                        val parts = tok.removePrefix("rngnum").split("to", limit = 2)
                        "${parts[0]}-${parts[1]}"
                    }
                    else -> tok
                }
            }
            if (tokens.isEmpty()) continue
            totalTokens += tokens.size

            // Split by conjunction separators ("и", "затем", "потом", "далее", "плюс", "также")
            val subClauses = splitByConjunctions(tokens)
            for (sub in subClauses) {
                val parsed = segmentAndParseTokens(
                    tokens = sub,
                    preDetectedRange = null,
                    regionalCodes = regionalCodes,
                    seasonalPriorityCodes = seasonalPriorityCodes,
                    recentCodes = recentCodes,
                    learned = learned,
                    existingCountsByTaxon = existingCountsByTaxon,
                    seqProvider = { seq++ },
                    rawClause = clause,
                )
                items.addAll(parsed.first)
                unrecognized.addAll(parsed.second)
                consumedTokens += parsed.first.sumOf { VoiceTextNormalizer.tokens(it.rawFragment).size }
            }
        }

        val coverage = if (totalTokens == 0) 0.0 else (consumedTokens.toDouble() / totalTokens).coerceIn(0.0, 1.0)
        return VoiceParseReport(
            rawTranscript = rawText,
            chosenHypothesis = cleaned,
            items = items,
            unrecognizedFragments = unrecognized,
            elapsedMs = 0L,
            coverageRatio = coverage,
        )
    }

    private fun splitByConjunctions(tokens: List<String>): List<List<String>> {
        val result = mutableListOf<List<String>>()
        val current = mutableListOf<String>()
        for (tok in tokens) {
            if (tok in VoiceTextNormalizer.conjunctionSeparators) {
                if (current.isNotEmpty()) {
                    result += current.toList()
                    current.clear()
                }
            } else {
                current += tok
            }
        }
        if (current.isNotEmpty()) result += current.toList()
        return result
    }

    private data class SegOp(
        val nextIdx: Int,
        val scoreDelta: Double,
        val item: VoiceParsedItem? = null,
        val unrecognized: String? = null,
    )

    private data class DpCell(
        val score: Double,
        val prevIdx: Int,
        val op: SegOp?,
    )

    /**
     * Global dynamic-programming segmentation comparing competing allocations of counts
     * (leading vs trailing) and multi-word species phrases across the sub-clause.
     */
    private fun segmentAndParseTokens(
        tokens: List<String>,
        preDetectedRange: VoiceCount?,
        regionalCodes: Set<String>,
        seasonalPriorityCodes: Set<String>,
        recentCodes: Set<String>,
        learned: Map<String, String>,
        existingCountsByTaxon: Map<String, Int>,
        seqProvider: () -> Int,
        rawClause: String,
    ): Pair<List<VoiceParsedItem>, List<String>> {
        val n = tokens.size
        if (n == 0) return emptyList<VoiceParsedItem>() to emptyList()

        fun isFiller(tok: String): Boolean = tok in VoiceTextNormalizer.fillerWords && tok !in index.taxonWords

        fun skipFillers(start: Int): Int {
            var p = start
            while (p < n && isFiller(tokens[p])) p++
            return p
        }

        fun descriptiveWord(phrase: String): Boolean =
            ' ' !in phrase && (index.isAdjectiveToken(phrase) || phrase in setOf(
                "большая", "малая", "серая", "белая", "черная", "обыкновенная", "лесная", "полевая",
            )) && phrase !in index.exactCanonical && phrase !in index.exactAlias

        fun item(start: Int, end: Int, phrase: String, count: VoiceCount): VoiceParsedItem =
            buildParsedItem(
                "v_" + seqProvider(), tokens.subList(start, end).joinToString(" "), phrase, count,
                regionalCodes, seasonalPriorityCodes, recentCodes, learned, existingCountsByTaxon,
            )

        if (automatic) {
            val compact = tokens.filterNot(::isFiller)
            val possibilities = mutableListOf<Pair<String, VoiceCount>>()
            val leadingCount = RussianNumberParser.parseAt(compact, 0)
            if (leadingCount != null && leadingCount.second < compact.size) {
                possibilities += compact.drop(leadingCount.second).joinToString(" ") to leadingCount.first
            }
            for (p in 1 until compact.size) {
                val trailingCount = RussianNumberParser.parseAt(compact, p)
                if (trailingCount != null && p + trailingCount.second == compact.size) {
                    possibilities += compact.take(p).joinToString(" ") to trailingCount.first
                }
            }
            possibilities += compact.joinToString(" ") to
                VoiceCount(value = 1, kind = VoiceCountKind.DEFAULT_ONE, raw = "", needsConfirmation = false)
            val whole = possibilities.mapNotNull { (phrase, count) ->
                if (phrase.isBlank() || descriptiveWord(phrase) ||
                    (!index.hasDirectPhrase(phrase) && phrase !in learned && phrase !in index.genusIndex)
                ) null else item(0, n, phrase, count)
            }.maxByOrNull { it.score + if (it.count.kind == VoiceCountKind.DEFAULT_ONE) 0.0 else 2.0 }
            if (whole != null && whole.matchedTaxon != null) return listOf(whole) to emptyList()
        }

        fun directMatchLengths(start: Int): List<Pair<String, Int>> {
            val out = mutableListOf<Pair<String, Int>>()
            val maxLen = minOf(index.maxPhraseTokens, n - start)
            for (len in maxLen downTo 1) {
                val phrase = tokens.subList(start, start + len).joinToString(" ")
                val isKnownSpecies = phrase in learned || phrase in index.exactCanonical || phrase in index.exactAlias
                if (len == 1 && !isKnownSpecies && RussianNumberParser.isNumberToken(phrase)) continue
                if (len == 1 && descriptiveWord(phrase)) continue
                if (isKnownSpecies || index.hasDirectPhrase(phrase) || phrase in index.genusIndex) {
                    out += phrase to len
                }
            }
            return out
        }

        fun matchScoreBonus(phrase: String, len: Int): Double {
            val exactBonus = when {
                phrase in index.exactCanonical -> 120.0
                phrase in learned -> 116.0
                phrase in index.exactAlias -> 112.0
                phrase in index.morphForms -> 108.0
                phrase in index.errorForms -> 102.0
                else -> 98.0
            }
            return len * 120.0 + (exactBonus - 120.0) * 0.3 - 25.0
        }

        val dp = Array<DpCell?>(n + 1) { null }
        dp[0] = DpCell(0.0, -1, null)

        fun relax(fromIdx: Int, op: SegOp) {
            val base = dp[fromIdx] ?: return
            val nextScore = base.score + op.scoreDelta
            val cur = dp[op.nextIdx]
            if (cur == null || nextScore > cur.score) {
                dp[op.nextIdx] = DpCell(nextScore, fromIdx, op)
            }
        }

        for (i in 0 until n) {
            if (dp[i] == null) continue

            // 1. Skip filler word
            if (isFiller(tokens[i])) {
                relax(i, SegOp(nextIdx = i + 1, scoreDelta = -0.5))
                continue
            }

            // 2. Direct species phrase [i, sEnd) with optional trailing count
            val speciesHere = directMatchLengths(i)
            for ((phrase, len) in speciesHere) {
                val sEnd = i + len
                val spBonus = matchScoreBonus(phrase, len)

                // Option 2a: species with default count (leaves trailing numbers for the next species!)
                val defaultCount = preDetectedRange
                    ?: VoiceCount(value = 1, kind = VoiceCountKind.DEFAULT_ONE, raw = "", needsConfirmation = false)
                relax(
                    i,
                    SegOp(
                        nextIdx = sEnd,
                        scoreDelta = spBonus,
                        item = buildParsedItem(
                            id = "v_${seqProvider()}",
                            rawFragment = tokens.subList(i, sEnd).joinToString(" "),
                            speciesPhrase = phrase,
                            count = defaultCount,
                            regionalCodes = regionalCodes,
                            seasonalPriorityCodes = seasonalPriorityCodes,
                            recentCodes = recentCodes,
                            learned = learned,
                            existingCountsByTaxon = existingCountsByTaxon,
                        ),
                    ),
                )

                // Option 2b: species + trailing count
                val probe = skipFillers(sEnd)
                if (probe < n) {
                    val trailing = RussianNumberParser.parseAt(tokens, probe)
                    if (trailing != null) {
                        val probeTok = tokens[probe]
                        val isSecondMagpie = probeTok == "сорока" &&
                            (probeTok in index.exactCanonical || probeTok in index.exactAlias || probeTok in index.genusIndex) &&
                            probe + 1 < n &&
                            RussianNumberParser.isNumberToken(tokens[probe + 1])
                        if (!isSecondMagpie) {
                            val endIdx = probe + trailing.second
                            val cntBonus = trailing.second * 120.0 + 8.0
                            relax(
                                i,
                                SegOp(
                                    nextIdx = endIdx,
                                    scoreDelta = spBonus + cntBonus,
                                    item = buildParsedItem(
                                        id = "v_${seqProvider()}",
                                        rawFragment = tokens.subList(i, endIdx).joinToString(" "),
                                        speciesPhrase = phrase,
                                        count = trailing.first,
                                        regionalCodes = regionalCodes,
                                        seasonalPriorityCodes = seasonalPriorityCodes,
                                        recentCodes = recentCodes,
                                        learned = learned,
                                        existingCountsByTaxon = existingCountsByTaxon,
                                    ),
                                ),
                            )
                        }
                    }
                }
            }

            // 3. Leading count [i, cEnd) + species phrase [sStart, sEnd)
            val leading = RussianNumberParser.parseAt(tokens, i)
            if (leading != null) {
                val cEnd = i + leading.second
                val sStart = skipFillers(cEnd)
                if (sStart < n) {
                    val spAfter = directMatchLengths(sStart)
                    for ((phrase, len) in spAfter) {
                        val sEnd = sStart + len
                        val cntBonus = leading.second * 120.0 + 6.0
                        relax(
                            i,
                            SegOp(
                                nextIdx = sEnd,
                                scoreDelta = matchScoreBonus(phrase, len) + cntBonus,
                                item = buildParsedItem(
                                    id = "v_${seqProvider()}",
                                    rawFragment = tokens.subList(i, sEnd).joinToString(" "),
                                    speciesPhrase = phrase,
                                    count = leading.first,
                                    regionalCodes = regionalCodes,
                                    seasonalPriorityCodes = seasonalPriorityCodes,
                                    recentCodes = recentCodes,
                                    learned = learned,
                                    existingCountsByTaxon = existingCountsByTaxon,
                                ),
                            ),
                        )
                    }
                }
            }

            // 4. Fallback span for fuzzy/phonetic/unrecognized words (up to 3 tokens)
            if (automatic && leading != null) {
                val start = skipFillers(i + leading.second)
                for (end in start + 1..minOf(n, start + 3)) {
                    val phrase = tokens.subList(start, end).joinToString(" ")
                    if (descriptiveWord(phrase) || tokens.subList(start, end).any(RussianNumberParser::isNumberToken)) continue
                    val candidate = item(i, end, phrase, leading.first)
                    if (candidate.matchedTaxon != null) {
                        relax(i, SegOp(end, (end - start) * 70.0 + leading.second * 120.0, item = candidate))
                    }
                }
            }
            if (speciesHere.isEmpty()) {
                val maxFallback = minOf(3, n - i)
                for (len in 1..maxFallback) {
                    val endIdx = i + len
                    val span = tokens.subList(i, endIdx).filterNot { isFiller(it) }
                    val phrase = span.joinToString(" ").trim()
                    if (automatic && descriptiveWord(phrase)) {
                        relax(i, SegOp(endIdx, -30.0, unrecognized = phrase))
                        continue
                    }
                    if (span.any(RussianNumberParser::isNumberToken)) {
                        relax(i, SegOp(nextIdx = endIdx, scoreDelta = -35.0 * len, unrecognized = phrase))
                        continue
                    }
                    if (phrase.length < 3) {
                        relax(i, SegOp(nextIdx = endIdx, scoreDelta = -35.0 * len))
                        continue
                    }
                    // Also allow trailing count attached to fuzzy span
                    val defaultCount = preDetectedRange
                        ?: VoiceCount(value = 1, kind = VoiceCountKind.DEFAULT_ONE, raw = "", needsConfirmation = false)
                    val fuzzyItem = buildParsedItem(
                        id = "v_${seqProvider()}",
                        rawFragment = tokens.subList(i, endIdx).joinToString(" "),
                        speciesPhrase = phrase,
                        count = defaultCount,
                        regionalCodes = regionalCodes,
                        seasonalPriorityCodes = seasonalPriorityCodes,
                        recentCodes = recentCodes,
                        learned = learned,
                        existingCountsByTaxon = existingCountsByTaxon,
                    )
                    if (fuzzyItem.tier == VoiceConfidenceTier.LOW && fuzzyItem.candidates.isEmpty()) {
                        relax(i, SegOp(nextIdx = endIdx, scoreDelta = -30.0 * len, unrecognized = phrase))
                    } else {
                        val fScore = if (automatic && fuzzyItem.matchedTaxon != null) len * 70.0
                            else len * 30.0 + (fuzzyItem.score * 0.2) - 25.0
                        if (automatic && fuzzyItem.matchedTaxon != null) {
                            val countStart = skipFillers(endIdx)
                            val trailing = RussianNumberParser.parseAt(tokens, countStart)
                            if (trailing != null) {
                                val end = countStart + trailing.second
                                relax(i, SegOp(end, fScore + trailing.second * 120.0 + 8.0,
                                    item = item(i, end, phrase, trailing.first)))
                            }
                        }
                        relax(i, SegOp(nextIdx = endIdx, scoreDelta = fScore, item = fuzzyItem))
                    }
                }
            }
        }

        // Backtrack optimal global segmentation
        val items = mutableListOf<VoiceParsedItem>()
        val unrecognized = mutableListOf<String>()
        var cur = n
        while (cur > 0) {
            val cell = dp[cur] ?: break
            val op = cell.op
            if (op != null) {
                op.item?.let { items += it }
                op.unrecognized?.let { unrecognized += it }
            }
            cur = cell.prevIdx
        }
        items.reverse()
        unrecognized.reverse()
        if (automatic && (unrecognized.isNotEmpty() || items.any { it.matchedTaxon == null })) {
            val unsupported = items.filter {
                it.matchLevel in setOf(VoiceMatchLevel.FUZZY, VoiceMatchLevel.PHONETIC, VoiceMatchLevel.PARTIAL_GENUS)
            }
            if (unsupported.isNotEmpty()) {
                return (items - unsupported.toSet()) to (unrecognized + unsupported.map { it.rawFragment })
            }
        }
        return items to unrecognized
    }

    private fun findLongestDirectMatch(
        tokens: List<String>,
        start: Int,
        learned: Map<String, String>,
    ): Pair<String, Int>? {
        val maxLen = minOf(index.maxPhraseTokens, tokens.size - start)
        for (len in maxLen downTo 1) {
            val phrase = tokens.subList(start, start + len).joinToString(" ")
            val isKnownSpecies = phrase in learned || phrase in index.exactCanonical || phrase in index.exactAlias
            // Never greedily eat a bare number as a species phrase unless it is a known bird name like "сорока".
            if (len == 1 && !isKnownSpecies && RussianNumberParser.isNumberToken(phrase)) continue
            // Never greedily eat a lone adjective (e.g. "большая") as a separate species inside a multi-word phrase.
            if (len == 1 && !isKnownSpecies && index.isAdjectiveToken(phrase)) continue
            if (isKnownSpecies || index.hasDirectPhrase(phrase)) {
                return phrase to len
            }
        }
        return null
    }

    private fun buildParsedItem(
        id: String,
        rawFragment: String,
        speciesPhrase: String,
        count: VoiceCount,
        regionalCodes: Set<String>,
        seasonalPriorityCodes: Set<String>,
        recentCodes: Set<String>,
        learned: Map<String, String>,
        existingCountsByTaxon: Map<String, Int>,
    ): VoiceParsedItem {
        val candidates = matchSpecies(
            phrase = speciesPhrase,
            regionalCodes = regionalCodes,
            seasonalPriorityCodes = seasonalPriorityCodes,
            recentCodes = recentCodes,
            learned = learned,
            limit = 5,
        )
        val top = candidates.firstOrNull()
        val second = candidates.getOrNull(1)
        val exactConflict = (index.exactCanonical[speciesPhrase].orEmpty().distinctBy { it.code }.size > 1) ||
            (index.exactAlias[speciesPhrase].orEmpty().distinctBy { it.code }.size > 1)
        val isSingleAmbiguous = !speciesPhrase.contains(' ') && index.isAmbiguousSingleWord(speciesPhrase)
        val isWeakLevel = top != null && top.level in setOf(VoiceMatchLevel.PARTIAL_GENUS, VoiceMatchLevel.PHONETIC)
        val isCloseTie = top != null && second != null && (top.score - second.score) < 5.0 &&
            (top.level != VoiceMatchLevel.EXACT || exactConflict)
        val isAmbiguous = exactConflict || isSingleAmbiguous || isWeakLevel || isCloseTie

        // Separate taxon confidence from count readiness!
        val taxonTier = when {
            top == null || top.score < 52.0 -> VoiceConfidenceTier.LOW
            isAmbiguous -> VoiceConfidenceTier.MEDIUM
            top.score >= 98.0 -> VoiceConfidenceTier.HIGH
            top.score >= 70.0 -> VoiceConfidenceTier.MEDIUM
            else -> VoiceConfidenceTier.LOW
        }
        val auto = if (automatic) chooseAutomatic(candidates) else null
        val matched = if (automatic) auto?.taxon else if (taxonTier == VoiceConfidenceTier.HIGH && !isAmbiguous) top?.taxon else null

        val overallTier = when {
            taxonTier == VoiceConfidenceTier.LOW -> VoiceConfidenceTier.LOW
            taxonTier == VoiceConfidenceTier.MEDIUM || !count.isReadyToSave() -> VoiceConfidenceTier.MEDIUM
            else -> VoiceConfidenceTier.HIGH
        }
        val notReadyReason = when {
            exactConflict -> "Несколько видов с одинаковым названием"
            isSingleAmbiguous -> "Название группы — уточните вид"
            isAmbiguous -> "Неоднозначное совпадение — уточните вид"
            taxonTier != VoiceConfidenceTier.HIGH -> "Низкая уверенность определения вида"
            !count.isReadyToSave() -> count.reason.ifBlank { "Уточните количество" }
            else -> ""
        }

        val existing = matched?.let { existingCountsByTaxon[it.code] }

        return VoiceParsedItem(
            id = id,
            rawFragment = rawFragment,
            speciesFragment = speciesPhrase,
            count = count,
            matchedTaxon = matched,
            candidates = candidates,
            tier = overallTier,
            taxonTier = taxonTier,
            matchLevel = top?.level ?: VoiceMatchLevel.NONE,
            isAmbiguous = isAmbiguous,
            score = top?.score ?: 0.0,
            autoSelected = auto != null,
            existingCount = existing,
            notReadyReason = notReadyReason,
        )
    }

    /** 7-level species matching with strict priority: exact rare species ALWAYS beats approximate common species. */
    fun chooseAutomatic(candidates: List<VoiceCandidate>): VoiceCandidate? {
        val top = candidates.firstOrNull() ?: return null
        if (!top.taxon.isSpecies || top.taxon.isFolder) return null
        val lead = candidates.getOrNull(1)?.let { top.score - it.score } ?: Double.POSITIVE_INFINITY
        return when (top.level) {
            VoiceMatchLevel.PARTIAL_GENUS -> top.takeIf { lead >= 0.7 }
            VoiceMatchLevel.FUZZY -> top.takeIf { it.score >= 72.0 && lead >= 1.5 }
            VoiceMatchLevel.PHONETIC -> top.takeIf { lead >= 0.7 }
            VoiceMatchLevel.NONE -> null
            else -> top.takeIf { lead > 0.001 }
        }
    }

    fun matchSpecies(
        phrase: String,
        regionalCodes: Set<String> = emptySet(),
        seasonalPriorityCodes: Set<String> = emptySet(),
        recentCodes: Set<String> = emptySet(),
        learned: Map<String, String> = emptyMap(),
        limit: Int = 5,
    ): List<VoiceCandidate> {
        val norm = VoiceTextNormalizer.normalize(phrase)
        if (norm.length < 3) return emptyList()

        if (automatic && ' ' !in norm && index.isAdjectiveToken(norm) &&
            norm !in index.exactCanonical && norm !in index.exactAlias
        ) return emptyList()
        val scored = HashMap<String, VoiceCandidate>()

        fun putBest(sp: TaxonEntity, score: Double, level: VoiceMatchLevel, matchedForm: String) {
            val prev = scored[sp.code]
            if (prev == null || score > prev.score) {
                scored[sp.code] = VoiceCandidate(sp, score, level, matchedForm)
            }
        }

        fun contextBonus(sp: TaxonEntity): Double =
            (if (sp.code in recentCodes) 2.5 else 0.0) +
                (if (sp.code in regionalCodes) 2.0 else 0.0) +
                (if (sp.code in seasonalPriorityCodes) 1.5 else 0.0) +
                (if (automatic) (regionalFrequency[sp.code] ?: 0.0).coerceIn(0.0, 100.0)
                    .let { kotlin.math.ln(1.0 + it) } else 0.0)

        // Level 1: Exact canonical match (ALWAYS highest, never beaten by fuzzy common species)
        index.exactCanonical[norm]?.forEach { sp ->
            putBest(sp, 110.0 + contextBonus(sp) * 0.1, VoiceMatchLevel.EXACT, norm)
        }

        // Learned personal mapping
        learned[norm]?.let { code ->
            index.entriesByTaxon[code]?.taxon?.let { sp ->
                putBest(sp, 106.0, VoiceMatchLevel.LEARNED, norm)
            }
        }

        // Level 2: Verified unambiguous alias / synonym
        index.exactAlias[norm]?.forEach { sp ->
            putBest(sp, 102.0 + contextBonus(sp) * 0.1, VoiceMatchLevel.ALIAS, norm)
        }

        // Level 3: Morphological match (case, number, fleeted vowels)
        index.morphForms[norm]?.forEach { sp ->
            putBest(sp, 100.0 + contextBonus(sp) * 0.1, VoiceMatchLevel.MORPHOLOGICAL, norm)
        }

        // Level 4: Word-order permutation
        val toks = norm.split(' ').filter { it.isNotEmpty() }
        if (toks.size > 1) {
            val sortedKey = toks.sorted().joinToString(" ")
            index.wordOrderKeys[sortedKey]?.forEach { sp ->
                putBest(sp, 98.0 + contextBonus(sp) * 0.1, VoiceMatchLevel.WORD_ORDER, sortedKey)
            }
        }

        // Known speech-to-text recognition errors
        index.errorForms[norm]?.forEach { sp ->
            putBest(sp, 95.0 + contextBonus(sp) * 0.1, VoiceMatchLevel.MISHEARING, norm)
        }

        // Level 6 (exact phonetic key match — fast!)
        val pk = VoiceTextNormalizer.phoneticKey(norm)
        if (pk.length >= 3 && scored.isEmpty()) {
            index.phoneticIndex[pk]?.forEach { sp ->
                putBest(sp, 86.0 + contextBonus(sp), VoiceMatchLevel.PHONETIC, norm)
            }
        }

        // Single genus/noun word (ambiguous if shared by 2+ species, or MEDIUM candidate if unique)
        if (toks.size == 1) {
            index.genusIndex[toks[0]]?.forEach { sp ->
                putBest(sp, 72.0 + contextBonus(sp), VoiceMatchLevel.PARTIAL_GENUS, toks[0])
            }
        }

        // Level 5 & 6: Fuzzy Damerau-Levenshtein + bigram + phonetic similarity on narrowed candidates
        if (scored.values.none { it.score >= 98.0 }) {
            val candidates = index.fuzzyCandidates(norm, maxCandidates = 100)
            for (sp in candidates) {
                val entry = index.entriesByTaxon[sp.code] ?: continue
                var bestSim = 0.0
                var bestForm = entry.normName
                // Stricter threshold for short names
                val minSim = if (norm.length <= 5) 0.72 else 0.62

                for (form in entry.forms) {
                    val textSim = VoiceTextNormalizer.similarity(norm, form)
                    val bgSim = VoiceTextNormalizer.bigramSimilarity(norm, form)
                    val phSim = if (pk.length >= 3) {
                        val fpk = VoiceTextNormalizer.phoneticKey(form)
                        VoiceTextNormalizer.similarity(pk, fpk)
                    } else 0.0
                    val combined = textSim * 0.48 + phSim * 0.34 + bgSim * 0.18
                    if (combined > bestSim) {
                        bestSim = combined
                        bestForm = form
                    }
                }
                if (bestSim >= minSim) {
                    // Capped below 92 so an exact rare species (110) ALWAYS wins over fuzzy common species.
                    val score = ((bestSim * 85.0) + contextBonus(sp)).coerceAtMost(94.0)
                    putBest(sp, score, VoiceMatchLevel.FUZZY, bestForm)
                }
            }
        }

        return scored.values
            .sortedByDescending { it.score }
            .take(limit)
    }
}
