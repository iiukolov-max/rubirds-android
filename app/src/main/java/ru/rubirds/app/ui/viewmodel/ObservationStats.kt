package ru.rubirds.app.ui.viewmodel

import ru.rubirds.app.data.local.ObservationEntity
import ru.rubirds.app.data.local.TaxonEntity

internal val LocalIntroduced = androidx.compose.runtime.compositionLocalOf<Map<String, Set<String>>> { emptyMap() }

@androidx.compose.runtime.Composable
internal fun excludedFor(region: String?) =
    LocalHybridKeys.current + LocalIntroduced.current[speciesKey(region.orEmpty())].orEmpty()

internal val LocalHybridKeys = androidx.compose.runtime.compositionLocalOf<Set<String>> { emptySet() }

internal fun isExcludedTaxonCode(code: String, excluded: Set<String>): Boolean {
    val key = speciesKey(code)
    return key.isNotEmpty() && key in excluded
}

internal fun List<TaxonEntity>.excludingTaxonKeys(excluded: Set<String>): List<TaxonEntity> =
    if (excluded.isEmpty()) this else filterNot { isExcludedTaxonCode(it.code, excluded) }

// MobileAPI keeps a free-text name in ruName and sends no catalog code.
internal fun List<ObservationEntity>.recordedSpeciesCount(excluded: Set<String> = emptySet()) =
    asSequence().map { speciesKey(it.taxonCode) }.filter { it.isNotEmpty() && it !in excluded }.distinct().count()

internal fun List<ObservationEntity>.recordedIndividualCount(excluded: Set<String> = emptySet()) =
    sumOf { if (speciesKey(it.taxonCode).let { key -> key.isEmpty() || key in excluded }) 0 else it.count }
