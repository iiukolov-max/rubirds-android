package ru.rubirds.app.ui.components

import androidx.compose.ui.graphics.Color
import ru.rubirds.app.data.local.BreedingCriterionEntity
import ru.rubirds.app.ui.theme.BirdBrand

internal enum class BreedingCategory(
    val code: String,
    val shortTitle: String,
    val fullTitle: String,
    val accentColor: Color,
    val order: Int,
) {
    NON_BREEDING("M", "M · Негнездовые", "M · Негнездовые статусы", Color(0xFF455A64), 0),
    POSSIBLE("A", "A · Возможное", "A · Возможное гнездование", Color(0xFFB7791F), 1),
    PROBABLE("B", "B · Вероятное", "B · Вероятное гнездование", Color(0xFFD97706), 2),
    CONFIRMED("C", "C · Подтверждённое", "C · Подтверждённое гнездование", BirdBrand.ActionGreen, 3),
    OTHER("", "Прочие", "Прочие статусы", Color(0xFF607D8B), 4),
}

internal data class BreedingCriterionGroup(
    val category: BreedingCategory,
    val items: List<BreedingCriterionEntity>,
)

internal fun breedingCategoryOf(item: BreedingCriterionEntity): BreedingCategory {
    val crit = item.criterionCode.trim().uppercase()
    if (crit.startsWith("A") || crit.startsWith("А")) return BreedingCategory.POSSIBLE
    if (crit.startsWith("B") || crit.startsWith("В")) return BreedingCategory.PROBABLE
    if (crit.startsWith("C") || crit.startsWith("С")) return BreedingCategory.CONFIRMED
    if (crit.startsWith("M") || crit.startsWith("М")) return BreedingCategory.NON_BREEDING

    val parent = item.parentCode.filterNot { it.isWhitespace() }.trimStart('0')
    when (parent) {
        "1" -> return BreedingCategory.POSSIBLE
        "2" -> return BreedingCategory.PROBABLE
        "3" -> return BreedingCategory.CONFIRMED
        "26" -> return BreedingCategory.NON_BREEDING
    }

    val low = item.name.lowercase()
    if ("зимующ" in low || "пролетн" in low || "пролётн" in low) return BreedingCategory.NON_BREEDING
    return BreedingCategory.OTHER
}

internal fun breedingBadgeText(item: BreedingCriterionEntity): String {
    val crit = item.criterionCode.trim()
    if (crit.isNotEmpty()) return crit
    val cat = breedingCategoryOf(item)
    return cat.code.ifBlank { "•" }
}

private fun criterionSortKey(item: BreedingCriterionEntity): Int =
    item.code.filter { it.isDigit() }.toIntOrNull() ?: Int.MAX_VALUE

internal fun groupBreedingCriteria(criteria: List<BreedingCriterionEntity>): List<BreedingCriterionGroup> {
    val leaves = criteria.filter { !it.isFolder }
    return leaves
        .groupBy { breedingCategoryOf(it) }
        .entries
        .sortedBy { it.key.order }
        .map { (cat, list) ->
            BreedingCriterionGroup(
                category = cat,
                items = list.sortedWith(
                    compareBy<BreedingCriterionEntity> { criterionSortKey(it) }
                        .thenBy { it.criterionCode }
                        .thenBy { it.name }
                ),
            )
        }
}
