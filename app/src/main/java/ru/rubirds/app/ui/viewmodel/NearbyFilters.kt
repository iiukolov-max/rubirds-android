package ru.rubirds.app.ui.viewmodel

import ru.rubirds.app.util.GeoUtils
import ru.rubirds.app.util.LatLon

/**
 * D5: explicit search center mode for "Что рядом".
 * GPS coordinates never overwrite [customLat]/[customLon] while in [FOLLOW_GPS],
 * and moving the device never overwrites a user-pinned [FIXED_POINT].
 */
enum class SearchCenterMode {
    FOLLOW_GPS,
    FIXED_POINT,
}

/**
 * D1: unified immutable semantic filter snapshot for map, species list, hotspots, and observation details.
 * Viewport bounding boxes are kept separate from semantic filters.
 */
data class NearbyFilters(
    val days: Int = 30,
    val seasonMode: Boolean = false,
    val radiusKm: Int = 30,
    val regionName: String = "",
    val taxonCode: String = "",
    val goal: String? = null,
    val onlyMine: Boolean = false,
    val centerMode: SearchCenterMode = SearchCenterMode.FOLLOW_GPS,
) {
    /**
     * D1/D2: Returns a clear user explanation when [onlyMine] conflicts with a personal target [goal]
     * (LIFER / YEAR / REGION), or null when the combination is semantically valid.
     */
    fun onlyMineGoalConflictMessage(): String? {
        if (!onlyMine || goal.isNullOrBlank()) return null
        val goalLabel = when (goal.uppercase()) {
            "LIFER" -> "«Лайферы» (ни разу не встречал)"
            "YEAR" -> "«Нет в году»"
            "REGION" -> "«Нет в регионе»"
            else -> "«$goal»"
        }
        return "Фильтр «Только мои наблюдения» несовместим с целью $goalLabel, потому что целевой список показывает ещё не встреченные вами виды."
    }

    /** Atomic filter reset preserving radius and center mode. */
    fun resetSemanticFilters(): NearbyFilters = copy(
        taxonCode = "",
        goal = null,
        onlyMine = false,
    )
}

/**
 * D1: guards asynchronous responses against out-of-order completion.
 */
fun shouldAcceptResponse(requestGeneration: Long, latestGeneration: Long): Boolean =
    requestGeneration > 0L && requestGeneration == latestGeneration

/**
 * D5: avoids hammering the backend on every GPS fix in [SearchCenterMode.FOLLOW_GPS].
 */
fun shouldRefreshForGpsMove(
    previousCenter: LatLon?,
    newGps: LatLon,
    minMoveMeters: Double = 250.0,
): Boolean {
    if (previousCenter == null) return true
    val km = GeoUtils.haversineKm(previousCenter.lat, previousCenter.lon, newGps.lat, newGps.lon)
    return km * 1000.0 >= minMoveMeters
}

/**
 * D4: explicit state classification so UI never renders "0 видов" during loading or error.
 */
enum class NearbyLoadStatus {
    IDLE,
    INITIAL_LOADING,
    REFRESHING_WITH_DATA,
    ERROR_WITH_DATA,
    ERROR_NO_DATA,
    EMPTY,
    READY,
}

fun classifyNearbyLoadStatus(
    loading: Boolean,
    error: String,
    hasData: Boolean,
    visibleCount: Int,
): NearbyLoadStatus = when {
    loading && hasData -> NearbyLoadStatus.REFRESHING_WITH_DATA
    loading -> NearbyLoadStatus.INITIAL_LOADING
    error.isNotBlank() && hasData -> NearbyLoadStatus.ERROR_WITH_DATA
    error.isNotBlank() -> NearbyLoadStatus.ERROR_NO_DATA
    !hasData -> NearbyLoadStatus.IDLE
    visibleCount == 0 -> NearbyLoadStatus.EMPTY
    else -> NearbyLoadStatus.READY
}
