package ru.rubirds.app.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.util.TextNormalize
import java.io.File

class VoiceObservationParserTest {

    private fun sp(code: String, ru: String, lat: String = "") = TaxonEntity(
        code = code,
        parentCode = "",
        isFolder = false,
        isSpecies = true,
        ru = ru,
        lat = lat,
        ruNorm = TextNormalize.norm(ru),
        latNorm = TextNormalize.norm(lat),
        guid = "",
        rarity = "",
        gbifKey = 0,
        thumb = null,
    )

    private val catalog = listOf(
        sp("001", "Большая синица", "Parus major"),
        sp("002", "Обыкновенная лазоревка", "Cyanistes caeruleus"),
        sp("003", "Пухляк", "Poecile montanus"),
        sp("004", "Черноголовая гаичка", "Poecile palustris"),
        sp("005", "Московка", "Periparus ater"),
        sp("006", "Длиннохвостая синица", "Aegithalos caudatus"),
        sp("007", "Хохлатая синица", "Lophophanes cristatus"),
        sp("008", "Желна", "Dryocopus martius"),
        sp("009", "Большой пёстрый дятел", "Dendrocopos major"),
        sp("010", "Малый пёстрый дятел", "Dryobates minor"),
        sp("011", "Средний пёстрый дятел", "Dendrocoptes medius"),
        sp("012", "Белоспинный дятел", "Dendrocopos leucotos"),
        sp("013", "Юрок", "Fringilla montifringilla"),
        sp("014", "Зяблик", "Fringilla coelebs"),
        sp("015", "Пеночка-весничка", "Phylloscopus trochilus"),
        sp("016", "Пеночка-теньковка", "Phylloscopus collybita"),
        sp("017", "Пеночка-трещотка", "Phylloscopus sibilatrix"),
        sp("018", "Желтоголовый королёк", "Regulus regulus"),
        sp("019", "Красноголовый королёк", "Regulus ignicapilla"),
        sp("020", "Большой подорлик", "Clanga clanga"),
        sp("021", "Малый подорлик", "Clanga pomarina"),
        sp("022", "Полевой воробей", "Passer montanus"),
        sp("023", "Домовый воробей", "Passer domesticus"),
        sp("024", "Большой кроншнеп", "Numenius arquata"),
        sp("025", "Средний кроншнеп", "Numenius phaeopus"),
        sp("026", "Белая трясогузка", "Motacilla alba"),
        sp("027", "Жёлтая трясогузка", "Motacilla flava"),
        sp("028", "Полевой конёк", "Anthus campestris"),
        sp("029", "Лесной конёк", "Anthus trivialis"),
        sp("030", "Луговой конёк", "Anthus pratensis"),
        sp("031", "Обыкновенный поползень", "Sitta europaea"),
        sp("032", "Обыкновенный снегирь", "Pyrrhula pyrrhula"),
        sp("033", "Обыкновенный свиристель", "Bombycilla garrulus"),
        sp("034", "Обыкновенная сорока", "Pica pica"),
        sp("035", "Серая ворона", "Corvus cornix"),
        sp("036", "Галка", "Coloeus monedula"),
        sp("037", "Грач", "Corvus frugilegus"),
        sp("038", "Зарянка", "Erithacus rubecula"),
        sp("039", "Озёрная чайка", "Chroicocephalus ridibundus"),
        sp("040", "Сизая чайка", "Larus canus"),
        sp("041", "Обыкновенная овсянка", "Emberiza citrinella"),
        sp("042", "Камышовая овсянка", "Emberiza schoeniclus"),
        sp("043", "Чёрный дрозд", "Turdus merula"),
        sp("044", "Певчий дрозд", "Turdus philomelos"),
        sp("045", "Дрозд-рябинник", "Turdus pilaris"),
        sp("046", "Орёл-могильник", "Aquila heliaca"),
        sp("047", "Орёл-карлик", "Hieraaetus pennatus"),
        sp("048", "Кряква", "Anas platyrhynchos"),
        sp("049", "Авдотка", "Burhinus oedicnemus"), // rare species test
        sp("050", "Азиатский бекасовидный веретенник", "Limnodromus semipalmatus"),
    )

    private fun loadAliases(): Map<String, List<String>> {
        val f = File("src/main/assets/voice/voice_species_aliases.json")
        if (!f.exists()) return emptyMap()
        val obj = Json.parseToJsonElement(f.readText(Charsets.UTF_8)).jsonObject
        return obj.entries.associate { (k, v) -> k to v.jsonArray.map { it.jsonPrimitive.content } }
    }

    private fun loadErrors(): Map<String, String> {
        val f = File("src/main/assets/voice/voice_recognition_errors.json")
        if (!f.exists()) return emptyMap()
        val obj = Json.parseToJsonElement(f.readText(Charsets.UTF_8)).jsonObject
        return obj.entries.associate { (k, v) -> k to v.jsonPrimitive.content }
    }

    private val index by lazy { VoiceDictionaryIndex(catalog, loadAliases(), loadErrors()) }
    private val parser by lazy { VoiceObservationParser(index) }

    @Test
    fun parsesGreatTitOneInAllNaturalForms() {
        val variants = listOf(
            "большая синица одна" to 1,
            "одна большая синица" to 1,
            "большая синица 1" to 1,
            "1 большая синица" to 1,
            "три большие синицы" to 3,
            "большие синицы три" to 3,
            "синица большая три" to 3,
            "пять особей большой синицы" to 5,
            "больших синиц пять штук" to 5,
            "большая синица одну" to 1,
        )
        for ((phrase, expectedCount) in variants) {
            val report = parser.parse(phrase)
            assertEquals("Expected 1 item for '$phrase', got ${report.items}", 1, report.items.size)
            val item = report.items.first()
            assertEquals("Wrong species for '$phrase'", "001", item.matchedTaxon?.code)
            assertEquals("Wrong count for '$phrase'", expectedCount, item.count.value)
            assertEquals("Expected HIGH confidence for '$phrase'", VoiceConfidenceTier.HIGH, item.tier)
        }
    }

    @Test
    fun resolvesVerifiedSynonymsAndHyphenatedVariants() {
        val checks = listOf(
            "буроголовая гаичка два" to ("003" to 2),
            "гаичка буроголовая две" to ("003" to 2),
            "буроголовых гаичек пять" to ("003" to 5),
            "пухляк три" to ("003" to 3),
            "черный дятел один" to ("008" to 1),
            "чёрные дятлы два" to ("008" to 2),
            "желна одна" to ("008" to 1),
            "вьюрок четыре" to ("013" to 4),
            "вьюрков десять" to ("013" to 10),
            "юрок один" to ("013" to 1),
            "пеночка-весничка три" to ("015" to 3),
            "пеночка весничка три" to ("015" to 3),
            "весничка три" to ("015" to 3),
            "большак два" to ("001" to 2),
            "малиновка одна" to ("038" to 1),
        )
        for ((phrase, expected) in checks) {
            val report = parser.parse(phrase)
            assertEquals("Expected 1 item for '$phrase'", 1, report.items.size)
            assertEquals("Species mismatch for '$phrase'", expected.first, report.items[0].matchedTaxon?.code)
            assertEquals("Count mismatch for '$phrase'", expected.second, report.items[0].count.value)
        }
    }

    @Test
    fun parsesFullRangeOfRussianNumeralsAndColloquial() {
        val exactChecks = listOf(
            "1" to 1, "2" to 2, "3" to 3, "5" to 5, "11" to 11, "21" to 21, "25" to 25,
            "100" to 100, "123" to 123, "1000" to 1000, "1500" to 1500,
            "двадцать пять" to 25,
            "тридцать два" to 32,
            "сто двадцать три" to 123,
            "двести пятьдесят" to 250,
            "тысяча двести" to 1200,
            "две тысячи триста пятьдесят" to 2350,
            "пара" to 2,
            "десяток" to 10,
            "дюжина" to 12,
            "полсотни" to 50,
            "сотня" to 100,
        )
        for ((raw, expected) in exactChecks) {
            assertEquals("Number parse failed for '$raw'", expected, RussianNumberParser.parseExactValue(raw))
        }

        val halfThousand = RussianNumberParser.parseAt(listOf("полторы", "тысячи"), 0)?.first
        assertEquals(1500, halfThousand?.value)
        assertEquals(VoiceCountKind.EXACT, halfThousand?.kind)
    }

    @Test
    fun handlesUnknownApproximateAndRangeCountsWithoutInventingExactNumbers() {
        val unknown = parser.parse("несколько снегирей").items.first()
        assertEquals(VoiceCountKind.UNKNOWN, unknown.count.kind)
        assertNull(unknown.count.value)
        assertTrue(unknown.count.needsConfirmation)

        val flock = parser.parse("стая свиристелей").items.first()
        assertEquals(VoiceCountKind.UNKNOWN, flock.count.kind)
        assertNull(flock.count.value)

        val approx = parser.parse("около двадцати грачей").items.first()
        assertEquals(VoiceCountKind.APPROXIMATE, approx.count.kind)
        assertEquals(20, approx.count.value)
        assertTrue(approx.count.needsConfirmation)

        val minBound = parser.parse("не меньше десяти галок").items.first()
        assertEquals(VoiceCountKind.LOWER_BOUND, minBound.count.kind)
        assertEquals(10, minBound.count.min)
        assertTrue(minBound.count.needsConfirmation)

        val range = parser.parse("большая синица 10-15").items.first()
        assertEquals(VoiceCountKind.RANGE, range.count.kind)
        assertEquals(10, range.count.min)
        assertEquals(15, range.count.max)
        assertTrue(range.count.needsConfirmation)
    }

    @Test
    fun segmentsMultipleSpeciesWithAndWithoutCommas() {
        val r1 = parser.parse("Большая синица три, поползень один.")
        assertEquals(listOf("001" to 3, "031" to 1), r1.items.map { it.matchedTaxon?.code to it.count.value })

        val r2 = parser.parse("Две серые вороны и пять галок.")
        assertEquals(listOf("035" to 2, "036" to 5), r2.items.map { it.matchedTaxon?.code to it.count.value })

        val r3 = parser.parse("Снегирь пять, свиристель двадцать, сорока одна.")
        assertEquals(listOf("032" to 5, "033" to 20, "034" to 1), r3.items.map { it.matchedTaxon?.code to it.count.value })

        val r4 = parser.parse("Пеночка-весничка три пеночка-теньковка пять.")
        assertEquals(listOf("015" to 3, "016" to 5), r4.items.map { it.matchedTaxon?.code to it.count.value })

        val r5 = parser.parse("Два грача пять галок три вороны.")
        assertEquals(3, r5.items.size)
        assertEquals(2, r5.items[0].count.value)
        assertEquals(5, r5.items[1].count.value)
        assertEquals(3, r5.items[2].count.value)

        val r6 = parser.parse("Большой пёстрый дятел один, малый пёстрый дятел два.")
        assertEquals(listOf("009" to 1, "010" to 2), r6.items.map { it.matchedTaxon?.code to it.count.value })
    }

    @Test
    fun distinguishesConfusableSpeciesPairsStrictly() {
        val exactPairs = listOf(
            "большой пёстрый дятел один" to "009",
            "малый пёстрый дятел два" to "010",
            "пухляк один" to "003",
            "черноголовая гаичка один" to "004",
            "пеночка-весничка один" to "015",
            "пеночка-теньковка один" to "016",
            "желтоголовый королёк один" to "018",
            "красноголовый королёк один" to "019",
            "большой подорлик один" to "020",
            "малый подорлик один" to "021",
            "полевой воробей один" to "022",
            "домовый воробей один" to "023",
            "большой кроншнеп один" to "024",
            "средний кроншнеп один" to "025",
            "белая трясогузка один" to "026",
            "жёлтая трясогузка один" to "027",
            "полевой конёк один" to "028",
            "лесной конёк один" to "029",
            "луговой конёк один" to "030",
        )
        for ((phrase, expectedCode) in exactPairs) {
            val report = parser.parse(phrase)
            assertEquals("Wrong species for pair '$phrase'", expectedCode, report.items.firstOrNull()?.matchedTaxon?.code)
        }
    }

    @Test
    fun neverAutoSelectsAmbiguousGenusNamesAndPreservesCount() {
        val ambiguousWords = listOf(
            "синица три" to 3,
            "пеночка два" to 2,
            "чайка пять" to 5,
            "воробей четыре" to 4,
            "дятел один" to 1,
            "орёл два" to 2,
            "гаичка три" to 3,
            "конёк два" to 2,
            "овсянка пять" to 5,
            "дрозд один" to 1,
        )
        for ((phrase, count) in ambiguousWords) {
            val item = parser.parse(phrase).items.firstOrNull()
            assertNotNull("Missing item for ambiguous '$phrase'", item)
            assertTrue("Should be marked ambiguous: '$phrase'", item!!.isAmbiguous)
            assertNull("Must NOT auto-pick species for '$phrase'", item.matchedTaxon)
            assertEquals("Count must be preserved for '$phrase'", count, item.count.value)
            assertTrue("Candidates must be offered for '$phrase'", item.candidates.isNotEmpty())
        }
    }

    @Test
    fun exactRareSpeciesBeatsApproximateCommonSpecies() {
        val report = parser.parse(
            "авдотка один",
            regionalCodes = setOf("001", "014", "038"),
            seasonalPriorityCodes = setOf("001", "014", "038"),
        )
        val item = report.items.first()
        assertEquals("049", item.matchedTaxon?.code)
        assertEquals(VoiceConfidenceTier.HIGH, item.tier)
    }

    @Test
    fun evaluatesMultipleSpeechHypothesesAndPartialConfidence() {
        val hypotheses = listOf(
            SpeechHypothesis(text = "большая снится два", confidence = null, rank = 0),
            SpeechHypothesis(text = "большая синица два", confidence = 0.85f, rank = 1),
        )
        val report = parser.parseHypotheses(hypotheses)
        assertEquals("001", report.items.first().matchedTaxon?.code)
        assertEquals(2, report.items.first().count.value)
        assertEquals(VoiceConfidenceTier.HIGH, report.items.first().tier)
    }

    @Test
    fun preservesValidMatchesWhenAnotherFragmentIsUnrecognized() {
        val report = parser.parse("большая синица три, абракадабра")
        assertTrue(report.items.any { it.matchedTaxon?.code == "001" && it.count.value == 3 })
        assertTrue(report.unrecognizedFragments.isNotEmpty())
    }

    @Test
    fun reportsFullCoverageAndFastLatency() {
        assertEquals(100.0, index.stats.coveragePercent, 0.001)
        assertEquals(catalog.size, index.stats.coveredSpecies)
        assertEquals(0, index.stats.conflictCount)

        // Verify every single species in the test catalog parses cleanly with exact canonical name
        for (sp in catalog) {
            val r1 = parser.parse("${sp.ru} 1")
            assertEquals("Canonical+digit failed for ${sp.ru}", sp.code, r1.items.firstOrNull()?.matchedTaxon?.code)
            assertEquals(1, r1.items.firstOrNull()?.count?.value)
            val r2 = parser.parse("один ${sp.ru}")
            assertEquals("WordCount+canonical failed for ${sp.ru}", sp.code, r2.items.firstOrNull()?.matchedTaxon?.code)
            assertTrue("Single phrase latency exceeded 100ms: ${r1.elapsedMs}ms", r1.elapsedMs < 100)
        }

        val multi = parser.parse("Большая синица три, поползень один, снегирь пять, свиристель двадцать, сорока одна")
        assertTrue("Multi-species latency exceeded 300ms: ${multi.elapsedMs}ms", multi.elapsedMs < 300)
    }
}
