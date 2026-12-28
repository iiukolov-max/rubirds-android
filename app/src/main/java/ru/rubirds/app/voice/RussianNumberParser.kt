package ru.rubirds.app.voice

/**
 * Pure-Kotlin Russian numeral parser supporting:
 * - digits ("1", "25", "1500")
 * - cardinal & inflected words ("один", "одна", "одну", "двух", "три", "четверо", ...)
 * - compound numerals ("двадцать пять", "сто двадцать три", "две тысячи триста пятьдесят")
 * - colloquial quantities ("пара"=2, "десяток"=10, "дюжина"=12, "полсотни"=50, "сотня"=100, "полторы тысячи"=1500)
 * - unknown counts ("несколько", "много", "стая", "количество неизвестно")
 * - approximate/range counts ("около двадцати", "примерно сто", "не меньше десяти", "больше пятидесяти", "десять-пятнадцать")
 */
object RussianNumberParser {

    val unitsAndTeens: Map<String, Int> = mapOf(
        "один" to 1, "одна" to 1, "одно" to 1, "одну" to 1, "одной" to 1, "одного" to 1, "раз" to 1,
        "два" to 2, "две" to 2, "двух" to 2, "двое" to 2, "двумя" to 2,
        "три" to 3, "трех" to 3, "трое" to 3, "тремя" to 3,
        "четыре" to 4, "четырех" to 4, "четверо" to 4, "четырьмя" to 4,
        "пять" to 5, "пяти" to 5, "пятеро" to 5,
        "шесть" to 6, "шести" to 6, "шестеро" to 6,
        "семь" to 7, "семи" to 7, "семеро" to 7,
        "восемь" to 8, "восьми" to 8, "восьмеро" to 8,
        "девять" to 9, "девяти" to 9, "девятеро" to 9,
        "десять" to 10, "десяти" to 10,
        "одиннадцать" to 11, "одиннадцати" to 11,
        "двенадцать" to 12, "двенадцати" to 12,
        "тринадцать" to 13, "тринадцати" to 13,
        "четырнадцать" to 14, "четырнадцати" to 14,
        "пятнадцать" to 15, "пятнадцати" to 15,
        "шестнадцать" to 16, "шестнадцати" to 16,
        "семнадцать" to 17, "семнадцати" to 17,
        "восемнадцать" to 18, "восемнадцати" to 18,
        "девятнадцать" to 19, "девятнадцати" to 19,
    )

    val tens: Map<String, Int> = mapOf(
        "двадцать" to 20, "двадцати" to 20,
        "тридцать" to 30, "тридцати" to 30,
        "сорок" to 40, "сорока" to 40,
        "пятьдесят" to 50, "пятидесяти" to 50,
        "шестьдесят" to 60, "шестидесяти" to 60,
        "семьдесят" to 70, "семидесяти" to 70,
        "восемьдесят" to 80, "восьмидесяти" to 80,
        "девяносто" to 90, "девяноста" to 90,
    )

    val hundreds: Map<String, Int> = mapOf(
        "сто" to 100, "ста" to 100,
        "двести" to 200, "двухсот" to 200,
        "триста" to 300, "трехсот" to 300,
        "четыреста" to 400, "четырехсот" to 400,
        "пятьсот" to 500, "пятисот" to 500,
        "шестьсот" to 600, "шестисот" to 600,
        "семьсот" to 700, "семисот" to 700,
        "восемьсот" to 800, "восьмисот" to 800,
        "девятьсот" to 900, "девятисот" to 900,
    )

    val thousands: Set<String> = setOf("тысяча", "тысячи", "тысяч", "тысячу", "тыс")

    val colloquial: Map<String, Int> = mapOf(
        "пара" to 2, "пару" to 2, "пары" to 2,
        "десяток" to 10, "десятка" to 10,
        "дюжина" to 12, "дюжину" to 12,
        "полсотни" to 50, "полтораста" to 150,
        "сотня" to 100, "сотню" to 100, "сотни" to 100,
    )

    val unknownWords: Set<String> = setOf(
        "несколько", "много", "немного", "мало", "стая", "стайка", "стайку", "неизвестно", "многовато",
    )

    val approxPrefixes: Set<String> = setOf(
        "около", "примерно", "приблизительно", "порядка", "где то", "под",
    )

    val boundPrefixes: Set<String> = setOf(
        "больше", "более", "меньше", "менее", "не", "минимум", "максимум", "около", "примерно", "приблизительно", "порядка",
    )

    const val MAX_ALLOWED_COUNT = 100_000

    /** Returns true if a single token can start or belong to a Russian numeral. */
    fun isNumberToken(tok: String): Boolean =
        tok in unitsAndTeens ||
            tok in tens ||
            tok in hundreds ||
            tok in thousands ||
            tok in colloquial ||
            tok == "полтора" || tok == "полторы" ||
            tok.toIntOrNull() != null ||
            Regex("^-\\d+$").matches(tok) ||
            Regex("^\\d+[-–—]\\d+$").matches(tok)

    /**
     * Parses a number expression starting at [startIndex] in [tokens].
     * Preserves negative numbers (INVALID), out-of-range numbers (INVALID),
     * inline ranges ("10-15", "от десяти до пятнадцати", "десять-пятнадцать"),
     * approximate/bound modifiers, and unknown quantities.
     */
    fun parseAt(tokens: List<String>, startIndex: Int): Pair<VoiceCount, Int>? {
        if (startIndex >= tokens.size) return null
        val t0 = tokens[startIndex]

        // Negative numbers like "-5" or "минус пять": NEVER turn into positive 5!
        if (Regex("^-\\d+$").matches(t0)) {
            return VoiceCount(
                value = null,
                kind = VoiceCountKind.INVALID,
                raw = t0,
                needsConfirmation = true,
                reason = "Отрицательное количество недопустимо",
            ) to 1
        }
        if (t0 == "минус") {
            val next = parseSimpleNumber(tokens, startIndex + 1)
            val consumed = 1 + (next?.second ?: 0)
            return VoiceCount(
                value = null,
                kind = VoiceCountKind.INVALID,
                raw = tokens.subList(startIndex, (startIndex + consumed).coerceAtMost(tokens.size)).joinToString(" "),
                needsConfirmation = true,
                reason = "Отрицательное количество недопустимо",
            ) to consumed
        }
        if (t0 == "ноль" || t0 == "нуль" || t0 == "0") {
            return VoiceCount(
                value = null,
                kind = VoiceCountKind.INVALID,
                raw = t0,
                needsConfirmation = true,
                reason = "Количество должно быть больше нуля",
            ) to 1
        }

        // Inline hyphenated numeric range like "10-15"
        if (Regex("^\\d+[-–—]\\d+$").matches(t0)) {
            val range = parseRangeExpression(t0)
            if (range != null) return range to 1
        }

        // Unknown phrases: "количество неизвестно"
        if (t0 == "количество" && tokens.getOrNull(startIndex + 1) == "неизвестно") {
            return VoiceCount(
                value = null,
                kind = VoiceCountKind.UNKNOWN,
                raw = "количество неизвестно",
                needsConfirmation = true,
                reason = "Количество неизвестно",
            ) to 2
        }
        if (t0 in unknownWords) {
            return VoiceCount(
                value = null,
                kind = VoiceCountKind.UNKNOWN,
                raw = t0,
                needsConfirmation = true,
                reason = "Количество не указано точно",
            ) to 1
        }

        // "от десяти до пятнадцати"
        if (t0 == "от") {
            val firstOpt = parseSimpleNumber(tokens, startIndex + 1)
            if (firstOpt != null) {
                val afterFirst = startIndex + 1 + firstOpt.second
                if (tokens.getOrNull(afterFirst) == "до") {
                    val secondOpt = parseSimpleNumber(tokens, afterFirst + 1)
                    if (secondOpt != null && secondOpt.first > firstOpt.first) {
                        val end = afterFirst + 1 + secondOpt.second
                        return VoiceCount(
                            value = null,
                            kind = VoiceCountKind.RANGE,
                            min = firstOpt.first,
                            max = secondOpt.first,
                            raw = tokens.subList(startIndex, end).joinToString(" "),
                            needsConfirmation = true,
                            reason = "Укажите точное число из диапазона",
                        ) to (end - startIndex)
                    }
                }
            }
        }

        // Lower bound / Upper bound / Approximate modifiers
        var idx = startIndex
        var modifierKind: VoiceCountKind? = null
        val t1 = tokens.getOrNull(idx + 1)
        when {
            t0 == "не" && t1 in setOf("меньше", "менее") -> {
                modifierKind = VoiceCountKind.LOWER_BOUND
                idx += 2
            }
            t0 == "не" && t1 in setOf("больше", "более") -> {
                modifierKind = VoiceCountKind.UPPER_BOUND
                idx += 2
            }
            t0 in setOf("больше", "более", "минимум") -> {
                modifierKind = VoiceCountKind.LOWER_BOUND
                idx += 1
            }
            t0 in setOf("меньше", "менее", "до", "максимум") -> {
                modifierKind = VoiceCountKind.UPPER_BOUND
                idx += 1
            }
            t0 in approxPrefixes -> {
                modifierKind = VoiceCountKind.APPROXIMATE
                idx += 1
            }
        }
        val isApprox = modifierKind != null

        // "полторы тысячи" -> 1500
        if (tokens.getOrNull(idx) in setOf("полтора", "полторы") && tokens.getOrNull(idx + 1) in thousands) {
            val raw = tokens.subList(startIndex, idx + 2).joinToString(" ")
            val kind = if (isApprox) VoiceCountKind.APPROXIMATE else VoiceCountKind.EXACT
            return VoiceCount(
                value = 1500,
                kind = kind,
                raw = raw,
                needsConfirmation = isApprox,
            ) to (idx + 2 - startIndex)
        }

        // First numeric value (check out-of-range integer explicitly, e.g. 100001)
        val rawInt = tokens.getOrNull(idx)?.toLongOrNull()
        if (rawInt != null && (rawInt <= 0 || rawInt > MAX_ALLOWED_COUNT)) {
            return VoiceCount(
                value = null,
                kind = VoiceCountKind.INVALID,
                raw = tokens[idx],
                needsConfirmation = true,
                reason = if (rawInt <= 0) "Количество должно быть больше нуля" else "Превышен допустимый предел ($MAX_ALLOWED_COUNT)",
            ) to (idx + 1 - startIndex)
        }

        val first = parseSimpleNumber(tokens, idx) ?: return null
        val (firstVal, firstLen) = first
        var end = idx + firstLen

        // Range: "десять до пятнадцати"
        if (tokens.getOrNull(end) == "до") {
            val second = parseSimpleNumber(tokens, end + 1)
            if (second != null && second.first > firstVal) {
                end = end + 1 + second.second
                val raw = tokens.subList(startIndex, end).joinToString(" ")
                return VoiceCount(
                    value = null,
                    kind = VoiceCountKind.RANGE,
                    min = firstVal,
                    max = second.first,
                    raw = raw,
                    needsConfirmation = true,
                    reason = "Укажите точное число из диапазона",
                ) to (end - startIndex)
            }
        }

        // Conflicting consecutive standalone numbers like "два три"
        // Guard: NEVER swallow the bird name "сорока" ("два сорока", "сто сорока голубая") as the number 40!
        val nextTok = tokens.getOrNull(end)
        if (nextTok != null && !isApprox && isNumberToken(nextTok) && nextTok !in thousands && nextTok != "сорока") {
            val second = parseSimpleNumber(tokens, end)
            if (second != null) {
                val combinedEnd = end + second.second
                val raw = tokens.subList(startIndex, combinedEnd).joinToString(" ")
                return VoiceCount(
                    value = null,
                    kind = VoiceCountKind.INVALID,
                    min = minOf(firstVal, second.first),
                    max = maxOf(firstVal, second.first),
                    raw = raw,
                    needsConfirmation = true,
                    reason = "Неоднозначное количество ($firstVal или ${second.first})",
                ) to (combinedEnd - startIndex)
            }
        }

        val raw = tokens.subList(startIndex, end).joinToString(" ")
        return when (modifierKind) {
            VoiceCountKind.LOWER_BOUND -> VoiceCount(
                value = firstVal,
                kind = VoiceCountKind.LOWER_BOUND,
                min = firstVal,
                raw = raw,
                needsConfirmation = true,
                reason = "Нижняя граница — уточните точное число",
            ) to (end - startIndex)
            VoiceCountKind.UPPER_BOUND -> VoiceCount(
                value = firstVal,
                kind = VoiceCountKind.UPPER_BOUND,
                max = firstVal,
                raw = raw,
                needsConfirmation = true,
                reason = "Верхняя граница — уточните точное число",
            ) to (end - startIndex)
            VoiceCountKind.APPROXIMATE -> VoiceCount(
                value = firstVal,
                kind = VoiceCountKind.APPROXIMATE,
                raw = raw,
                needsConfirmation = true,
                reason = "Приблизительное количество",
            ) to (end - startIndex)
            else -> VoiceCount(
                value = firstVal,
                kind = VoiceCountKind.EXACT,
                raw = raw,
                needsConfirmation = false,
            ) to (end - startIndex)
        }
    }

    /**
     * Parses a single exact integer (digits or compound Russian words, e.g. "две тысячи триста пятьдесят")
     * starting at [startIndex]. Returns (value, tokensConsumed) or null.
     */
    fun parseSimpleNumber(tokens: List<String>, startIndex: Int): Pair<Int, Int>? {
        if (startIndex >= tokens.size) return null
        val t0 = tokens[startIndex]

        // Plain integer digits
        t0.toIntOrNull()?.let { n ->
            if (n in 1..1_000_000) return n to 1
            return null
        }

        // Colloquial single words ("пара", "дюжина", "полсотни", "сотня", "десяток")
        colloquial[t0]?.let { n -> return n to 1 }

        // "тысяча двести" / "две тысячи триста пятьдесят" / "сто двадцать три"
        var idx = startIndex
        var total = 0
        var group = 0
        var consumed = 0
        var lastRank = Int.MAX_VALUE

        while (idx < tokens.size) {
            val tok = tokens[idx]
            val h = hundreds[tok]
            val tn = tens[tok]
            val u = unitsAndTeens[tok]
            val isTh = tok in thousands

            when {
                isTh && total == 0 && group in 0..999 -> {
                    val mult = if (group == 0) 1 else group
                    total += mult * 1000
                    group = 0
                    lastRank = 1000
                    consumed++
                    idx++
                }
                h != null && (lastRank == Int.MAX_VALUE || lastRank == 1000) -> {
                    group += h
                    lastRank = 100
                    consumed++
                    idx++
                }
                tn != null && (lastRank == Int.MAX_VALUE || lastRank == 1000 || lastRank == 100) -> {
                    // In Russian, "сорока" is genitive (e.g. "около сорока"), NOT used after hundreds/thousands ("сто сорок").
                    if (tok == "сорока" && consumed > 0) break
                    group += tn
                    lastRank = 10
                    consumed++
                    idx++
                }
                u != null && (lastRank == Int.MAX_VALUE || lastRank == 1000 || lastRank == 100 || (lastRank == 10 && u < 10)) -> {
                    group += u
                    lastRank = 1
                    consumed++
                    idx++
                }
                else -> break
            }
        }

        val finalVal = total + group
        return if (consumed > 0 && finalVal in 1..1_000_000) finalVal to consumed else null
    }

    /** Convenience helper: parse a standalone numeric string ("сто двадцать три" -> 123). */
    fun parseExactValue(raw: String): Int? {
        val toks = VoiceTextNormalizer.tokens(raw)
        if (toks.isEmpty()) return null
        val (valPair, consumed) = parseSimpleNumber(toks, 0) ?: return null
        return if (consumed == toks.size) valPair else null
    }

    /** Parse a range written with hyphen like "10-15" or "десять-пятнадцать". */
    fun parseRangeExpression(raw: String): VoiceCount? {
        val m = Regex("^\\s*([а-яёa-z0-9]+)\\s*[-–—]\\s*([а-яёa-z0-9]+)\\s*$", RegexOption.IGNORE_CASE).find(raw)
            ?: return null
        val left = parseExactValue(m.groupValues[1]) ?: return null
        val right = parseExactValue(m.groupValues[2]) ?: return null
        if (left >= right) return null
        return VoiceCount(
            value = null,
            kind = VoiceCountKind.RANGE,
            min = left,
            max = right,
            raw = raw.trim(),
            needsConfirmation = true,
        )
    }
}
