package ru.rubirds.app.ui.components

import ru.rubirds.app.data.local.RegionEntity
import ru.rubirds.app.util.TextNormalize

private val MAJOR_CITY_KEYS = setOf("москва", "санкт петербург")

private fun normRegionTitle(name: String): String {
    val noParens = name.substringBefore("(").trim()
    return TextNormalize.norm(noParens)
        .removePrefix("г ")
        .removePrefix("город ")
        .replace(Regex("(?<!\\S)обл(?!\\S)"), "область")
        .replace(Regex("(?<!\\S)респ(?!\\S)"), "республика")
        .trim()
}

private fun stripAdminType(normTitle: String): String =
    normTitle
        .replace(Regex("(?<!\\S)(область|край|республика|автономный округ|автономная область|ао)(?!\\S)"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

internal fun regionDepth(region: RegionEntity, byCode: Map<String, RegionEntity>): Int {
    var depth = 0
    var cur = region
    val visited = mutableSetOf(cur.code)
    while (cur.parentCode.isNotBlank()) {
        val parent = byCode[cur.parentCode] ?: break
        if (!visited.add(parent.code)) break
        depth++
        cur = parent
    }
    return depth
}

internal fun rootCountryOf(region: RegionEntity, byCode: Map<String, RegionEntity>): RegionEntity {
    var cur = region
    val visited = mutableSetOf(cur.code)
    while (cur.parentCode.isNotBlank()) {
        val parent = byCode[cur.parentCode] ?: break
        if (!visited.add(parent.code)) break
        cur = parent
    }
    return cur
}

internal fun isRussia(region: RegionEntity): Boolean =
    region.regionCode.equals("RU", ignoreCase = true) || normRegionTitle(region.name) == "россия"

internal fun isMajorCityException(region: RegionEntity): Boolean =
    normRegionTitle(region.name) in MAJOR_CITY_KEYS

/**
 * R1: General list contains:
 * - All countries (depth 0)
 * - Subjects of the Russian Federation (depth 1 under Russia)
 * - Federal city exceptions (Moscow, Saint Petersburg under Russia)
 * Districts in Russia and foreign subdivisions are hidden until searched by text.
 */
internal fun isGeneralListRegion(region: RegionEntity, byCode: Map<String, RegionEntity>): Boolean {
    val depth = regionDepth(region, byCode)
    if (depth == 0) return true
    val root = rootCountryOf(region, byCode)
    if (!isRussia(root)) return false
    return depth == 1 || isMajorCityException(region)
}

/**
 * R1: Elevates a region to its canonical selectable level:
 * - Inside Russia: Moscow/SPb stay themselves; districts climb to depth-1 subject; subjects & Russia stay.
 * - Outside Russia: always climbs to the country (depth 0).
 */
internal fun elevateToRegionLevel(region: RegionEntity, byCode: Map<String, RegionEntity>): RegionEntity {
    val root = rootCountryOf(region, byCode)
    if (!isRussia(root)) return root
    if (isGeneralListRegion(region, byCode)) return region
    var cur = region
    val visited = mutableSetOf(cur.code)
    while (cur.parentCode.isNotBlank()) {
        val parent = byCode[cur.parentCode] ?: break
        if (!visited.add(parent.code)) break
        cur = parent
        if (isGeneralListRegion(cur, byCode)) return cur
    }
    return cur
}

internal fun regionHierarchySubtitle(region: RegionEntity, byCode: Map<String, RegionEntity>): String? {
    if (isGeneralListRegion(region, byCode)) return null
    val parent = byCode[region.parentCode]
    val root = rootCountryOf(region, byCode)
    return listOfNotNull(
        parent?.name?.takeIf { it.isNotBlank() && it != region.name },
        root.name.takeIf { it.isNotBlank() && it != parent?.name && it != region.name },
    ).joinToString(" · ").ifBlank { null }
}

internal fun matchRegionByAddress(
    list: List<RegionEntity>,
    country: RegionEntity,
    adminArea: String?,
    locality: String?,
): RegionEntity {
    // R1: Outside Russia, always return the country itself (even if adminArea is known).
    if (!isRussia(country)) return country

    val byCode = list.associateBy { it.code }
    val allowedInCountry = countryRegions(list, country).filter { isGeneralListRegion(it, byCode) }

    val cityKeys = listOfNotNull(locality, adminArea)
        .map { normRegionTitle(it) }
        .filter { it in MAJOR_CITY_KEYS }
    for (ck in cityKeys) {
        val city = allowedInCountry.firstOrNull { isMajorCityException(it) && normRegionTitle(it.name) == ck }
        if (city != null) return city
    }

    if (!adminArea.isNullOrBlank()) {
        val target = normRegionTitle(adminArea)
        val exact = allowedInCountry.filter {
            regionDepth(it, byCode) == 1 && normRegionTitle(it.name) == target
        }
        if (exact.size == 1) return exact.first()

        val strippedTarget = stripAdminType(target)
        if (strippedTarget.isNotBlank()) {
            val looseMatches = allowedInCountry.filter {
                regionDepth(it, byCode) == 1 && stripAdminType(normRegionTitle(it.name)) == strippedTarget
            }
            if (looseMatches.size == 1) return looseMatches.first()
        }
    }

    return country
}

internal fun computeFrequentRegionCodes(
    cardRegionCodes: List<String>,
    regions: List<RegionEntity>,
    limit: Int = 5,
): List<String> {
    if (cardRegionCodes.isEmpty() || regions.isEmpty()) return emptyList()
    val byCode = regions.associateBy { it.code }
    val counts = linkedMapOf<String, Int>()
    for (code in cardRegionCodes) {
        val reg = byCode[code] ?: continue
        val elevated = elevateToRegionLevel(reg, byCode)
        counts[elevated.code] = (counts[elevated.code] ?: 0) + 1
    }
    return counts.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { byCode[it.key]?.name.orEmpty() })
        .take(limit)
        .map { it.key }
}

/**
 * R1:
 * - Empty query: shows subjects of Russia (including Moscow & SPb) and all countries (no districts).
 * - Non-empty query: searches the entire directory by word prefixes, prioritizing general regions
 *   before districts / foreign subdivisions.
 */
internal fun filterRegionsForPicker(
    regions: List<RegionEntity>,
    country: RegionEntity?,
    worldwide: Boolean,
    query: String,
): List<RegionEntity> {
    val byCode = regions.associateBy { it.code }
    val q = TextNormalize.norm(query)
    if (q.isEmpty()) {
        return regions
            .filter { isGeneralListRegion(it, byCode) }
            .sortedWith(compareBy<RegionEntity> {
                val depth = regionDepth(it, byCode)
                when {
                    country != null && it.code == country.code -> 0
                    isMajorCityException(it) -> 1
                    depth == 1 -> 2
                    else -> 3 // other countries
                }
            }.thenBy { it.name })
    }
    return regions
        .mapNotNull { reg ->
            val sc = TextNormalize.matchScore(reg.name, "", q)
            if (sc > 0) reg to sc else null
        }
        .sortedWith(compareBy<Pair<RegionEntity, Int>> { (reg, sc) ->
            val general = isGeneralListRegion(reg, byCode)
            when {
                general && sc >= 700 -> 0
                general -> 1
                sc >= 700 -> 2
                else -> 3
            }
        }.thenByDescending { it.second }.thenBy { it.first.name })
        .map { it.first }
}

data class RegionCrossingPrompt(
    val cardLocalId: String,
    val currentRegionCode: String,
    val currentRegionName: String,
    val detectedRegionCode: String,
    val detectedRegionName: String,
    val countryCode: String,
    val countryName: String,
)

internal fun detectOblastCrossing(
    cardLocalId: String,
    cardRegionCode: String,
    detectedRegion: RegionEntity,
    country: RegionEntity,
    byCode: Map<String, RegionEntity>,
): RegionCrossingPrompt? {
    if (cardRegionCode.isBlank()) return null
    val cardReg = byCode[cardRegionCode] ?: return null
    if (regionDepth(cardReg, byCode) == 0) return null
    if (detectedRegion.code == country.code) return null
    val cardLevel = elevateToRegionLevel(cardReg, byCode)
    val detectedLevel = elevateToRegionLevel(detectedRegion, byCode)
    if (cardLevel.code == detectedLevel.code) return null
    return RegionCrossingPrompt(
        cardLocalId = cardLocalId,
        currentRegionCode = cardLevel.code,
        currentRegionName = cardLevel.name,
        detectedRegionCode = detectedLevel.code,
        detectedRegionName = detectedLevel.name,
        countryCode = country.code,
        countryName = country.name,
    )
}
