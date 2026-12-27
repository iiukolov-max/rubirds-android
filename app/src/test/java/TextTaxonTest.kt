package ru.rubirds.app.ui.viewmodel

import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.local.ObservationEntity

class TextTaxonTest {
    private fun row(code: String, n: Int) = ObservationEntity(
        localObsId = "row", cardLocalId = "card", sortOrder = 0, taxonCode = code,
        ruName = "Воробей", latName = "", count = n)

    @Test fun freeTextDoesNotCount() {
        val rows = listOf(row("", 90), row("\u00a0", 10))
        assertEquals(0, rows.recordedSpeciesCount())
        assertEquals(0, rows.recordedIndividualCount())
    }

    @Test fun sameNameDoesNotMergeIntoCatalogSpecies() {
        val rows = listOf(row("", 90), row("1\u00a0234", 2), row("1234", 3))
        assertEquals(1, rows.recordedSpeciesCount())
        assertEquals(5, rows.recordedIndividualCount())
        assertEquals(3, rows.size)
    }

    @Test fun hybridIsRecordedButExcluded() {
        val rows = listOf(row("1\u00a0234", 7), row("1234", 2), row("", 6), row("9876", 3))
        val excluded = setOf("1234")
        assertEquals(1, rows.recordedSpeciesCount(excluded))
        assertEquals(3, rows.recordedIndividualCount(excluded))
        assertEquals(2, rows.recordedSpeciesCount())
        val history = seenHistory(null, emptyList(), listOf("1 234" to true), listOf("1234"), excluded)
        assertTrue(history.life.isEmpty() && history.year.isEmpty())
        assertFalse(history.copy(complete = true).isLifer("1 234"))
    }

    @Test fun textIsNotALifer() {
        val history = seenHistory(null, emptyList(), listOf("" to true, "1234" to true), listOf("1234"))
        assertEquals(setOf("1234"), history.life)
        assertEquals(history.life, history.year)
        assertFalse(history.copy(complete = true).isLifer(""))
    }
}
