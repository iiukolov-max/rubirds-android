package ru.rubirds.app.voice

import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.util.TextNormalize

/**
 * Mandatory regression suite for the RU-BIRDS voice input audit (Section 16).
 * Verifies exact species/count parsing AND strict safety against erroneous auto-add
 * on ambiguous, out-of-range, negative, or conflicting utterances.
 */
class VoiceAuditRegressionTest {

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
        sp("002", "Синица хохлатая"),
        sp("003", "Дятел большой пёстрый"),
        sp("004", "Крачка чёрная"),
        sp("005", "Поползень"),
        sp("006", "Снегирь"),
        sp("007", "Свиристель"),
        sp("008", "Грач"),
        sp("009", "Галка"),
        sp("010", "Сорока"),
        sp("011", "Пеночка-весничка"),
        sp("012", "Пеночка-теньковка"),
        sp("013", "Кулик-сорока"),
        sp("014", "Утка-мандаринка"),
        sp("015", "Желна"),
        sp("016", "Цапля большая белая"),
    )

    private val index = VoiceDictionaryIndex(
        species = catalog,
        aliasesByCanonical = mapOf(
            "большая синица" to listOf("большак"),
            "желна" to listOf("черный дятел"),
            "пеночка весничка" to listOf("весничка"),
        ),
    )
    private val parser = VoiceObservationParser(index)

    private fun canAutoAdd(item: VoiceParsedItem): Boolean = item.isReadyToSave()

    @Test
    fun parsesUnambiguousSingleAndMultiSpeciesPhrases() {
        val singleChecks = listOf(
            "большая синица одна" to ("001" to 1),
            "одна большая синица" to ("001" to 1),
            "синица большая пять" to ("001" to 5),
            "три большие синицы" to ("001" to 3),
            "два больших пёстрых дятла" to ("003" to 2),
            "пять чёрных крачек" to ("004" to 5),
            "грач сорок" to ("008" to 40),
        )
        for ((phrase, expected) in singleChecks) {
            val report = parser.parse(phrase)
            assertEquals("Expected 1 item for '$phrase', got ${report.items}", 1, report.items.size)
            val item = report.items[0]
            assertEquals("Wrong species for '$phrase'", expected.first, item.matchedTaxon?.code)
            assertEquals("Wrong count for '$phrase'", expected.second, item.count.value)
            assertTrue("Should be safe to auto-add '$phrase': $item", canAutoAdd(item))
        }

        val multi1 = parser.parse("большая синица три поползень один снегирь пять")
        assertEquals(
            listOf("001" to 3, "005" to 1, "006" to 5),
            multi1.items.map { it.matchedTaxon?.code to it.count.value },
        )

        val multi2 = parser.parse("грач один галка две")
        assertEquals(
            listOf("008" to 1, "009" to 2),
            multi2.items.map { it.matchedTaxon?.code to it.count.value },
        )

        val multi3 = parser.parse("грач и галка")
        assertEquals(2, multi3.items.size)
        assertTrue(
            "Both species without count should default explicitly to DEFAULT_ONE = 1 and be ready",
            multi3.items.all { it.count.kind == VoiceCountKind.DEFAULT_ONE && it.count.value == 1 && canAutoAdd(it) },
        )
    }

    @Test
    fun preventsMagpieFromTurningIntoRook41() {
        val report = parser.parse("грач сорока одна")
        // Must NEVER produce Грач 41!
        assertFalse(
            "Critical bug: 'грач сорока одна' must NOT parse as Грач 41: ${report.items}",
            report.items.any { it.matchedTaxon?.code == "008" && it.count.value == 41 },
        )
        assertEquals(
            "Expected two species (Грач + Сорока ×1), got ${report.items}",
            2,
            report.items.size,
        )
        assertEquals("008", report.items[0].candidates.firstOrNull()?.taxon?.code)
        assertEquals("010", report.items[1].matchedTaxon?.code)
        assertEquals(1, report.items[1].count.value)
    }

    @Test
    fun bindsInlineRangesStrictlyToTheirOwnSpecies() {
        val r1 = parser.parse("грач 10-15, галка 2")
        assertEquals(2, r1.items.size)
        assertEquals(VoiceCountKind.RANGE, r1.items[0].count.kind)
        assertEquals(10, r1.items[0].count.min)
        assertEquals(15, r1.items[0].count.max)
        assertFalse("Range must NOT auto-add", canAutoAdd(r1.items[0]))
        assertEquals("009", r1.items[1].matchedTaxon?.code)
        assertEquals(2, r1.items[1].count.value)
        assertTrue("Exact галка 2 should auto-add", canAutoAdd(r1.items[1]))

        val r2 = parser.parse("грач 10-15 галка 2")
        assertEquals(2, r2.items.size)
        assertEquals(VoiceCountKind.RANGE, r2.items[0].count.kind)
        assertEquals(10, r2.items[0].count.min)
        assertEquals(15, r2.items[0].count.max)
        assertEquals("009", r2.items[1].matchedTaxon?.code)
        assertEquals(2, r2.items[1].count.value)

        val r3 = parser.parse("от десяти до пятнадцати грачей")
        assertEquals(1, r3.items.size)
        assertEquals(VoiceCountKind.RANGE, r3.items[0].count.kind)
        assertEquals(10, r3.items[0].count.min)
        assertEquals(15, r3.items[0].count.max)
        assertFalse(canAutoAdd(r3.items[0]))
    }

    @Test
    fun rejectsNegativeOverflowConflictingAndUnknownCountsFromAutoAdd() {
        val negative = parser.parse("грач -5").items.first()
        assertEquals(VoiceCountKind.INVALID, negative.count.kind)
        assertNull("Negative number must NEVER become positive 5", negative.count.value)
        assertFalse(canAutoAdd(negative))

        val overflow = parser.parse("грач 100001").items.first()
        assertEquals(VoiceCountKind.INVALID, overflow.count.kind)
        assertNull(overflow.count.value)
        assertFalse(canAutoAdd(overflow))

        val conflicting = parser.parse("грач два три").items.first()
        assertEquals(VoiceCountKind.INVALID, conflicting.count.kind)
        assertNull(conflicting.count.value)
        assertFalse(canAutoAdd(conflicting))

        val many = parser.parse("много снегирей").items.first()
        assertEquals(VoiceCountKind.UNKNOWN, many.count.kind)
        assertNull(many.count.value)
        assertFalse(canAutoAdd(many))

        val several = parser.parse("несколько свиристелей").items.first()
        assertEquals(VoiceCountKind.UNKNOWN, several.count.kind)
        assertNull(several.count.value)
        assertFalse(canAutoAdd(several))
    }

    @Test
    fun marksAmbiguousGenusNamesAsNotSafeForAutoAdd() {
        for (phrase in listOf("пеночка", "синица")) {
            val report = parser.parse(phrase)
            assertEquals("Expected 1 ambiguous item for '$phrase'", 1, report.items.size)
            val item = report.items[0]
            assertTrue("'$phrase' must be marked ambiguous", item.isAmbiguous)
            assertNull("'$phrase' must NOT have auto-selected matchedTaxon", item.matchedTaxon)
            assertFalse("'$phrase' must NOT auto-add", canAutoAdd(item))
            assertTrue("'$phrase' must offer candidates", item.candidates.size >= 2)
        }
    }

    @Test
    fun supportsTwoNounCompoundNamesMorphology() {
        val ku = VoiceDictionaryIndex.generateForms("кулик сорока")
        assertTrue("Expected compound plural/genitive for кулик-сорока: $ku", ku.any { it.contains("кулика") || it.contains("куликов") })
        val ma = VoiceDictionaryIndex.generateForms("утка мандаринка")
        assertTrue("Expected compound forms for утка-мандаринка: $ma", ma.any { it.contains("уток") && it.contains("мандаринок") })
        val zh = VoiceDictionaryIndex.generateForms("желна")
        assertTrue("Expected genPl желн: $zh", "желн" in zh)
        assertTrue("Expected accSg желну: $zh", "желну" in zh)
    }
}
