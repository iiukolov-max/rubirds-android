package ru.rubirds.app.voice

import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.util.TextNormalize

class VoiceHandsFreeAndCommandsTest {

    private fun sp(code: String, ru: String) = TaxonEntity(
        code = code,
        parentCode = "",
        isFolder = false,
        isSpecies = true,
        ru = ru,
        lat = "",
        ruNorm = TextNormalize.norm(ru),
        latNorm = "",
        guid = "",
        rarity = "",
        gbifKey = 0,
        thumb = null,
    )

    private val catalog = listOf(
        sp("001", "Синица большая"),
        sp("002", "Снегирь"),
        sp("003", "Сорока"),
        sp("004", "Грач"),
        sp("005", "Галка"),
        sp("006", "Пеночка-весничка"),
        sp("007", "Пеночка-теньковка"),
    )

    private val index = VoiceDictionaryIndex(
        species = catalog,
        aliasesByCanonical = mapOf(
            "большая синица" to listOf("большак"),
            "пеночка весничка" to listOf("весничка"),
        ),
    )
    private val parser = VoiceObservationParser(index)

    @Test
    fun speciesWithoutCountUsesDefaultOneAndIsReadyToSave() {
        for (phrase in listOf("большая синица", "сорока", "снегирь")) {
            val item = parser.parse(phrase).items.single()
            assertEquals(VoiceCountKind.DEFAULT_ONE, item.count.kind)
            assertEquals(1, item.count.value)
            assertFalse(item.count.needsConfirmation)
            assertTrue("DEFAULT_ONE on exact species must be ready: $item", item.isReadyToSave())
        }

        val pair = parser.parse("грач и галка")
        assertEquals(2, pair.items.size)
        assertTrue(pair.items.all { it.count.kind == VoiceCountKind.DEFAULT_ONE && it.count.value == 1 && it.isReadyToSave() })

        val mixed = parser.parse("синица большая три, снегирь")
        assertEquals(listOf("001" to 3, "002" to 1), mixed.items.map { it.matchedTaxon?.code to it.count.value })
        assertEquals(VoiceCountKind.EXACT, mixed.items[0].count.kind)
        assertEquals(VoiceCountKind.DEFAULT_ONE, mixed.items[1].count.kind)
    }

    @Test
    fun distinguishesLowerBoundUpperBoundAndInvalidCounts() {
        val lb = parser.parse("не меньше десяти грачей").items.single()
        assertEquals(VoiceCountKind.LOWER_BOUND, lb.count.kind)
        assertEquals(10, lb.count.min)
        assertFalse(lb.isReadyToSave())

        val ub = parser.parse("не больше двадцати грачей").items.single()
        assertEquals(VoiceCountKind.UPPER_BOUND, ub.count.kind)
        assertEquals(20, ub.count.max)
        assertFalse(ub.isReadyToSave())

        val minusWords = parser.parse("грач минус пять").items.single()
        assertEquals(VoiceCountKind.INVALID, minusWords.count.kind)
        assertNull(minusWords.count.value)
        assertFalse(minusWords.isReadyToSave())

        val zero = parser.parse("грач ноль").items.single()
        assertEquals(VoiceCountKind.INVALID, zero.count.kind)
        assertNull(zero.count.value)
        assertFalse(zero.isReadyToSave())
    }

    @Test
    fun separatesTaxonConfidenceFromCountReadiness() {
        val item = parser.parse("большая синица примерно двадцать").items.single()
        assertEquals("001", item.matchedTaxon?.code)
        assertEquals(VoiceConfidenceTier.HIGH, item.taxonTier)
        assertEquals(VoiceCountKind.APPROXIMATE, item.count.kind)
        assertEquals(20, item.count.value)
        assertFalse("Approximate count must NOT auto-save", item.isReadyToSave())
    }

    @Test
    fun marksExactDuplicateCanonicalNamesAsAmbiguous() {
        val dupCatalog = listOf(sp("100", "Славка редкая"), sp("101", "Славка редкая"))
        val dupParser = VoiceObservationParser(VoiceDictionaryIndex(dupCatalog))
        val item = dupParser.parse("славка редкая два").items.single()
        assertTrue(item.isAmbiguous)
        assertNull(item.matchedTaxon)
        assertFalse(item.isReadyToSave())
    }

    @Test
    fun parsesAllVoiceControlCommandsSeparatelyFromSpecies() {
        assertEquals(VoiceCommand.AddCount(2), VoiceCommandParser.parse("ещё две"))
        assertEquals(VoiceCommand.AddCount(5), VoiceCommandParser.parse("плюс пять"))
        assertEquals(VoiceCommand.AddCount(3), VoiceCommandParser.parse("добавь три"))
        assertEquals(VoiceCommand.ReplaceCount(5, null), VoiceCommandParser.parse("исправь на пять"))
        assertEquals(VoiceCommand.ReplaceCount(10, null), VoiceCommandParser.parse("замени количество на десять"))
        assertEquals(VoiceCommand.ReplaceCount(7, null), VoiceCommandParser.parse("всего семь"))
        assertEquals(VoiceCommand.ReplaceCount(3, null), VoiceCommandParser.parse("должно быть три"))
        assertEquals(VoiceCommand.ReplaceCount(5, "снегирей"), VoiceCommandParser.parse("исправь снегирей на пять"))
        assertEquals(VoiceCommand.UndoLast, VoiceCommandParser.parse("отмени последнее"))
        assertEquals(VoiceCommand.UndoLast, VoiceCommandParser.parse("убери последнее наблюдение"))
        assertEquals(VoiceCommand.RepeatLast, VoiceCommandParser.parse("повтори"))
        assertEquals(VoiceCommand.QuerySummary, VoiceCommandParser.parse("сколько видов"))
        assertEquals(VoiceCommand.QuerySpecificSpecies("снегирей"), VoiceCommandParser.parse("сколько снегирей"))
        assertEquals(VoiceCommand.Pause, VoiceCommandParser.parse("пауза"))
        assertEquals(VoiceCommand.Resume, VoiceCommandParser.parse("продолжить"))
        assertEquals(VoiceCommand.Stop, VoiceCommandParser.parse("завершить"))
        assertEquals(VoiceCommand.Stop, VoiceCommandParser.parse("остановить голосовой ввод"))
        assertNull("Bird name must NOT parse as command", VoiceCommandParser.parse("большая синица одна"))
    }
}
