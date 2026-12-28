package ru.rubirds.app.location

import android.location.LocationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationFixSelectorTest {

    @Test
    fun staleGpsDoesNotHideFreshNetworkFix() {
        val staleGps = LocationCandidate(LocationManager.GPS_PROVIDER, 55.75, 37.61, 10f, ageMs = 600_000L)
        val freshNet = LocationCandidate(LocationManager.NETWORK_PROVIDER, 55.76, 37.62, 85f, ageMs = 4_000L)
        val best = LocationFixSelector.pickBest(listOf(staleGps, freshNet), maxAgeMs = 300_000L, maxAccuracyM = 500f)
        assertNotNull(best)
        assertEquals(LocationManager.NETWORK_PROVIDER, best!!.provider)
        assertEquals(55.76, best.lat, 1e-6)
    }

    @Test
    fun freshPreciseGpsBeatsCoarseNetwork() {
        val net = LocationCandidate(LocationManager.NETWORK_PROVIDER, 55.76, 37.62, 70f, ageMs = 2_000L)
        val gps = LocationCandidate(LocationManager.GPS_PROVIDER, 55.751, 37.611, 8f, ageMs = 5_000L)
        val best = LocationFixSelector.pickBest(listOf(net, gps), maxAgeMs = 300_000L, maxAccuracyM = 500f)
        assertNotNull(best)
        assertEquals(LocationManager.GPS_PROVIDER, best!!.provider)
    }

    @Test
    fun progressiveRefinementReplacesNetworkWithGps() {
        val net = LocationCandidate(LocationManager.NETWORK_PROVIDER, 55.76, 37.62, 65f, ageMs = 1_000L)
        val gps = LocationCandidate(LocationManager.GPS_PROVIDER, 55.751, 37.611, 12f, ageMs = 500L)
        assertTrue(LocationFixSelector.shouldReplace(net, gps))
        assertFalse(LocationFixSelector.shouldReplace(gps, net))
    }

    @Test
    fun rejectsTooOldOrTooInaccurate() {
        val old = LocationCandidate(LocationManager.NETWORK_PROVIDER, 55.76, 37.62, 80f, ageMs = 900_000L)
        val huge = LocationCandidate(LocationManager.NETWORK_PROVIDER, 55.76, 37.62, 1200f, ageMs = 2_000L)
        assertNull(LocationFixSelector.pickBest(listOf(old, huge), maxAgeMs = 300_000L, maxAccuracyM = 500f))
    }
}
