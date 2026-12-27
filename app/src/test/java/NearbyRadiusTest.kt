package ru.rubirds.app.data.repository

import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.remote.dto.*

class NearbyRadiusTest {
    @Test fun changingRadiusFiltersPlacesWithoutLosingSource() {
        val places = listOf(0.0, 0.1, 0.5).map { NearbyHotspotDto(lat = it, lon = 0.0) }
        val source = NearbyDataDto(hotspots = places)
        assertEquals(1, source.inSearchRadius(0.0,0.0,5).hotspots.size)
        assertEquals(2, source.inSearchRadius(0.0,0.0,30).hotspots.size)
        assertEquals(3, source.hotspots.size)
    }
}
