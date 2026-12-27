package ru.rubirds.app.ui.viewmodel

import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.local.RegionEntity

class IntroducedLiferTest {

    private val russia = RegionEntity(code = "0001", parentCode = "", name = "Россия", regionCode = "RU", osmId = "")
    private val moscowObl = RegionEntity(code = "0050", parentCode = "0001", name = "Московская область", regionCode = "RU-MOS", osmId = "")
    private val otherCountry = RegionEntity(code = "0099", parentCode = "", name = "США", regionCode = "US", osmId = "")

    @Test
    fun inheritsIntroducedSpeciesFromParentCountry() {
        val introducedMap = mapOf(
            "1" to setOf("777"), // Carolina duck introduced in Russia
        )
        val forMoscowObl = introducedKeysForRegionChain("0050", listOf(russia, moscowObl, otherCountry), introducedMap)
        assertTrue("Introduced species from Russia must apply to Moscow region", "777" in forMoscowObl)

        val forUs = introducedKeysForRegionChain("0099", listOf(russia, moscowObl, otherCountry), introducedMap)
        assertFalse("Russia introduced species must NOT apply to USA", "777" in forUs)
    }

    @Test
    fun introducedSpeciesIsExcludedFromLiferBannerAndBadgeCheck() {
        val seen = SeenHistory(life = setOf("100"), year = setOf("100"), complete = true, excluded = emptySet())
        val introducedForCard = introducedKeysForRegionChain(
            regionCode = "0050",
            regions = listOf(russia, moscowObl),
            introducedMap = mapOf("1" to setOf("777")),
        )
        // Without introduced check, Carolina duck would be considered a lifer
        assertTrue(seen.isLifer("777"))
        // With introduced check, it is NOT a lifer in Russia / Moscow region
        val isLifer = seen.isLifer("777") && speciesKey("777") !in introducedForCard
        assertFalse(isLifer)
        // A regular unseen species still IS a lifer
        assertTrue(seen.isLifer("888") && speciesKey("888") !in introducedForCard)
    }
}
