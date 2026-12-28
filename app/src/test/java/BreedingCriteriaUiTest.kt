import org.junit.Assert.assertEquals
import org.junit.Test
import ru.rubirds.app.data.local.BreedingCriterionEntity
import ru.rubirds.app.ui.components.BreedingCategory
import ru.rubirds.app.ui.components.groupBreedingCriteria

class BreedingCriteriaUiTest {

    @Test
    fun groupsAndSortsCriteriaInErgonomicOrder() {
        val raw = listOf(
            BreedingCriterionEntity("118", "3", false, "C12", "Найдено гнездо с кладкой", ""),
            BreedingCriterionEntity("23", "26", false, "", "Зимующий", ""),
            BreedingCriterionEntity("104", "1", false, "A1", "Вид в гнездовой период", ""),
            BreedingCriterionEntity("22", "26", false, "", "Пролетный", ""),
            BreedingCriterionEntity("106", "2", false, "B3", "Пара в гнездовое время", ""),
            BreedingCriterionEntity("1", "", true, "", "A. Возможное гнездование", ""),
        )
        val groups = groupBreedingCriteria(raw)
        assertEquals(
            listOf(
                BreedingCategory.NON_BREEDING,
                BreedingCategory.POSSIBLE,
                BreedingCategory.PROBABLE,
                BreedingCategory.CONFIRMED,
            ),
            groups.map { it.category },
        )
        assertEquals(listOf("22", "23"), groups[0].items.map { it.code })
        assertEquals(listOf("104"), groups[1].items.map { it.code })
        assertEquals(listOf("106"), groups[2].items.map { it.code })
        assertEquals(listOf("118"), groups[3].items.map { it.code })
    }
}
