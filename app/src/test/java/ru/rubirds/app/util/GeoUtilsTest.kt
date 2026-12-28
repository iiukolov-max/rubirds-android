package ru.rubirds.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoUtilsTest {

    @Test
    fun parsesEquivalentDecimalFormatsToSamePoint() {
        val inputs = listOf(
            "56.123456, 38.654321",
            "56.123456;38.654321",
            "56.123456 38.654321",
            "56,123456; 38,654321",
            "56,123456 38,654321",
        )
        for (raw in inputs) {
            val res = GeoUtils.resolveGps(raw)
            assertTrue("Expected Valid for '$raw', got $res", res is GpsParseResult.Valid)
            val v = res as GpsParseResult.Valid
            assertEquals("lat for $raw", 56.123456, v.lat, 1e-6)
            assertEquals("lon for $raw", 38.654321, v.lon, 1e-6)
        }
    }

    @Test
    fun parsesDmsWithHemisphereSigns() {
        val northEast = GeoUtils.resolveGps("""55°45'20.88"N 37°37'2.28"E""") as GpsParseResult.Valid
        assertEquals(55.7558, northEast.lat, 1e-4)
        assertEquals(37.6173, northEast.lon, 1e-4)

        val southWest = GeoUtils.resolveGps("""33°30'00"S 70°40'00"W""") as GpsParseResult.Valid
        assertEquals(-33.5, southWest.lat, 1e-6)
        assertEquals(-70.666667, southWest.lon, 1e-5)
    }

    @Test
    fun allowsZeroOnSingleAxis() {
        val eq = GeoUtils.resolveGps("0, 37.5") as GpsParseResult.Valid
        assertEquals(0.0, eq.lat, 1e-6)
        assertEquals(37.5, eq.lon, 1e-6)

        val prime = GeoUtils.resolveGps("-45.25, 0") as GpsParseResult.Valid
        assertEquals(-45.25, prime.lat, 1e-6)
        assertEquals(0.0, prime.lon, 1e-6)
    }

    @Test
    fun distinguishesEmptyUnrecognizedAndAccessRestricted() {
        assertEquals(GpsParseResult.Empty, GeoUtils.resolveGps(""))
        assertEquals(GpsParseResult.Empty, GeoUtils.resolveGps("   "))
        assertEquals(GpsParseResult.Empty, GeoUtils.resolveGps(null))

        assertEquals(GpsParseResult.AccessRestricted, GeoUtils.resolveGps("56.123456, 38.654321", accessRestricted = true))

        val bad = listOf("0,0", "0, 0", "91, 40", "55, 181", "56,12,34,56", "лес у реки", "55°70'00\"N 37°10'00\"E")
        for (raw in bad) {
            val res = GeoUtils.resolveGps(raw)
            assertTrue("Expected Unrecognized for '$raw', got $res", res is GpsParseResult.Unrecognized)
            assertEquals(raw.trim(), (res as GpsParseResult.Unrecognized).raw)
        }
    }

    @Test
    fun bug33_parsesRealCardDmsAndUnicodeVariants() {
        val variants = listOf(
            // Exact ASCII string from BUG-33 report
            """56°54'2.17"N 39°16'21.4"E""",
            // Unicode PRIME (U+2032) & DOUBLE PRIME (U+2033)
            "56°54\u20322.17\u2033N 39°16\u203221.4\u2033E",
            // Typographic single/double quotes (U+2019 / U+201D) + NBSP (U+00A0)
            "56°54\u20192.17\u201DN\u00A039°16\u201921.4\u201DE",
            // Double apostrophe '' for seconds (used in 1C ServisKart)
            "56°54'2.17''N 39°16'21.4''E",
            // Masculine ordinal degree º (U+00BA) + narrow NBSP (U+202F) + comma separator
            "56\u00BA54\u20322,17\u2033N,\u202F39\u00BA16\u203221,4\u2033E",
            // Guillemets / left-right quotes
            "56°54\u20182.17\u201CN 39°16\u201821.4\u201CE",
        )
        for (raw in variants) {
            val res = GeoUtils.resolveGps(raw)
            assertTrue("Expected Valid for '$raw', got $res", res is GpsParseResult.Valid)
            val v = res as GpsParseResult.Valid
            assertEquals("lat for $raw", 56.90060278, v.lat, 1e-6)
            assertEquals("lon for $raw", 39.27261111, v.lon, 1e-6)
        }
        // Strict guards remain intact with Unicode primes/NBSP
        assertTrue(GeoUtils.resolveGps("90°30\u2032N 39°16\u2032E") is GpsParseResult.Unrecognized)
        assertTrue(GeoUtils.resolveGps("56°54\u2032N 180°30\u2032E") is GpsParseResult.Unrecognized)
        assertTrue(GeoUtils.resolveGps("0°0\u20320\u2033N\u00A00°0\u20320\u2033E") is GpsParseResult.Unrecognized)
        assertTrue(GeoUtils.resolveGps("56°54\u20322.17\u2033N 39°16\u203221.4\u2033E extra") is GpsParseResult.Unrecognized)
        assertEquals(GpsParseResult.AccessRestricted, GeoUtils.resolveGps("56°54\u20322.17\u2033N 39°16\u203221.4\u2033E", accessRestricted = true))
    }
}
