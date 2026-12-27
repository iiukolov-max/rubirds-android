import org.junit.Assert.assertEquals
import org.junit.Test
import ru.rubirds.app.ui.screens.formatDistanceLabel
import ru.rubirds.app.ui.screens.formatRelativeBirdDate
import java.time.LocalDate

class NearbyFormattingTest {

    @Test
    fun formatsRelativeDatesAndYears() {
        val today = LocalDate.of(2026, 12, 24)
        assertEquals("Сегодня", formatRelativeBirdDate("2026-12-24", today))
        assertEquals("Вчера", formatRelativeBirdDate("2026-12-23", today))
        assertEquals("3 дня назад", formatRelativeBirdDate("2026-12-21", today))
        assertEquals("5 дней назад", formatRelativeBirdDate("2026-12-19", today))
        assertEquals("15 ноября", formatRelativeBirdDate("2026-11-15", today))
        assertEquals("15 ноября 2025 года", formatRelativeBirdDate("2025-11-15", today))
    }

    @Test
    fun formatsDistancesAndNeverTurnsNullIntoZero() {
        assertEquals("", formatDistanceLabel(null))
        assertEquals("Менее 100 м", formatDistanceLabel(0.04))
        assertEquals("450 м", formatDistanceLabel(0.45))
        assertEquals("2.3 км", formatDistanceLabel(2.34).replace(',', '.'))
    }
}
