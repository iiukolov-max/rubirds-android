package ru.rubirds.app.voice

/**
 * Pure-Kotlin parser for Hands-Free voice control commands.
 * Kept strictly separate from the ornithological species parser so bird names
 * are never confused with commands and commands work identically across engines.
 */
sealed class VoiceCommand {
    data class AddCount(val delta: Int, val speciesHint: String? = null) : VoiceCommand()
    data class ReplaceCount(val newCount: Int, val speciesHint: String? = null) : VoiceCommand()
    data class ReplaceSpecies(val newHint: String, val previousHint: String? = null) : VoiceCommand()
    object UndoLast : VoiceCommand()
    object RepeatLast : VoiceCommand()
    object QuerySummary : VoiceCommand()
    object QuerySpeciesCount : VoiceCommand()
    data class QuerySpecificSpecies(val speciesHint: String) : VoiceCommand()
    object Pause : VoiceCommand()
    object Resume : VoiceCommand()
    object Stop : VoiceCommand()
    object NewPoint : VoiceCommand()
}

object VoiceCommandParser {

    private val undoPhrases = setOf(
        "отмени", "отменить", "отмена", "отмени последнее",
        "удали последнее", "убери последнее", "убери последнее наблюдение",
        "удали последнее наблюдение",
    )

    private val repeatPhrases = setOf("повтори", "повторить", "что записано")
    private val summaryPhrases = setOf("сколько всего", "сколько видов", "итог", "итого")
    private val pausePhrases = setOf("пауза")
    private val resumePhrases = setOf("продолжить", "продолжи")
    private val stopPhrases = setOf(
        "завершить", "заверши", "закончить", "закончить учет",
        "остановить", "останови", "остановить голосовой ввод", "стоп",
    )
    private val newPointPhrases = setOf("новая точка")

    fun parse(rawText: String): VoiceCommand? {
        val norm = VoiceTextNormalizer.normalize(rawText)
        if (norm.isBlank()) return null

        if (norm in undoPhrases) return VoiceCommand.UndoLast
        if (norm in repeatPhrases) return VoiceCommand.RepeatLast
        if (norm in summaryPhrases) return VoiceCommand.QuerySummary
        if (norm in pausePhrases) return VoiceCommand.Pause
        if (norm in resumePhrases) return VoiceCommand.Resume
        if (norm in stopPhrases) return VoiceCommand.Stop
        if (norm in newPointPhrases) return VoiceCommand.NewPoint

        val tokens = norm.split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null

        if (tokens.first() == "не") {
            val alternative = tokens.indexOf("а")
            if (alternative > 1 && alternative < tokens.lastIndex) {
                return VoiceCommand.ReplaceSpecies(
                    tokens.drop(alternative + 1).joinToString(" "),
                    tokens.subList(1, alternative).joinToString(" "),
                )
            }
        }
        if (tokens.first() in setOf("исправь", "замени", "поменяй")) {
            val on = tokens.indexOf("на")
            if (on > 0 && on < tokens.lastIndex &&
                (tokens.getOrNull(1) == "вид" || (on == 1 && RussianNumberParser.parseAt(tokens, on + 1) == null))
            ) return VoiceCommand.ReplaceSpecies(tokens.drop(on + 1).joinToString(" "))
        }

        // "сколько снегирей"
        if (tokens[0] == "сколько" && tokens.size >= 2) {
            return VoiceCommand.QuerySpecificSpecies(tokens.drop(1).joinToString(" "))
        }

        // Add count: "ещё одна", "ещё две", "ещё пять", "добавь три", "плюс пять"
        if (tokens[0] in setOf("еще", "плюс", "добавь", "добавить") && tokens.size >= 2) {
            val rest = tokens.drop(1)
            val parsed = RussianNumberParser.parseAt(rest, 0)
            if (parsed != null && parsed.second == rest.size && parsed.first.isReadyToSave()) {
                val n = parsed.first.value ?: return null
                return VoiceCommand.AddCount(delta = n)
            }
        }

        // Replace count: "исправь на пять", "замени количество на десять", "всего семь", "должно быть три", "исправь снегирей на пять"
        if (tokens[0] in setOf("исправь", "замени", "поменяй", "исправить", "заменить")) {
            val naIdx = tokens.indexOf("на")
            if (naIdx >= 1 && naIdx + 1 < tokens.size) {
                val numTokens = tokens.subList(naIdx + 1, tokens.size)
                val parsed = RussianNumberParser.parseAt(numTokens, 0)
                if (parsed != null && parsed.second == numTokens.size && parsed.first.isReadyToSave()) {
                    val hintTokens = tokens.subList(1, naIdx).filter { it !in setOf("количество", "число", "на") }
                    val hint = hintTokens.joinToString(" ").takeIf { it.isNotBlank() }
                    return VoiceCommand.ReplaceCount(newCount = parsed.first.value!!, speciesHint = hint)
                }
            }
        }

        if (tokens[0] == "всего" && tokens.size >= 2) {
            val rest = tokens.drop(1)
            val parsed = RussianNumberParser.parseAt(rest, 0)
            if (parsed != null && parsed.second == rest.size && parsed.first.isReadyToSave()) {
                return VoiceCommand.ReplaceCount(newCount = parsed.first.value!!)
            }
        }

        if (tokens.size >= 3 && tokens[0] == "должно" && tokens[1] == "быть") {
            val rest = tokens.drop(2)
            val parsed = RussianNumberParser.parseAt(rest, 0)
            if (parsed != null && parsed.second == rest.size && parsed.first.isReadyToSave()) {
                return VoiceCommand.ReplaceCount(newCount = parsed.first.value!!)
            }
        }

        return null
    }
}
