package ru.rubirds.app.data.repository

import ru.rubirds.app.data.local.OfflineMapRegionEntity
import ru.rubirds.app.data.local.OfflineMapStatus
import kotlin.math.*

object OfflineRegionPresets {

    fun countTiles(south: Double, north: Double, west: Double, east: Double, minZoom: Int, maxZoom: Int): Int {
        var total = 0
        for (z in minZoom..maxZoom) {
            val n = 1 shl z
            val xMin = floor((west + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
            val xMax = floor((east + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
            val yMin = latToTileY(north, z).coerceIn(0, n - 1)
            val yMax = latToTileY(south, z).coerceIn(0, n - 1)
            total += (xMax - xMin + 1).coerceAtLeast(0) * (yMax - yMin + 1).coerceAtLeast(0)
        }
        return total
    }

    fun latToTileY(latDeg: Double, zoom: Int): Int {
        val latRad = Math.toRadians(latDeg.coerceIn(-85.0511, 85.0511))
        val n = 1 shl zoom
        return floor((1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n).toInt()
    }

    private fun preset(
        id: String,
        name: String,
        group: String,
        s: Double,
        n: Double,
        w: Double,
        e: Double,
        minZ: Int = 7,
        maxZ: Int = 13,
    ): OfflineMapRegionEntity = OfflineMapRegionEntity(
        id = id,
        name = name,
        groupName = group,
        south = s,
        north = n,
        west = w,
        east = e,
        minZoom = minZ,
        maxZoom = maxZ,
        estimatedTiles = countTiles(s, n, w, e, minZ, maxZ),
        status = OfflineMapStatus.IDLE.name,
    )

    fun all(): List<OfflineMapRegionEntity> = listOf(
        preset("moscow_city", "Москва и Новая Москва", "Центр России", 55.14, 56.03, 36.80, 37.98, 9, 14),
        preset("moscow_obl", "Московская область", "Центр России", 54.25, 56.96, 35.15, 40.25, 7, 12),
        preset("yaroslavl_obl", "Ярославская область", "Центр России", 56.50, 58.95, 37.30, 41.20, 7, 12),
        preset("vladimir_obl", "Владимирская область", "Центр России", 55.15, 56.82, 38.28, 42.98, 7, 12),
        preset("tula_obl", "Тульская область", "Центр России", 52.95, 54.85, 35.88, 38.95, 7, 12),
        preset("kaluga_obl", "Калужская область", "Центр России", 53.25, 55.35, 33.50, 37.15, 7, 12),
        preset("tver_obl", "Тверская область", "Центр России", 55.58, 58.85, 30.80, 38.30, 7, 12),
        preset("ryazan_obl", "Рязанская область", "Центр России", 53.30, 55.40, 38.55, 42.55, 7, 12),
        preset("leningrad_spb", "Санкт-Петербург и Ленобласть", "Северо-Запад", 58.40, 61.35, 27.75, 35.65, 7, 12),
        preset("kaliningrad_obl", "Калининградская область", "Северо-Запад", 54.30, 55.30, 19.60, 22.90, 8, 13),
        preset("krasnodar_sochi", "Краснодарский край и Сочи", "Юг и Кавказ", 43.38, 46.88, 36.60, 41.75, 7, 12),
        preset("crimea", "Крым", "Юг и Кавказ", 44.38, 46.22, 32.45, 36.68, 7, 12),
        preset("tatarstan", "Республика Татарстан", "Поволжье", 54.00, 56.65, 47.20, 54.30, 7, 12),
        preset("sverdlovsk_obl", "Свердловская область (основная)", "Урал и Сибирь", 56.00, 59.80, 57.50, 65.50, 7, 11),
        preset("novosibirsk_obl", "Новосибирская область", "Урал и Сибирь", 53.30, 56.90, 75.10, 85.10, 7, 11),
        preset("baikal", "Байкал и Прибайкалье", "Сибирь и ДВ", 51.30, 55.90, 103.30, 110.20, 7, 12),
        preset("primorye", "Приморский край (юг)", "Сибирь и ДВ", 42.28, 45.40, 130.35, 136.50, 7, 12),
    )
}
