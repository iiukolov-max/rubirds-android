import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.remote.dto.SquareBoxDto
import ru.rubirds.app.ui.screens.isClusterSeparable
import ru.rubirds.app.ui.viewmodel.NearbyFilters
import ru.rubirds.app.ui.viewmodel.NearbyLoadStatus
import ru.rubirds.app.ui.viewmodel.NearbyUiState
import ru.rubirds.app.ui.viewmodel.SearchCenterMode
import ru.rubirds.app.ui.viewmodel.classifyNearbyLoadStatus
import ru.rubirds.app.ui.viewmodel.shouldAcceptResponse
import ru.rubirds.app.ui.viewmodel.shouldRefreshForGpsMove
import ru.rubirds.app.util.LatLon

class StageDNearbyFiltersAndStateTest {

    @Test
    fun t17_t18_onlyMineAndTargetGoalConflictIsExplicitlyReported() {
        val conflictLifer = NearbyFilters(onlyMine = true, goal = "LIFER")
        assertNotNull(conflictLifer.onlyMineGoalConflictMessage())
        assertTrue(conflictLifer.onlyMineGoalConflictMessage()!!.contains("Лайферы"))

        val validGoalOnly = NearbyFilters(onlyMine = false, goal = "LIFER")
        assertNull(validGoalOnly.onlyMineGoalConflictMessage())

        val validMineOnly = NearbyFilters(onlyMine = true, goal = null)
        assertNull(validMineOnly.onlyMineGoalConflictMessage())

        val reset = conflictLifer.copy(taxonCode = "0001", radiusKm = 50, centerMode = SearchCenterMode.FIXED_POINT)
            .resetSemanticFilters()
        assertEquals("", reset.taxonCode)
        assertNull(reset.goal)
        assertFalse(reset.onlyMine)
        assertEquals(50, reset.radiusKm)
        assertEquals(SearchCenterMode.FIXED_POINT, reset.centerMode)
    }

    @Test
    fun t19_staleResponseGenerationIsRejected() {
        assertFalse(shouldAcceptResponse(requestGeneration = 1L, latestGeneration = 2L))
        assertFalse(shouldAcceptResponse(requestGeneration = 0L, latestGeneration = 0L))
        assertTrue(shouldAcceptResponse(requestGeneration = 3L, latestGeneration = 3L))
    }

    @Test
    fun t20_separableAndNonSeparableClustersAreDistinguished() {
        val separable = SquareBoxDto(s = 55.70, n = 55.75, w = 37.50, e = 37.60)
        assertTrue(isClusterSeparable(separable, count = 5))

        val coincident = SquareBoxDto(s = 55.7500, n = 55.7500, w = 37.6000, e = 37.6000)
        assertFalse(isClusterSeparable(coincident, count = 5))

        val single = SquareBoxDto(s = 55.75, n = 55.75, w = 37.60, e = 37.60)
        assertFalse(isClusterSeparable(single, count = 1))
    }

    @Test
    fun t21_loadingAndErrorStatesNeverReportFalseEmptyZero() {
        assertEquals(
            NearbyLoadStatus.INITIAL_LOADING,
            classifyNearbyLoadStatus(loading = true, error = "", hasData = false, visibleCount = 0),
        )
        assertEquals(
            NearbyLoadStatus.REFRESHING_WITH_DATA,
            classifyNearbyLoadStatus(loading = true, error = "", hasData = true, visibleCount = 12),
        )
        assertEquals(
            NearbyLoadStatus.ERROR_NO_DATA,
            classifyNearbyLoadStatus(loading = false, error = "Нет связи", hasData = false, visibleCount = 0),
        )
        assertEquals(
            NearbyLoadStatus.ERROR_WITH_DATA,
            classifyNearbyLoadStatus(loading = false, error = "Таймаут", hasData = true, visibleCount = 12),
        )
        assertEquals(
            NearbyLoadStatus.EMPTY,
            classifyNearbyLoadStatus(loading = false, error = "", hasData = true, visibleCount = 0),
        )
        assertEquals(
            NearbyLoadStatus.READY,
            classifyNearbyLoadStatus(loading = false, error = "", hasData = true, visibleCount = 7),
        )
    }

    @Test
    fun t22_gpsAndFixedSearchCenterModesAreIndependent() {
        val gpsMode = NearbyUiState(
            centerMode = SearchCenterMode.FOLLOW_GPS,
            gpsLat = 55.75,
            gpsLon = 37.61,
            customLat = 59.93,
            customLon = 30.33,
        )
        assertEquals(55.75, gpsMode.effectiveCenterLat!!, 0.0001)
        assertEquals(37.61, gpsMode.effectiveCenterLon!!, 0.0001)

        val fixedMode = gpsMode.copy(centerMode = SearchCenterMode.FIXED_POINT)
        assertEquals(59.93, fixedMode.effectiveCenterLat!!, 0.0001)
        assertEquals(30.33, fixedMode.effectiveCenterLon!!, 0.0001)

        // Small GPS jitter (< 250m) should not trigger backend refresh; significant move should
        val base = LatLon(55.7558, 37.6173)
        val jitter = LatLon(55.7560, 37.6174) // ~23m
        val moved = LatLon(55.7600, 37.6173)  // ~467m
        assertFalse(shouldRefreshForGpsMove(base, jitter))
        assertTrue(shouldRefreshForGpsMove(base, moved))
        assertTrue(shouldRefreshForGpsMove(null, base))
    }
}
