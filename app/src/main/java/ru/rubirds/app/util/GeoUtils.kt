package ru.rubirds.app.util

import java.util.Locale
import kotlin.math.*

data class LatLon(val lat: Double, val lon: Double)

/**
 * Unified GPS resolution result used across list rendering, observation editor,
 * map picker, point copying, and repository validation (4.0.51 Stage 3).
 */
sealed class GpsParseResult {
    object Empty : GpsParseResult()
    data class Valid(val lat: Double, val lon: Double) : GpsParseResult() {
        fun toLatLon(): LatLon = LatLon(lat, lon)
    }
    data class Unrecognized(val raw: String) : GpsParseResult()
    object AccessRestricted : GpsParseResult()
}

object GeoUtils {
    private const val EARTH_RADIUS_KM = 6371.0

    fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r1 = Math.toRadians(lat1)
        val r2 = Math.toRadians(lat2)
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) + cos(r1) * cos(r2) * sin(dLon / 2).pow(2)
        return 2.0 * EARTH_RADIUS_KM * asin(sqrt(min(1.0, max(0.0, a))))
    }

    fun formatGps(lat: Double, lon: Double): String =
        String.format(Locale.US, "%.6f, %.6f", lat, lon)

    private val DMS_PART_REGEX = Regex(
        """^\s*(\d{1,3})\s*°(?:\s*(\d{1,2})\s*'(?:\s*(\d{1,2}(?:[.,]\d+)?)\s*"?)?)?\s*([NSEW])\s*$""",
        RegexOption.IGNORE_CASE,
    )

    private fun parseDmsComponent(part: String, maxDeg: Int, posHemi: Char, negHemi: Char): Double? {
        val m = DMS_PART_REGEX.matchEntire(part.trim()) ?: return null
        val deg = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
        val sec = m.groupValues[3].takeIf { it.isNotEmpty() }?.replace(',', '.')?.toDoubleOrNull() ?: 0.0
        val hemi = m.groupValues[4].uppercase().firstOrNull() ?: return null
        if (hemi != posHemi && hemi != negHemi) return null
        if (deg !in 0..maxDeg || min !in 0..59 || !sec.isFinite() || sec < 0.0 || sec >= 60.0) return null
        if (deg == maxDeg && (min > 0 || sec > 0.0)) return null
        val value = deg + min / 60.0 + sec / 3600.0
        return if (hemi == negHemi) -value else value
    }

    private fun normalizeGpsForParsing(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                '\u00A0', '\u202F', '\u2007', '\u2009', '\u2002', '\u2003', '\u2004', '\u2005', '\u2006', '\u2008', '\u200A', '\t' -> sb.append(' ')
                '\u00BA', '\u02DA' -> sb.append('°')
                '\u2033', '\u02BA', '\u201C', '\u201D', '\u00AB', '\u00BB' -> sb.append('"')
                '\u2032', '\u02B9', '\u2018', '\u2019', '`', '\u00B4' -> sb.append('\'')
                else -> sb.append(ch)
            }
        }
        return sb.toString().replace("''", "\"").trim()
    }

    /**
     * Unified GPS resolver (4.0.51 Stage 3 + BUG-33):
     * - Distinguishes Empty vs Valid(lat, lon) vs Unrecognized(raw) vs AccessRestricted.
     * - Normalizes Unicode primes/quotes/degree/NBSP variants before parsing without mutating stored raw text.
     * - Handles decimal comma components separated by ';' or whitespace ("56,123456; 38,654321", "56,123456 38,654321"),
     *   standard decimal dot with ',', ';', or whitespace, and strict DMS ("55°45'20.88\"N 37°37'2.28\"E").
     * - Allows zero on a single axis ("0, 37.5", "-45.25, 0") while rejecting (0, 0).
     */
    fun resolveGps(raw: String?, accessRestricted: Boolean = false): GpsParseResult {
        if (accessRestricted) return GpsParseResult.AccessRestricted
        if (raw.isNullOrBlank()) return GpsParseResult.Empty
        val trimmed = raw.trim()
        val normalized = normalizeGpsForParsing(trimmed)
        if (normalized.isBlank()) return GpsParseResult.Empty

        if (normalized.contains('°')) {
            val upper = normalized.uppercase(Locale.US)
            val hasN = upper.contains('N')
            val hasS = upper.contains('S')
            val hasE = upper.contains('E')
            val hasW = upper.contains('W')
            if ((hasN && hasS) || (hasE && hasW)) {
                return GpsParseResult.Unrecognized(trimmed)
            }
            val latEnd = maxOf(upper.indexOf('N'), upper.indexOf('S'))
            val lonEnd = maxOf(upper.indexOf('E'), upper.indexOf('W'))
            if (latEnd <= 0 || lonEnd <= latEnd || lonEnd != upper.lastIndex) {
                return GpsParseResult.Unrecognized(trimmed)
            }
            val latStr = upper.substring(0, latEnd + 1)
            val lonStr = upper.substring(latEnd + 1, lonEnd + 1).trimStart(',', ';', ' ')
            val lat = parseDmsComponent(latStr, 90, 'N', 'S') ?: return GpsParseResult.Unrecognized(trimmed)
            val lon = parseDmsComponent(lonStr, 180, 'E', 'W') ?: return GpsParseResult.Unrecognized(trimmed)
            if (lat == 0.0 && lon == 0.0) return GpsParseResult.Unrecognized(trimmed)
            return GpsParseResult.Valid(lat, lon)
        }

        // Unambiguously split into 2 numeric components before normalizing decimal commas
        val parts: List<String>? = when {
            normalized.contains(';') -> {
                val p = normalized.split(';').map { it.trim() }
                if (p.size == 2 && p.all { it.isNotEmpty() }) p else null
            }
            normalized.count { it == ',' } == 1 && !normalized.contains(Regex("\\s+[^,]+\\s+")) -> {
                val p = normalized.split(',').map { it.trim() }
                if (p.size == 2 && p.all { it.isNotEmpty() }) p else null
            }
            else -> {
                val p = normalized.split(Regex("\\s+")).filter { it.isNotBlank() }
                if (p.size == 2) p else null
            }
        }
        if (parts == null) return GpsParseResult.Unrecognized(trimmed)

        val p0 = parts[0].replace(',', '.')
        val p1 = parts[1].replace(',', '.')
        // Reject multiple dots inside a single component (e.g. "56.12.34")
        if (p0.count { it == '.' } > 1 || p1.count { it == '.' } > 1) {
            return GpsParseResult.Unrecognized(trimmed)
        }
        val lat = p0.toDoubleOrNull() ?: return GpsParseResult.Unrecognized(trimmed)
        val lon = p1.toDoubleOrNull() ?: return GpsParseResult.Unrecognized(trimmed)
        if (!lat.isFinite() || !lon.isFinite()) return GpsParseResult.Unrecognized(trimmed)
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return GpsParseResult.Unrecognized(trimmed)
        if (lat == 0.0 && lon == 0.0) return GpsParseResult.Unrecognized(trimmed)
        return GpsParseResult.Valid(lat, lon)
    }

    fun parseGps(raw: String?): LatLon? =
        (resolveGps(raw) as? GpsParseResult.Valid)?.toLatLon()

    fun computeRouteLengthKm(points: List<LatLon>): Double {
        if (points.size < 2) return 0.0
        var sum = 0.0
        for (i in 1 until points.size) {
            sum += haversineKm(points[i - 1].lat, points[i - 1].lon, points[i].lat, points[i].lon)
        }
        return (sum * 1000.0).roundToInt() / 1000.0
    }

    /**
     * Filters out stationary jitter and impossible GPS jumps ("teleports").
     */
    fun shouldAcceptTrackPoint(
        prev: LatLon?,
        prevTimestampMs: Long?,
        newLat: Double,
        newLon: Double,
        newTimestampMs: Long,
        accuracyMeters: Float,
    ): Boolean {
        if (newLat == 0.0 && newLon == 0.0) return false
        if (accuracyMeters > 45f) return false
        if (prev == null || prevTimestampMs == null) return true
        val distMeters = haversineKm(prev.lat, prev.lon, newLat, newLon) * 1000.0
        if (distMeters < max(8.0, accuracyMeters * 0.6)) return false
        val dtSec = max(1.0, (newTimestampMs - prevTimestampMs) / 1000.0)
        val speedMps = distMeters / dtSec
        // Ignore impossible > 65 m/s (~234 km/h) GPS spikes while still allowing car counts
        return speedMps <= 65.0
    }
}
