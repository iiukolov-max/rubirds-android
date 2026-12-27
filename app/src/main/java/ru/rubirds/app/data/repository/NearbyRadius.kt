package ru.rubirds.app.data.repository

import ru.rubirds.app.data.remote.dto.NearbyDataDto
import ru.rubirds.app.util.GeoUtils

internal fun NearbyDataDto.inSearchRadius(lat: Double, lon: Double, radiusKm: Int) =
    copy(hotspots = hotspots.filter { spot ->
        GeoUtils.haversineKm(lat, lon, spot.lat, spot.lon) <= radiusKm
    })
