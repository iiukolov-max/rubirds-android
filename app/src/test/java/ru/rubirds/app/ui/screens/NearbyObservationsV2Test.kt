package ru.rubirds.app.ui.screens

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.remote.dto.MapClusterPointDto
import ru.rubirds.app.data.remote.dto.NearbyObservationsEnvelopeDto
import ru.rubirds.app.data.remote.dto.SquareBoxDto

class NearbyObservationsV2Test {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesNearbyObservationsEnvelopeAndPagination() {
        val raw = """
            {
              "ok": true,
              "data": {
                "total": 45,
                "offset": 0,
                "limit": 30,
                "hasMore": true,
                "items": [
                  {
                    "id": "obs-1",
                    "cardNumber": "25982",
                    "taxonCode": "00123",
                    "ru": "Дубонос",
                    "latName": "Coccothraustes coccothraustes",
                    "date": "2026-12-21",
                    "lat": 55.75123,
                    "lon": 37.61842,
                    "distKm": 1.42,
                    "cardUrl": "https://www.ru-birds.ru/explore/?card=25982"
                  }
                ]
              }
            }
        """.trimIndent()
        val env = json.decodeFromString(NearbyObservationsEnvelopeDto.serializer(), raw)
        assertTrue(env.ok)
        assertEquals(45, env.data.total)
        assertTrue(env.data.hasMore)
        assertEquals(1, env.data.items.size)
        val item = env.data.items.first()
        assertEquals("obs-1", item.id)
        assertEquals("25982", item.cardNumber)
        assertEquals("Дубонос", item.ru)
        assertEquals(1.42, item.distKm, 1e-6)
        assertTrue(item.cardUrl.endsWith("card=25982"))
    }

    @Test
    fun parsesClusterBoundsAndDetectsSeparableVsCoincident() {
        val raw = """
            {
              "names": ["Зяблик", "Синица большая"],
              "lat": 55.75,
              "lon": 37.62,
              "observationsCount": 12,
              "speciesCount": 2,
              "cardsCount": 4,
              "lastDate": "2026-12-20",
              "bounds": {"s": 55.74, "n": 55.76, "w": 37.61, "e": 37.63}
            }
        """.trimIndent()
        val pt = json.decodeFromString(MapClusterPointDto.serializer(), raw)
        assertNotNull(pt.bounds)
        assertTrue(isClusterSeparable(pt.bounds, pt.observationsCount))

        // Coincident points at exact same coordinate -> must NOT zoom
        val coincident = SquareBoxDto(s = 55.75000, n = 55.75005, w = 37.62000, e = 37.62005)
        assertFalse(isClusterSeparable(coincident, 8))

        // Single observation -> must NOT zoom
        assertFalse(isClusterSeparable(pt.bounds, 1))
        assertFalse(isClusterSeparable(null, 5))
    }
}
