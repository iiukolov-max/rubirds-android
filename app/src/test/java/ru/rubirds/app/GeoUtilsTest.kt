package ru.rubirds.app

import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.util.GeoUtils
import ru.rubirds.app.util.LatLon

class GeoUtilsTest {

    @Test
    fun formatsAndParsesGpsCleanly() {
        val s = GeoUtils.formatGps(55.751234, 37.618423)
        assertEquals("55.751234, 37.618423", s)
        val parsed = GeoUtils.parseGps(s)
        assertNotNull(parsed)
        assertEquals(55.751234, parsed!!.lat, 1e-6)
        assertEquals(37.618423, parsed.lon, 1e-6)
    }

    @Test
    fun rejectsZeroAndTeleportTrackPoints() {
        assertFalse(GeoUtils.shouldAcceptTrackPoint(null, null, 0.0, 0.0, 1000L, 5f))
        assertFalse(GeoUtils.shouldAcceptTrackPoint(null, null, 55.75, 37.62, 1000L, 120f))

        val prev = LatLon(55.7500, 37.6200)
        // Stationary jitter (~2 m) should be filtered out
        assertFalse(GeoUtils.shouldAcceptTrackPoint(prev, 1000L, 55.75001, 37.62001, 5000L, 10f))
        // Impossible jump (~111 km in 2 sec) should be filtered out
        assertFalse(GeoUtils.shouldAcceptTrackPoint(prev, 1000L, 56.7500, 37.6200, 3000L, 8f))
        // Valid walking step (~110 m in 60 sec) accepted
        assertTrue(GeoUtils.shouldAcceptTrackPoint(prev, 1000L, 55.7510, 37.6200, 61000L, 8f))
    }

    @Test
    fun calculatesRouteLengthKm() {
        val km = GeoUtils.computeRouteLengthKm(
            listOf(LatLon(55.7500, 37.6200), LatLon(55.7590, 37.6200))
        )
        assertTrue("Expected ~1.0 km, got $km", km in 0.95..1.05)
    }
}
