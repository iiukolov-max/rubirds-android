package ru.rubirds.app.location

import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock

data class LocationCandidate(
    val provider: String,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    val ageMs: Long,
)

object LocationFixSelector {

    const val PRECISE_ACCURACY_M = 35f
    const val PRECISE_MAX_AGE_MS = 30_000L

    fun isPrecise(c: LocationCandidate): Boolean =
        c.ageMs in 0L..PRECISE_MAX_AGE_MS && c.accuracyM in 0f..PRECISE_ACCURACY_M

    fun isAcceptable(c: LocationCandidate, maxAgeMs: Long, maxAccuracyM: Float): Boolean =
        c.ageMs in 0L..maxAgeMs && c.accuracyM in 0f..maxAccuracyM

    /**
     * Picks the best available location across ALL providers (Fused, GPS, Network, Passive)
     * instead of stopping at a stale GPS fix:
     * 1) Fresh & precise (<=30s, <=35m) — most accurate first
     * 2) Fresh (<=60s) — most accurate first
     * 3) Any acceptable fix within [maxAgeMs]/[maxAccuracyM] — freshest, then most accurate
     */
    fun pickBest(
        candidates: List<LocationCandidate>,
        maxAgeMs: Long,
        maxAccuracyM: Float,
    ): LocationCandidate? {
        val valid = candidates.filter { isAcceptable(it, maxAgeMs, maxAccuracyM) }
        if (valid.isEmpty()) return null

        val precise = valid.filter { isPrecise(it) }
        if (precise.isNotEmpty()) {
            return precise.minWith(compareBy<LocationCandidate> { it.accuracyM }.thenBy { it.ageMs })
        }

        val fresh = valid.filter { it.ageMs <= 60_000L }
        if (fresh.isNotEmpty()) {
            return fresh.minWith(compareBy<LocationCandidate> { it.accuracyM }.thenBy { it.ageMs })
        }

        return valid.minWith(compareBy<LocationCandidate> { it.ageMs / 10_000L }.thenBy { it.accuracyM })
    }

    /**
     * Progressive refinement: decides whether [incoming] improves upon [current].
     */
    fun shouldReplace(current: LocationCandidate?, incoming: LocationCandidate): Boolean {
        if (current == null) return true
        val curGps = current.provider == LocationManager.GPS_PROVIDER
        val incGps = incoming.provider == LocationManager.GPS_PROVIDER
        if (incGps && !curGps && incoming.accuracyM <= current.accuracyM + 15f) return true
        if (incoming.accuracyM + 5f < current.accuracyM) return true
        if (curGps == incGps && incoming.ageMs + 5_000L < current.ageMs && incoming.accuracyM <= current.accuracyM + 10f) {
            return true
        }
        return false
    }

    fun activeProviders(lm: LocationManager): List<String> {
        val ordered = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ordered += LocationManager.FUSED_PROVIDER
        }
        ordered += LocationManager.NETWORK_PROVIDER
        ordered += LocationManager.GPS_PROVIDER
        return ordered.distinct().filter { p ->
            runCatching { lm.isProviderEnabled(p) }.getOrDefault(false)
        }
    }

    fun lastKnownProviders(lm: LocationManager): List<String> {
        val ordered = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ordered += LocationManager.FUSED_PROVIDER
        }
        ordered += LocationManager.GPS_PROVIDER
        ordered += LocationManager.NETWORK_PROVIDER
        ordered += LocationManager.PASSIVE_PROVIDER
        return ordered.distinct().filter { p ->
            runCatching { lm.allProviders.contains(p) }.getOrDefault(false)
        }
    }

    fun toCandidate(loc: Location, nowElapsedNs: Long = SystemClock.elapsedRealtimeNanos()): LocationCandidate {
        val ageMs = ((nowElapsedNs - loc.elapsedRealtimeNanos) / 1_000_000L).coerceAtLeast(0L)
        val acc = if (loc.hasAccuracy() && loc.accuracy > 0f) loc.accuracy else 50f
        return LocationCandidate(
            provider = loc.provider ?: "unknown",
            lat = loc.latitude,
            lon = loc.longitude,
            accuracyM = acc,
            ageMs = ageMs,
        )
    }

    fun providerLabel(provider: String?): String = when (provider) {
        LocationManager.GPS_PROVIDER -> "GPS"
        LocationManager.NETWORK_PROVIDER -> "Сеть"
        "fused" -> "Сеть/GPS"
        else -> "Гео"
    }
}
