package ru.rubirds.app.ui.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.local.ObservationEntity
import ru.rubirds.app.data.local.PersonalSpeciesEntity
import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.data.remote.dto.StatsDataDto

class HybridComplexAuditTest {

    private fun obs(id: String, code: String, ru: String, count: Int) = ObservationEntity(
        localObsId = id,
        cardLocalId = "card-1",
        sortOrder = 0,
        taxonCode = code,
        ruName = ru,
        latName = "",
        count = count,
    )

    @Test
    fun cardSpeciesCounterExcludesHybridComplexesWhilePreservingIndividualsAndIntroducedSpecies() {
        val rows = listOf(
            obs("1", "00101", "Рябинник", 3),
            obs("2", "00202", "Каролинская утка", 1), // интродуцент — полноценный вид
            obs("3", "00999", "Комплекс серебристых чаек", 5), // комплекс/гибрид
        )
        val hybridKeys = setOf("999")

        // Видовой счётчик исключает только комплексы/гибриды (интродуцент сохраняется как вид)
        assertEquals(2, rows.recordedSpeciesCount(hybridKeys))
        // Счётчик особей (наблюдений) сохраняет все зарегистрированные наблюдения, включая комплекс
        assertEquals(9, rows.recordedIndividualCount())

        // Карточка только с одним комплексом: 0 видов, но 5 особей
        val hybridOnly = listOf(obs("3", "999", "Комплекс серебристых чаек", 5))
        assertEquals(0, hybridOnly.recordedSpeciesCount(hybridKeys))
        assertEquals(5, hybridOnly.recordedIndividualCount())
    }

    @Test
    fun unifiedTaxonFilterExcludesHybridsWithoutAffectingRegularSpecies() {
        val taxons = listOf(
            TaxonEntity("00101", "0", false, true, "Рябинник", "Turdus pilaris", "", "", "", "", 0L, null),
            TaxonEntity("00102", "0", false, true, "Свиристель", "Bombycilla garrulus", "", "", "", "", 0L, null),
            TaxonEntity("00999", "0", false, true, "Комплекс серебристых чаек", "Larus argentatus", "", "", "", "", 0L, null),
        )
        val filtered = taxons.excludingTaxonKeys(setOf("999"))
        assertEquals(listOf("00101", "00102"), filtered.map { it.code })
        assertTrue(isExcludedTaxonCode("00999", setOf("999")))
        assertFalse(isExcludedTaxonCode("00101", setOf("999")))
    }

    @Test
    fun seenHistoryAndOfflineStatsRespondDynamicallyToHybridFlagChanges() {
        val serverStats = StatsDataDto(
            found = true,
            lifeCount = 2,
            yearCount = 1,
            lifeSpeciesCodes = listOf("101", "999"),
            yearSpeciesCodes = listOf("101", "999"),
        )
        val personal = listOf(
            PersonalSpeciesEntity("101", "2026-01-10", "2026-01-10", 2, inLifeList = true, inCurrentYear = true),
            PersonalSpeciesEntity("999", "2026-01-11", "2026-01-11", 5, inLifeList = true, inCurrentYear = true),
        )
        val local = listOf("102" to true, "998" to true)
        val catalog = listOf("101", "102", "103", "998", "999")

        // Когда 998 и 999 помечены как комплексы/гибриды:
        val withHybridsExcluded = seenHistory(serverStats, personal, local, catalog, excluded = setOf("998", "999"))
        assertEquals(setOf("101", "102"), withHybridsExcluded.life)
        assertEquals(setOf("101", "102"), withHybridsExcluded.year)
        assertTrue(withHybridsExcluded.isLifer("103"))
        assertFalse(withHybridsExcluded.isLifer("999"))
        assertFalse(withHybridsExcluded.isLifer("998"))

        // Если в справочнике сняли флаг isHybridComplex с 999 (стал полноценным видом):
        val afterFlagRemoved = seenHistory(serverStats, personal, local, catalog, excluded = setOf("998"))
        assertEquals(setOf("101", "102", "999"), afterFlagRemoved.life)
        assertEquals(setOf("101", "102", "999"), afterFlagRemoved.year)
        assertFalse(afterFlagRemoved.isLifer("999")) // уже встречен
    }
}
