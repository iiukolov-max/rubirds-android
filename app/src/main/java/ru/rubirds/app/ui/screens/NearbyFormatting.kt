package ru.rubirds.app.ui.screens

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

private val MONTHS_GENITIVE = arrayOf(
    "января", "февраля", "марта", "апреля", "мая", "июня",
    "июля", "августа", "сентября", "октября", "ноября", "декабря",
)

/**
 * N4: Human-readable date formatting:
 * "Сегодня", "Вчера", "3 дня назад", "15 ноября", "15 ноября 2025 года".
 */
internal fun formatRelativeBirdDate(isoDate: String, today: LocalDate = LocalDate.now()): String {
    val head = isoDate.trim().take(10)
    val parsed = runCatching { LocalDate.parse(head) }.getOrNull() ?: return isoDate
    val diff = ChronoUnit.DAYS.between(parsed, today)
    return when {
        diff == 0L -> "Сегодня"
        diff == 1L -> "Вчера"
        diff in 2L..4L -> "$diff дня назад"
        diff in 5L..6L -> "$diff дней назад"
        parsed.year == today.year -> "${parsed.dayOfMonth} ${MONTHS_GENITIVE[parsed.monthValue - 1]}"
        else -> "${parsed.dayOfMonth} ${MONTHS_GENITIVE[parsed.monthValue - 1]} ${parsed.year} года"
    }
}

/**
 * N4: Human-readable distance formatting. Never substitutes null with 0.
 */
internal fun formatDistanceLabel(distKm: Double?): String {
    if (distKm == null || distKm.isNaN() || distKm < 0.0) return ""
    return when {
        distKm < 0.1 -> "Менее 100 м"
        distKm < 1.0 -> "${(distKm * 1000.0).roundToInt()} м"
        else -> String.format(Locale.getDefault(), "%.1f км", distKm)
    }
}

/**
 * Requirements 04-07: Determine whether a tapped cluster spans distinct coordinates
 * (separable -> zoom to cluster bounds + open non-modal detail sheet)
 * or represents coincident points / single observation (coincident -> open sheet without zoom).
 */
internal fun isClusterSeparable(
    bounds: ru.rubirds.app.data.remote.dto.SquareBoxDto?,
    count: Int,
): Boolean {
    if (count <= 1 || bounds == null) return false
    val dLat = kotlin.math.abs(bounds.n - bounds.s)
    val dLon = kotlin.math.abs(bounds.e - bounds.w)
    return dLat > 0.00015 || dLon > 0.00015
}
