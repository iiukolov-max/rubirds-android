package ru.rubirds.app.data.repository

import kotlinx.serialization.decodeFromString
import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.remote.NetworkModule
import ru.rubirds.app.data.remote.dto.*
import ru.rubirds.app.ui.viewmodel.speciesKey

class Nearby1017Test {
    @Test
    fun parsesPeriodVersionHotspotCodesAndClusterNames() {
        val nearbyRaw = """
            {
              "ok": true,
              "data": {
                "periodVersion": 1,
                "radiusKm": 30.0,
                "days": 30,
                "seasonMode": true,
                "species": [
                  {"taxonCode": "00\u00A0012", "ru": "Зяблик", "isLifer": true}
                ],
                "hotspots": [
                  {
                    "guid": "hs-1",
                    "title": "Лосиный остров",
                    "lat": 55.85,
                    "lon": 37.80,
                    "speciesCodes": ["00012"],
                    "missingRegionCount": 4
                  }
                ]
              }
            }
        """.trimIndent()
        val nearby = NetworkModule.json.decodeFromString<NearbyEnvelopeDto>(nearbyRaw)
        assertEquals(1, nearby.data.periodVersion)
        assertEquals(4, nearby.data.hotspots.single().missingRegionCount)
        val hsKeys = nearby.data.hotspots.single().speciesCodes.mapTo(hashSetOf()) { speciesKey(it) }
        assertTrue(speciesKey(nearby.data.species.single().taxonCode) in hsKeys)

        val mapRaw = """
            {
              "ok": true,
              "data": {
                "periodVersion": 1,
                "points": [
                  {"lat": 55.8, "lon": 37.7, "observationsCount": 3, "speciesCount": 2, "names": ["Зяблик", "Зарянка"]}
                ]
              }
            }
        """.trimIndent()
        val map = NetworkModule.json.decodeFromString<MapEnvelopeDto>(mapRaw)
        assertEquals(1, map.data.periodVersion)
        assertEquals(listOf("Зяблик", "Зарянка"), map.data.points.single().names)
    }
}
