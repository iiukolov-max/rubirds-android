package ru.rubirds.app.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.data.remote.dto.NearbyObservationItemDto
import ru.rubirds.app.data.remote.dto.SquareBoxDto

class ClusterInteractionTest {

    private val catalog = listOf(
        TaxonEntity("100", "0", false, true, "Большая синица", "Parus major", "", "", "", "", 0L, "/art/parus.jpg"),
        TaxonEntity("200", "0", false, true, "Обыкновенный поползень", "Sitta europaea", "", "", "", "", 0L, null),
        TaxonEntity("300", "0", false, true, "Пухляк", "Poecile montanus", "", "", "", "", 0L, null),
        TaxonEntity("999", "0", false, true, "Комплекс серебристых чаек", "Larus argentatus", "", "", "", "", 0L, null),
    )

    private fun obs(id: String, code: String, ru: String, date: String) = NearbyObservationItemDto(
        id = id,
        cardNumber = "C-$id",
        taxonCode = code,
        ru = ru,
        latName = "",
        date = date,
        lat = 55.75,
        lon = 37.62,
        distKm = 0.5,
        cardUrl = "https://www.ru-birds.ru/card$id",
    )

    @Test
    fun singleObservationOpensDirectlyWithoutZoom() {
        val dec = decideClusterTapAction(
            count = 1,
            bounds = SquareBoxDto(55.75, 55.75, 37.62, 37.62),
            currentZoom = 12.0,
        )
        assertEquals(ClusterTapActionType.OPEN_SINGLE, dec.action)
    }

    @Test
    fun wideClusterZoomsToSplitAndIncreasesZoom() {
        val dec = decideClusterTapAction(
            count = 15,
            bounds = SquareBoxDto(55.70, 55.80, 37.55, 37.65),
            currentZoom = 11.0,
            subPointCount = 4,
        )
        assertEquals(ClusterTapActionType.ZOOM_TO_SPLIT, dec.action)
        val tz = requireNotNull(dec.targetZoom)
        assertTrue(tz >= 12.5)
        assertTrue(tz <= CLUSTER_MAX_SPLIT_ZOOM)
    }

    @Test
    fun coincidentCoordinatesOpenClusterSheetImmediatelyWithoutZoom() {
        val dec = decideClusterTapAction(
            count = 12,
            bounds = SquareBoxDto(55.75000, 55.75000, 37.62000, 37.62000),
            currentZoom = 12.0,
            subPointCount = 1,
        )
        assertEquals(ClusterTapActionType.OPEN_CLUSTER_SHEET, dec.action)
        assertEquals("coincident_coordinates", dec.reason)
    }

    @Test
    fun veryCloseCoordinatesBelowServerGridOrMaxZoomOpenClusterSheetDirectly() {
        // Points ~25 m apart inside a single server grid cell
        val decServerCell = decideClusterTapAction(
            count = 5,
            bounds = SquareBoxDto(55.75000, 55.75022, 37.62000, 37.62022),
            currentZoom = 14.0,
            subPointCount = 1,
        )
        assertEquals(ClusterTapActionType.OPEN_CLUSTER_SHEET, decServerCell.action)

        // Points ~10 m apart cannot split even at maxSplitZoom = 18.0
        val decTooClose = decideClusterTapAction(
            count = 4,
            bounds = SquareBoxDto(55.75000, 55.75009, 37.62000, 37.62009),
            currentZoom = 15.0,
            subPointCount = 2,
        )
        assertEquals(ClusterTapActionType.OPEN_CLUSTER_SHEET, decTooClose.action)
    }

    @Test
    fun clusterAtMaxZoomOrUnchangedAfterPreviousZoomOpensSheet() {
        val atMax = decideClusterTapAction(
            count = 6,
            bounds = SquareBoxDto(55.750, 55.755, 37.620, 37.625),
            currentZoom = CLUSTER_MAX_SPLIT_ZOOM,
            subPointCount = 3,
        )
        assertEquals(ClusterTapActionType.OPEN_CLUSTER_SHEET, atMax.action)

        val repeated = decideClusterTapAction(
            count = 6,
            bounds = SquareBoxDto(55.750, 55.755, 37.620, 37.625),
            currentZoom = 14.0,
            subPointCount = 3,
            sameClusterAsLastZoomTap = true,
        )
        assertEquals(ClusterTapActionType.OPEN_CLUSTER_SHEET, repeated.action)
    }

    @Test
    fun speciesGroupingPreservesTaxonomyDeduplicatesAndExcludesHybrids() {
        val items = listOf(
            obs("1", "300", "Пухляк", "2026-12-25"),
            obs("2", "100", "Большая синица", "2026-12-26"),
            obs("2", "100", "Большая синица", "2026-12-26"), // duplicate id
            obs("3", "100", "Большая синица", "2026-12-24"),
            obs("4", "200", "Обыкновенный поползень", "2026-12-20"),
            obs("5", "999", "Комплекс серебристых чаек", "2026-12-26"),
        )
        val groups = buildClusterSpeciesGroups(items, catalog, hybridKeys = setOf("999"), selectedTaxonCode = "")
        // Taxonomic order from catalog: 100, 200, 300; hybrid 999 excluded
        assertEquals(listOf("100", "200", "300"), groups.map { it.taxonCode })
        assertEquals(listOf(2, 1, 1), groups.map { it.observationsCount })
        assertEquals("/art/parus.jpg", groups[0].thumb)
        assertNull(groups[1].thumb) // no photo handled safely

        // Multi-species cluster opens SpeciesList first
        assertEquals(ClusterSheetLevel.SpeciesList, initialClusterSheetLevel(groups))

        // Explicit hybrid selection includes hybrid
        val hybridGroups = buildClusterSpeciesGroups(items, catalog, hybridKeys = setOf("999"), selectedTaxonCode = "999")
        assertEquals(listOf("999"), hybridGroups.map { it.taxonCode })
    }

    @Test
    fun singleSpeciesClusterSkipsSpeciesListAndBackReturnsDirectlyToMap() {
        val items = listOf(
            obs("1", "100", "Большая синица", "2026-12-26"),
            obs("2", "100", "Большая синица", "2026-12-24"),
        )
        val groups = buildClusterSpeciesGroups(items, catalog, hybridKeys = emptySet(), selectedTaxonCode = "")
        val initial = initialClusterSheetLevel(groups)
        assertTrue(initial is ClusterSheetLevel.SpeciesObservations)
        val spLevel = initial as ClusterSheetLevel.SpeciesObservations
        assertEquals("100", spLevel.taxonCode)
        assertTrue(spLevel.skippedSpeciesList)

        // Back from skipped single-species level closes sheet directly (no phantom SpeciesList)
        assertNull(navigateClusterSheetBack(spLevel))

        // Back from non-skipped level goes to SpeciesList -> then null (map)
        val normalLevel = ClusterSheetLevel.SpeciesObservations("100", "Большая синица", "Parus major", skippedSpeciesList = false)
        assertEquals(ClusterSheetLevel.SpeciesList, navigateClusterSheetBack(normalLevel))
        assertEquals(ClusterSheetLevel.SpeciesList, navigateClusterSheetBack(ClusterSheetLevel.AllObservations))
        assertNull(navigateClusterSheetBack(ClusterSheetLevel.SpeciesList))
    }

    @Test
    fun largeClusterOf1000ObservationsGroupsAccuratelyWithoutDuplicates() {
        val large = (1..1000).map { i ->
            val code = when (i % 3) {
                0 -> "100"
                1 -> "200"
                else -> "300"
            }
            obs("id-$i", code, "Вид $code", "2026-12-${(i % 28) + 1}")
        }
        val groups = buildClusterSpeciesGroups(large, catalog, hybridKeys = emptySet(), selectedTaxonCode = "")
        assertEquals(3, groups.size)
        assertEquals(1000, groups.sumOf { it.observationsCount })
    }

    @Test
    fun sheetHeightStepsAndRussianCountersWorkCorrectly() {
        assertEquals(SheetHeightState.HALF, stepSheetHeightUp(SheetHeightState.COLLAPSED))
        assertEquals(SheetHeightState.EXPANDED, stepSheetHeightUp(SheetHeightState.HALF))
        assertEquals(SheetHeightState.HALF, stepSheetHeightDown(SheetHeightState.EXPANDED))
        assertEquals(SheetHeightState.COLLAPSED, stepSheetHeightDown(SheetHeightState.HALF))

        assertEquals("1 вид", formatSpeciesCountRussian(1))
        assertEquals("2 вида", formatSpeciesCountRussian(2))
        assertEquals("5 видов", formatSpeciesCountRussian(5))
        assertEquals("11 видов", formatSpeciesCountRussian(11))

        assertEquals("1 наблюдение", formatObservationsCountRussian(1))
        assertEquals("4 наблюдения", formatObservationsCountRussian(4))
        assertEquals("12 наблюдений", formatObservationsCountRussian(12))
    }

    @Test
    fun speciesGroupKeysStayUniqueForBlankCodesAndCaseVariants() {
        val items = listOf(
            obs("1", "", "Большая синица", "2026-12-26"),
            obs("2", "", "  большая синица ", "2026-12-25"),
            obs("3", "00100", "Большая синица", "2026-12-24"),
            obs("4", "100", "Большая синица", "2026-12-23"),
        )
        val groups = buildClusterSpeciesGroups(items, catalog, hybridKeys = emptySet(), selectedTaxonCode = "")
        val keys = groups.map { ru.rubirds.app.ui.viewmodel.speciesKey(it.taxonCode).ifEmpty { it.ruName.trim().lowercase() } }
        assertEquals(keys.size, keys.toSet().size)
        // "00100" and "100" merge into one group with 2 observations; blank-code variants merge into one group
        assertEquals(2, groups.size)
        assertEquals(4, groups.sumOf { it.observationsCount })
    }
}
