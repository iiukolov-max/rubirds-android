package ru.rubirds.app.ui.screens
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class CardDateTest {
    @Test fun changeDay_keepsTimeAndSuffix_whenSettingLeapDay() {
        val leapDay = LocalDate.of(2024, 2, 29)
        assertEquals("2024-02-29T14:30:00+02:00", changeDay("2023-03-15T14:30:00+02:00", leapDay))
    }
}
