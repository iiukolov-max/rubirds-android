package ru.rubirds.app.ui.screens

import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.data.remote.dto.NearbyObservationItemDto
import ru.rubirds.app.data.remote.dto.SquareBoxDto
import ru.rubirds.app.ui.viewmodel.isExcludedTaxonCode
import ru.rubirds.app.ui.viewmodel.speciesKey
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.PI

internal enum class ClusterTapActionType {
    OPEN_SINGLE,
    ZOOM_TO_SPLIT,
    OPEN_CLUSTER_SHEET,
}

internal data class ClusterTapDecision(
    val action: ClusterTapActionType,
    val targetZoom: Double? = null,
    val targetBounds: SquareBoxDto? = null,
    val reason: String = "",
)

internal enum class SheetHeightState {
    COLLAPSED,
    HALF,
    EXPANDED,
}

internal sealed interface ClusterSheetLevel {
    data object SpeciesList : ClusterSheetLevel
    data class SpeciesObservations(
        val taxonCode: String,
        val ruName: String,
        val latName: String,
        val skippedSpeciesList: Boolean = false,
    ) : ClusterSheetLevel
    data object AllObservations : ClusterSheetLevel
}

internal data class SelectedClusterInfo(
    val key: String,
    val centerLat: Double,
    val centerLon: Double,
    val count: Int,
    val speciesCount: Int,
    val lastDate: String,
    val names: List<String>,
    val bounds: SquareBoxDto?,
)

internal data class ClusterSpeciesGroup(
    val taxonCode: String,
    val ruName: String,
    val latName: String,
    val thumb: String?,
    val observationsCount: Int,
    val latestDate: String,
    val taxonomyOrder: Int,
)

internal const val CLUSTER_MAX_SPLIT_ZOOM = 18.0
private const val COINCIDENT_EPS_DEG = 0.00002 // ~2.2 m
private const val SERVER_MIN_GRID_STEP_DEG = 0.00060 // ~65 m (server _mobile_map min span 0.01 / 17)

internal fun clusterSelectionKey(
    centerLat: Double,
    centerLon: Double,
    bounds: SquareBoxDto?,
): String {
    val s = bounds?.s ?: centerLat
    val n = bounds?.n ?: centerLat
    val w = bounds?.w ?: centerLon
    val e = bounds?.e ?: centerLon
    return String.format(java.util.Locale.US, "%.5f:%.5f:%.5f:%.5f", s, n, w, e)
}

/**
 * Decides what should happen when user taps a map marker or cluster.
 *
 * Guarantees:
 * - Single observation -> OPEN_SINGLE.
 * - Coincident or very close points that cannot split before [maxSplitZoom] -> OPEN_CLUSTER_SHEET directly.
 * - Already at/above [maxSplitZoom] -> OPEN_CLUSTER_SHEET directly.
 * - Single server-grid cell smaller than server's minimum grid step -> OPEN_CLUSTER_SHEET directly.
 * - Repeated tap on the same unchanged cluster -> OPEN_CLUSTER_SHEET directly (no dead-end zoom loop).
 * - Otherwise -> ZOOM_TO_SPLIT to a zoom level that actually separates the points.
 */
internal fun decideClusterTapAction(
    count: Int,
    bounds: SquareBoxDto?,
    currentZoom: Double,
    maxSplitZoom: Double = CLUSTER_MAX_SPLIT_ZOOM,
    clusterRadiusDp: Double = 48.0,
    subPointCount: Int = 2,
    sameClusterAsLastZoomTap: Boolean = false,
): ClusterTapDecision {
    if (count <= 1) {
        return ClusterTapDecision(ClusterTapActionType.OPEN_SINGLE, reason = "single_observation")
    }
    if (bounds == null) {
        return ClusterTapDecision(ClusterTapActionType.OPEN_CLUSTER_SHEET, reason = "no_bounds")
    }
    val dLat = abs(bounds.n - bounds.s)
    val dLon = abs(bounds.e - bounds.w)
    if (dLat <= COINCIDENT_EPS_DEG && dLon <= COINCIDENT_EPS_DEG) {
        return ClusterTapDecision(ClusterTapActionType.OPEN_CLUSTER_SHEET, reason = "coincident_coordinates")
    }
    if (sameClusterAsLastZoomTap) {
        return ClusterTapDecision(ClusterTapActionType.OPEN_CLUSTER_SHEET, reason = "unchanged_after_previous_zoom")
    }
    if (currentZoom >= maxSplitZoom - 0.15) {
        return ClusterTapDecision(ClusterTapActionType.OPEN_CLUSTER_SHEET, reason = "max_zoom_reached")
    }
    // If all points came from a single server-side grid bucket narrower than server's finest grid,
    // zooming further will not produce distinct server markers.
    if (subPointCount <= 1 && dLat < SERVER_MIN_GRID_STEP_DEG && dLon < SERVER_MIN_GRID_STEP_DEG) {
        return ClusterTapDecision(ClusterTapActionType.OPEN_CLUSTER_SHEET, reason = "below_server_grid_resolution")
    }

    val midLat = ((bounds.s + bounds.n) / 2.0).coerceIn(-85.0, 85.0)
    val cosLat = cos(midLat * PI / 180.0).coerceAtLeast(0.15)
    val effectiveSpanDeg = max(dLat, dLon * cosLat)

    // In Web Mercator (256 dp per tile at zoom 0), degrees-per-dp at zoom z is 360 * cosLat / (256 * 2^z).
    // For the cluster to visually separate beyond clusterRadiusDp (with 1.4x margin), we need:
    // effectiveSpanDeg * (256 * 2^z) / (360 * cosLat) >= clusterRadiusDp * 1.4
    val desiredDp = clusterRadiusDp * 1.4
    val ratio = (desiredDp * 360.0 * cosLat) / (256.0 * effectiveSpanDeg)
    val requiredZoom = if (ratio <= 1.0) currentZoom + 1.0 else (ln(ratio) / ln(2.0))

    if (requiredZoom > maxSplitZoom + 0.05) {
        return ClusterTapDecision(ClusterTapActionType.OPEN_CLUSTER_SHEET, reason = "too_close_to_split_within_max_zoom")
    }

    val targetZoom = max(currentZoom + 1.5, requiredZoom).coerceAtMost(maxSplitZoom)
    if (targetZoom - currentZoom < 0.35) {
        return ClusterTapDecision(ClusterTapActionType.OPEN_CLUSTER_SHEET, reason = "insufficient_zoom_gain")
    }

    return ClusterTapDecision(
        action = ClusterTapActionType.ZOOM_TO_SPLIT,
        targetZoom = targetZoom,
        targetBounds = bounds,
        reason = "separable_cluster",
    )
}

internal fun stepSheetHeightUp(current: SheetHeightState): SheetHeightState = when (current) {
    SheetHeightState.COLLAPSED -> SheetHeightState.HALF
    SheetHeightState.HALF -> SheetHeightState.EXPANDED
    SheetHeightState.EXPANDED -> SheetHeightState.EXPANDED
}

internal fun stepSheetHeightDown(current: SheetHeightState): SheetHeightState = when (current) {
    SheetHeightState.EXPANDED -> SheetHeightState.HALF
    SheetHeightState.HALF -> SheetHeightState.COLLAPSED
    SheetHeightState.COLLAPSED -> SheetHeightState.COLLAPSED
}

/**
 * Groups observations inside a selected cluster by species, respecting active hybrid filtering
 * and taxonomic ordering from the species catalog.
 *
 * Note: observationsCount is the number of observation records (not individual bird count).
 */
internal fun buildClusterSpeciesGroups(
    observations: List<NearbyObservationItemDto>,
    catalogSpecies: List<TaxonEntity>,
    hybridKeys: Set<String>,
    selectedTaxonCode: String,
): List<ClusterSpeciesGroup> {
    val deduped = observations.distinctBy { it.id }.filter { obs ->
        if (selectedTaxonCode.isNotBlank()) {
            speciesKey(obs.taxonCode) == speciesKey(selectedTaxonCode)
        } else {
            !isExcludedTaxonCode(obs.taxonCode, hybridKeys)
        }
    }
    if (deduped.isEmpty()) return emptyList()

    val catalogByKey = HashMap<String, Pair<Int, TaxonEntity>>(catalogSpecies.size)
    catalogSpecies.forEachIndexed { idx, t ->
        val k = speciesKey(t.code)
        if (k.isNotEmpty() && k !in catalogByKey) {
            catalogByKey[k] = idx to t
        }
    }

    val grouped = LinkedHashMap<String, MutableList<NearbyObservationItemDto>>()
    for (obs in deduped) {
        val k = speciesKey(obs.taxonCode).ifEmpty { obs.ru.trim().lowercase() }
        grouped.getOrPut(k) { mutableListOf() }.add(obs)
    }

    return grouped.entries.map { (k, list) ->
        val first = list.first()
        val catEntry = catalogByKey[k]
        val tax = catEntry?.second
        ClusterSpeciesGroup(
            taxonCode = first.taxonCode.ifBlank { tax?.code.orEmpty() },
            ruName = first.ru.ifBlank { tax?.ru.orEmpty() }.ifBlank { first.latName },
            latName = first.latName.ifBlank { tax?.lat.orEmpty() },
            thumb = tax?.thumb,
            observationsCount = list.size,
            latestDate = list.maxOfOrNull { it.date } ?: "",
            taxonomyOrder = catEntry?.first ?: Int.MAX_VALUE,
        )
    }.sortedWith(
        compareBy<ClusterSpeciesGroup> { it.taxonomyOrder }
            .thenByDescending { it.observationsCount }
            .thenBy { it.ruName }
    )
}

/**
 * Determines the initial detail level when opening a cluster bottom sheet:
 * - 1 unique species -> skip SpeciesList and go straight to SpeciesObservations(skippedSpeciesList = true).
 * - >1 unique species -> show SpeciesList.
 */
internal fun initialClusterSheetLevel(groups: List<ClusterSpeciesGroup>): ClusterSheetLevel =
    if (groups.size == 1) {
        val only = groups.single()
        ClusterSheetLevel.SpeciesObservations(
            taxonCode = only.taxonCode,
            ruName = only.ruName,
            latName = only.latName,
            skippedSpeciesList = true,
        )
    } else {
        ClusterSheetLevel.SpeciesList
    }

/**
 * Computes the back navigation step inside a cluster sheet.
 * Returns null when the sheet should close and return to the map.
 */
internal fun navigateClusterSheetBack(current: ClusterSheetLevel): ClusterSheetLevel? = when (current) {
    ClusterSheetLevel.SpeciesList -> null
    ClusterSheetLevel.AllObservations -> ClusterSheetLevel.SpeciesList
    is ClusterSheetLevel.SpeciesObservations ->
        if (current.skippedSpeciesList) null else ClusterSheetLevel.SpeciesList
}

internal fun formatSpeciesCountRussian(n: Int): String {
    val mod100 = n % 100
    val mod10 = n % 10
    val word = when {
        mod100 in 11..14 -> "видов"
        mod10 == 1 -> "вид"
        mod10 in 2..4 -> "вида"
        else -> "видов"
    }
    return "$n $word"
}

internal fun formatObservationsCountRussian(n: Int): String {
    val mod100 = n % 100
    val mod10 = n % 10
    val word = when {
        mod100 in 11..14 -> "наблюдений"
        mod10 == 1 -> "наблюдение"
        mod10 in 2..4 -> "наблюдения"
        else -> "наблюдений"
    }
    return "$n $word"
}
