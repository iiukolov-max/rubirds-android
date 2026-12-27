package ru.rubirds.app.data.local

import ru.rubirds.app.data.remote.dto.CatalogsResponseDto

private fun key(code: String) = code.filterNot { it.isWhitespace() }.trimStart('0')

// Same two levels as ПолучитьСтрануПоРегиону and ПолучитьОбластьПоРегиону in 1C.
internal fun CatalogsResponseDto.regionalExclusions(): Map<String, Set<String>> {
    val parents = regions.associate { key(it.code) to key(it.parentCode) }
    val direct = mutableMapOf<String, MutableSet<String>>()
    for (list in checklists) for (item in list.items) {
        val code = key(item.taxonCode)
        if (item.isIntroduced && code.isNotEmpty())
            direct.getOrPut(key(list.regionCode)) { mutableSetOf() }.add(code)
    }
    val result = mutableMapOf<String, Set<String>>()
    for (region in parents.keys) {
        val chain = linkedSetOf<String>()
        var current = region
        while (current.isNotEmpty() && chain.add(current)) current = parents[current].orEmpty()
        if (current.isNotEmpty()) continue
        val excluded = chain.toList().takeLast(2).flatMap { direct[it].orEmpty() }.toSet()
        if (excluded.isNotEmpty()) result[region] = excluded
    }
    return result
}
