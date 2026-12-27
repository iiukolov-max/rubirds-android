package ru.rubirds.app.util

fun speciesLabel(count: Int): String = when {
    count % 100 in 11..14 -> "видов"
    count % 10 == 1 -> "вид"
    count % 10 in 2..4 -> "вида"
    else -> "видов"
}

/**
 * Strips trailing parenthesized Latin name (e.g. "Голубь сизый (Columba livia)" -> "Голубь сизый")
 * when the Latin name is already displayed on a separate secondary line.
 */
fun russianSpeciesTitle(ruName: String, latName: String = ""): String {
    val trimmed = ruName.trim()
    if (latName.isBlank()) return trimmed
    val stripped = trimmed.replace(Regex("\\s*\\([A-Za-z][A-Za-z\\s.-]*\\)\\s*$"), "").trim()
    return stripped.ifBlank { trimmed }
}
