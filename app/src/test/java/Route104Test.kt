import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.ui.viewmodel.*
import ru.rubirds.app.ui.components.*
import ru.rubirds.app.data.local.RegionEntity
import ru.rubirds.app.data.remote.dto.StatsDataDto

class Route104Test {
    private val stats = StatsDataDto(found=true, lifeCount=1, lifeSpeciesCodes=listOf("34391"))
    private val catalog = listOf("00034391","002","003")
    @Test fun leadingZerosAndDraft() {
        val history = seenHistory(stats, emptyList(), listOf("2" to true), catalog)
        assertFalse(history.isLifer("00034391"))
        assertFalse(history.isLifer("002"))
        assertTrue(history.isLifer("003"))
        assertTrue("2" in history.year)
    }
    @Test fun missingHistory() {
        assertFalse(SeenHistory().isLifer("003"))
        assertFalse(seenHistory(stats.copy(lifeCount=2),emptyList(),emptyList(),catalog).isLifer("003"))
    }
    @Test fun regionScope() {
        val country = RegionEntity("1","","Россия","RU","")
        val oblast = RegionEntity("2","1","Тульская область","","")
        val list = listOf(country,oblast,oblast.copy(parentCode="4",code="3"))
        assertEquals(oblast,matchRegion(list,country,"Тульская обл."))
        assertEquals(country,matchRegion(list,country,null))
        assertEquals(2,countryRegions(list,country).size)
    }

    @Test fun chartShowsLifetimeFirstsOnly() {
        val s = stats.copy(byYear=listOf(
            ru.rubirds.app.data.remote.dto.YearStatDto(2024, 5, 5),
            ru.rubirds.app.data.remote.dto.YearStatDto(2025, 4, 1)
        ), byCountry=listOf(ru.rubirds.app.data.remote.dto.PlaceStatDto("Россия", 6)))
        val years = ru.rubirds.app.ui.screens.chartBars(s,true)
        assertEquals("2025",years.first().label)
        assertEquals(1,years.first().lifers)
        assertEquals(4,years.first().species)
        assertEquals(6,ru.rubirds.app.ui.screens.chartBars(s,false).single().species)
    }
}
