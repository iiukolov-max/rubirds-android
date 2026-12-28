import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.local.ObservationEntity
import ru.rubirds.app.data.repository.findOutOfChecklistSpecies

class ChecklistValidationTest {

    private fun obs(code: String, name: String, notWild: Boolean = false) = ObservationEntity(
        localObsId = "$code-$name",
        cardLocalId = "c1",
        sortOrder = 0,
        taxonCode = code,
        ruName = name,
        latName = "",
        count = 1,
        notWild = notWild,
    )

    @Test
    fun noWarningWhenAllSpeciesInRegionAndCountry() {
        val warn = findOutOfChecklistSpecies(
            observations = listOf(obs("1 020", "Большая синица"), obs("0042", "Зяблик")),
            regionChecklistCodes = listOf("1020", "42"),
            countryChecklistCodes = listOf("1020", "42", "999"),
            regionName = "Московская область",
            countryName = "Россия",
        )
        assertTrue(warn.isEmpty)
    }

    @Test
    fun distinguishesCountryMissingFromRegionOnlyMissing() {
        val warn = findOutOfChecklistSpecies(
            observations = listOf(
                obs("1020", "Большая синица"),
                obs("999", "Степной орёл"),
                obs("7777", "Пингвин Адели"),
                obs("8888", "Волнистый попугай", notWild = true),
            ),
            regionChecklistCodes = listOf("1020"),
            countryChecklistCodes = listOf("1020", "999"),
            regionName = "Московская область",
            countryName = "Россия",
        )
        assertFalse(warn.isEmpty)
        assertEquals(listOf("Пингвин Адели"), warn.missingInCountry)
        assertEquals(listOf("Степной орёл"), warn.missingInRegionOnly)
    }

    @Test
    fun noFalsePositiveWhenBothChecklistsEmpty() {
        val warn = findOutOfChecklistSpecies(
            observations = listOf(obs("7777", "Пингвин Адели")),
            regionChecklistCodes = emptyList(),
            countryChecklistCodes = emptyList(),
            regionName = "Антарктида",
            countryName = "",
        )
        assertTrue(warn.isEmpty)
    }

    @Test
    fun introducedSpeciesInRegionOrCountryDoesNotTriggerWarning() {
        val warn = findOutOfChecklistSpecies(
            observations = listOf(
                obs("555", "Каролинская утка"),
                obs("1020", "Большая синица"),
            ),
            regionChecklistCodes = listOf("1020"),
            countryChecklistCodes = listOf("1020"),
            regionName = "Московская область",
            countryName = "Россия",
            introducedInRegionCodes = listOf("555"),
        )
        assertTrue(warn.isEmpty)
    }

    @Test
    fun speciesPresentInRegionChecklistDoesNotTriggerCountryWarning() {
        val warn = findOutOfChecklistSpecies(
            observations = listOf(obs("555", "Каролинская утка")),
            regionChecklistCodes = listOf("555", "1020"),
            countryChecklistCodes = listOf("1020"),
            regionName = "Московская область",
            countryName = "Россия",
        )
        assertTrue(warn.isEmpty)
    }
}
