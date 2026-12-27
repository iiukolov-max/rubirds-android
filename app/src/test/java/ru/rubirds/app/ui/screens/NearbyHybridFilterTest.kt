package ru.rubirds.app.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.data.remote.dto.MapClusterPointDto
import ru.rubirds.app.data.remote.dto.NearbySpeciesDto

class NearbyHybridFilterTest {

    @Test
    fun excludesHybridComplexFromNearbySpeciesListAndLiferFilter() {
        val items = listOf(
            NearbySpeciesDto(taxonCode = "999", ru = "Комплекс серебристых чаек", lat = "Larus argentatus", isLifer = true),
            NearbySpeciesDto(taxonCode = "100", ru = "Рябинник", lat = "Turdus pilaris", isLifer = true),
            NearbySpeciesDto(taxonCode = "200", ru = "Зяблик", lat = "Fringilla coelebs", isLifer = false),
        )
        val hybridKeys = setOf("999")

        val lifers = filterNearbySpeciesExcludingHybrids(items, hybridKeys, TargetGoalFilter.LIFER, selectedCode = "")
        assertEquals(listOf("100"), lifers.map { it.taxonCode })

        val all = filterNearbySpeciesExcludingHybrids(items, hybridKeys, goal = null, selectedCode = "")
        assertEquals(listOf("100", "200"), all.map { it.taxonCode })
    }

    @Test
    fun excludesHybridOnlyPointsFromNearbyMapClusters() {
        val taxons = listOf(
            TaxonEntity("999", "0", false, true, "Комплекс серебристых чаек", "Larus argentatus", "", "", "", "", 0L, null),
            TaxonEntity("100", "0", false, true, "Рябинник", "Turdus pilaris", "", "", "", "", 0L, null),
        )
        val hybridNames = buildHybridNameSet(taxons, setOf("999"))
        val points = listOf(
            MapClusterPointDto(names = listOf("Комплекс серебристых чаек"), lat = 55.75, lon = 37.61, observationsCount = 2, speciesCount = 1),
            MapClusterPointDto(names = listOf("Larus argentatus"), lat = 55.76, lon = 37.62, observationsCount = 1, speciesCount = 1),
            MapClusterPointDto(names = listOf("Рябинник", "Комплекс серебристых чаек"), lat = 55.77, lon = 37.63, observationsCount = 3, speciesCount = 2),
        )
        val filtered = filterMapPointsExcludingHybrids(points, hybridNames, selectedCode = "")
        assertEquals(1, filtered.size)
        assertEquals(listOf("Рябинник"), filtered.single().names)

        // When only hybrid points exist in lifers mode, map becomes completely empty
        val onlyHybrids = filterMapPointsExcludingHybrids(points.take(2), hybridNames, selectedCode = "")
        assertTrue(onlyHybrids.isEmpty())

        // Explicit selection of a complex/hybrid shows its observations on map and in species list
        val explicitMap = filterMapPointsExcludingHybrids(points.take(2), hybridNames, selectedCode = "999")
        assertEquals(2, explicitMap.size)
    }

    @Test
    fun showsExplicitlySelectedHybridComplexAndExcludesInAllGoalModes() {
        val items = listOf(
            NearbySpeciesDto(
                taxonCode = "999",
                ru = "Комплекс серебристых чаек",
                lat = "Larus argentatus",
                isLifer = true,
                isYearTarget = true,
                isRegionTarget = true,
            ),
            NearbySpeciesDto(
                taxonCode = "100",
                ru = "Рябинник",
                lat = "Turdus pilaris",
                isLifer = false,
                isYearTarget = true,
                isRegionTarget = true,
            ),
        )
        val hybridKeys = setOf("999")

        assertEquals(listOf("100"), filterNearbySpeciesExcludingHybrids(items, hybridKeys, TargetGoalFilter.YEAR, "").map { it.taxonCode })
        assertEquals(listOf("100"), filterNearbySpeciesExcludingHybrids(items, hybridKeys, TargetGoalFilter.REGION, "").map { it.taxonCode })
        assertTrue(filterNearbySpeciesExcludingHybrids(items, hybridKeys, TargetGoalFilter.LIFER, "").isEmpty())

        // Explicit selection of the complex returns it
        assertEquals(listOf("999"), filterNearbySpeciesExcludingHybrids(items, hybridKeys, goal = null, selectedCode = "999").map { it.taxonCode })
    }
}
