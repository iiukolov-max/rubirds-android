package ru.rubirds.app.ui.viewmodel

import org.junit.Assert.*
import org.junit.Test

class TaxonKeyTest {
    @Test fun groupedNumbers() {
        for (sep in listOf(" ", "\u00A0", "\u202F"))
            assertEquals("12345", speciesKey("012" + sep + "345"))
    }
    @Test fun noCollisions() {
        val codes = (1000..99999).map { it.toString().dropLast(3) + "\u00A0" + it.toString().takeLast(3) }
        assertEquals(99000, codes.map(::speciesKey).toSet().size)
    }
}
