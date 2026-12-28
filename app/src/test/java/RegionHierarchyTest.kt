import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.local.RegionEntity
import ru.rubirds.app.ui.components.computeFrequentRegionCodes
import ru.rubirds.app.ui.components.detectOblastCrossing
import ru.rubirds.app.ui.components.elevateToRegionLevel
import ru.rubirds.app.ui.components.filterRegionsForPicker
import ru.rubirds.app.ui.components.isGeneralListRegion
import ru.rubirds.app.ui.components.isMajorCityException
import ru.rubirds.app.ui.components.matchRegionByAddress
import ru.rubirds.app.ui.components.regionDepth

class RegionHierarchyTest {

    private val ru = RegionEntity("RU", "", "Россия", "RU", "")
    private val mo = RegionEntity("MO", "RU", "Московская область", "50", "")
    private val msk = RegionEntity("MSK", "MO", "Москва", "77", "")
    private val odin = RegionEntity("ODIN", "MO", "Одинцовский район", "", "")
    private val lo = RegionEntity("LO", "RU", "Ленинградская область", "47", "")
    private val spb = RegionEntity("SPB", "LO", "Санкт-Петербург", "78", "")
    private val irk = RegionEntity("IRK", "RU", "Иркутская область", "38", "")
    private val nizhn = RegionEntity("NIZHN", "IRK", "Нижнеилимский р-н (Иркутская область)", "", "")
    private val tat = RegionEntity("TAT", "RU", "Татарстан", "16", "")
    private val by = RegionEntity("BY", "", "Беларусь", "BY", "")
    private val minskObl = RegionEntity("MO_BY", "BY", "Минская область", "", "")

    private val allRegions = listOf(ru, mo, msk, odin, lo, spb, irk, nizhn, tat, by, minskObl)
    private val byCode = allRegions.associateBy { it.code }

    @Test
    fun depthAndMajorCityExceptions() {
        assertEquals(0, regionDepth(ru, byCode))
        assertEquals(1, regionDepth(mo, byCode))
        assertEquals(2, regionDepth(msk, byCode))
        assertEquals(2, regionDepth(odin, byCode))
        assertEquals(2, regionDepth(spb, byCode))

        assertTrue(isMajorCityException(msk))
        assertTrue(isMajorCityException(spb))
        assertTrue(isMajorCityException(RegionEntity("M2", "MO", "г. Москва (Россия)", "", "")))
        assertFalse(isMajorCityException(mo))
        assertFalse(isMajorCityException(odin))

        assertTrue(isGeneralListRegion(ru, byCode))
        assertTrue(isGeneralListRegion(mo, byCode))
        assertTrue(isGeneralListRegion(msk, byCode))
        assertTrue(isGeneralListRegion(spb, byCode))
        assertFalse(isGeneralListRegion(odin, byCode))
        assertFalse(isGeneralListRegion(nizhn, byCode))
    }

    @Test
    fun elevateClimbsDistrictsButKeepsMajorCities() {
        assertEquals(mo, elevateToRegionLevel(odin, byCode))
        assertEquals(irk, elevateToRegionLevel(nizhn, byCode))
        assertEquals(msk, elevateToRegionLevel(msk, byCode))
        assertEquals(spb, elevateToRegionLevel(spb, byCode))
        assertEquals(mo, elevateToRegionLevel(mo, byCode))
        assertEquals(ru, elevateToRegionLevel(ru, byCode))
    }

    @Test
    fun pickerHidesDistrictsUntilSearched() {
        val emptyQuery = filterRegionsForPicker(allRegions, ru, worldwide = false, query = "")
        val emptyCodes = emptyQuery.map { it.code }.toSet()
        assertTrue("RU" in emptyCodes)
        assertTrue("MO" in emptyCodes)
        assertTrue("MSK" in emptyCodes)
        assertTrue("SPB" in emptyCodes)
        assertTrue("IRK" in emptyCodes)
        assertTrue("BY" in emptyCodes) // R1: all countries available directly
        assertFalse("MO_BY" in emptyCodes) // R1: foreign subdivisions hidden until searched
        assertFalse("ODIN" in emptyCodes)
        assertFalse("NIZHN" in emptyCodes)

        val districtSearch = filterRegionsForPicker(allRegions, ru, worldwide = false, query = "Нижнеилим")
        assertEquals(listOf("NIZHN"), districtSearch.map { it.code })

        val odinSearch = filterRegionsForPicker(allRegions, ru, worldwide = false, query = "Одинцов")
        assertEquals(listOf("ODIN"), odinSearch.map { it.code })

        val foreignCountrySearch = filterRegionsForPicker(allRegions, ru, worldwide = false, query = "Бел")
        assertEquals(listOf("BY"), foreignCountrySearch.map { it.code })
    }

    @Test
    fun foreignSubdivisionsElevateToCountryInGpsAndFrequent() {
        val kz = RegionEntity("KZ", "", "Казахстан", "KZ", "")
        val almatyObl = RegionEntity("ALM", "KZ", "Алматинская область", "", "")
        val list = allRegions + listOf(kz, almatyObl)
        val map = list.associateBy { it.code }

        assertEquals(kz, elevateToRegionLevel(almatyObl, map))
        assertEquals(kz, matchRegionByAddress(list, kz, "Алматинская область", "Алматы"))
        assertEquals(listOf("KZ"), computeFrequentRegionCodes(listOf("ALM", "ALM", "KZ"), list, 5))
    }

    @Test
    fun gpsMatchesMajorCitiesOblastsAndRepublicsNeverDistricts() {
        assertEquals(msk, matchRegionByAddress(allRegions, ru, "Московская область", "Москва"))
        assertEquals(msk, matchRegionByAddress(allRegions, ru, "Москва", "Москва"))
        assertEquals(spb, matchRegionByAddress(allRegions, ru, "Ленинградская область", "Санкт-Петербург"))
        assertEquals(mo, matchRegionByAddress(allRegions, ru, "Московская обл.", "Одинцово"))
        assertEquals(tat, matchRegionByAddress(allRegions, ru, "Республика Татарстан", "Казань"))
        assertEquals(ru, matchRegionByAddress(allRegions, ru, "Неизвестная область", "Город"))
    }

    @Test
    fun frequentRegionsAggregatesDistrictsUnderParentOblast() {
        val frequent = computeFrequentRegionCodes(
            cardRegionCodes = listOf("ODIN", "ODIN", "MO", "MSK", "MSK", "NIZHN"),
            regions = allRegions,
            limit = 5,
        )
        assertEquals(listOf("MO", "MSK", "IRK"), frequent)
    }

    @Test
    fun detectsOblastCrossingAndSkipsCountryOrSameOblast() {
        val cross = detectOblastCrossing("c1", "MO", irk, ru, byCode)
        assertNotNull(cross)
        assertEquals("MO", cross!!.currentRegionCode)
        assertEquals("IRK", cross.detectedRegionCode)
        assertEquals("RU", cross.countryCode)

        val mskToMo = detectOblastCrossing("c1", "MSK", mo, ru, byCode)
        assertNotNull(mskToMo)
        assertEquals("MSK", mskToMo!!.currentRegionCode)
        assertEquals("MO", mskToMo.detectedRegionCode)

        assertNull(detectOblastCrossing("c1", "ODIN", mo, ru, byCode))
        assertNull(detectOblastCrossing("c1", "MO", mo, ru, byCode))
        assertNull(detectOblastCrossing("c1", "RU", irk, ru, byCode))
        assertNull(detectOblastCrossing("c1", "MO", ru, ru, byCode))
    }
}
