package ru.rubirds.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeciesLabelTest {
    @Test fun pluralForms() {
        for (n in listOf(1, 21, 101)) assertEquals("вид", speciesLabel(n))
        for (n in listOf(2, 4, 23)) assertEquals("вида", speciesLabel(n))
        for (n in listOf(0, 5, 11, 12, 14, 111)) assertEquals("видов", speciesLabel(n))
    }
}
