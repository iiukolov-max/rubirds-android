package ru.rubirds.app.data.local

import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.remote.dto.*

class RegionalStatusTest {
    @Test fun regionAndCountryOnly() {
        fun region(code: String, parent: String = "") = RegionDto(code = code, parentCode = parent)
        fun status(r: String, bird: String, introduced: Boolean = true) = RegionalChecklistDto(
            regionCode = r, items = listOf(RegionalChecklistItemDto(taxonCode = bird, isIntroduced = introduced)))
        val rules = CatalogsResponseDto(
            regions = listOf(region("1"), region("2","1"), region("3","2"), region("4","1"), region("5")),
            checklists = listOf(status("1","1 234"), status("2","22"), status("3","33"), status("4","22",false))
        ).regionalExclusions()
        assertEquals(setOf("1234","22"), rules["3"])
        assertEquals(setOf("1234"), rules["4"])
        assertNull(rules["5"])
        val dates = listOf("3" to "05-10","4" to "06-15").filterNot { "22" in rules[it.first].orEmpty() }
        assertEquals(listOf("06-15"), dates.map { it.second })
    }
}
