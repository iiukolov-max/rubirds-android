package ru.rubirds.app

import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.util.TextNormalize
import ru.rubirds.app.voice.BirdVoiceMatcher

class BirdVoiceMatcherTest {

    private fun sp(code: String, ru: String, lat: String) = TaxonEntity(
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

    private val dict = listOf(
        sp("39010", "Зяблик", "Fringilla coelebs"),
        sp("35720", "Большая синица", "Parus major"),
        sp("34010", "Зарянка", "Erithacus rubecula"),
        sp("35200", "Пеночка-теньковка", "Phylloscopus collybita"),
    )

    @Test
    fun parsesCountAndSpeciesWords() {
        val (cnt, phrase) = BirdVoiceMatcher.extractCountAndSpeciesPhrase("Большая синица пять поёт")
        assertEquals(5, cnt)
        assertEquals("большая синица", phrase)
    }

    @Test
    fun matchesVoiceWithFuzzyRussianAndSeasonalPriority() {
        val res = BirdVoiceMatcher.findBestMatches(
            rawTranscript = "три зяблика вижу",
            species = dict,
            seasonalPriorityCodes = setOf("39010"),
        )
        assertTrue(res.isNotEmpty())
        assertEquals("39010", res.first().taxon.code)
        assertEquals(3, res.first().count)
    }

    @Test
    fun handlesYoAsYeInSpeciesSearch() {
        assertTrue(TextNormalize.matchScore("Пеночка-теньковка", "Phylloscopus collybita", "тенёк") == 0)
        assertTrue(TextNormalize.matchScore("Чёрный дрозд", "Turdus merula", "черный") > 500)
        assertTrue(TextNormalize.matchScore("Большая синица", "Parus major", "синица бол") > 200)
    }

    @Test fun inflectionsAndAliases() {
        for ((phrase,n) in listOf("три зяблика" to 3,"пять зябликов" to 5,"зяблик двадцать два" to 22)) {
            val result = BirdVoiceMatcher.automatic(BirdVoiceMatcher.findBestMatches(phrase,dict,emptySet()))
            assertEquals("39010",result?.taxon?.code)
            assertEquals(n,result?.count)
        }
        for (phrase in listOf("большак","две большие синицы","пять больших синиц","большая синица две"))
            assertEquals("35720",BirdVoiceMatcher.automatic(BirdVoiceMatcher.findBestMatches(phrase,dict,emptySet()))?.taxon?.code)
    }
    @Test fun commandsAndNoise() {
        assertEquals(2,BirdVoiceMatcher.increment("ещё два"))
        assertEquals(125,BirdVoiceMatcher.increment("плюс сто двадцать пять"))
        assertNull(BirdVoiceMatcher.increment("еще"))
        assertNull(BirdVoiceMatcher.increment("еще два три"))
        assertNull(BirdVoiceMatcher.automatic(BirdVoiceMatcher.findBestMatches("[unk] зяблик",dict,emptySet())))
        assertNull(BirdVoiceMatcher.automatic(BirdVoiceMatcher.findBestMatches("синица",dict,setOf("35720"))))
    }
    @Test fun learnedAndGrammar() {
        val grammar = BirdVoiceMatcher.grammar(dict,emptySet())
        assertTrue("зябликов" in grammar)
        assertTrue("ещё" in grammar)
        val suspect = BirdVoiceMatcher.findBestMatches("зарядка",dict,emptySet())
        assertEquals("34010",suspect.first().taxon.code)
        assertNull(BirdVoiceMatcher.automatic(suspect))
        val fuzzy = BirdVoiceMatcher.findBestMatches("зяблек",dict,emptySet())
        assertEquals("39010",fuzzy.first().taxon.code)
        assertNull(BirdVoiceMatcher.automatic(fuzzy))
        val trained = BirdVoiceMatcher.findBestMatches("зяблек",dict,emptySet(),learned=mapOf("зяблек" to "39010"))
        assertEquals("39010",BirdVoiceMatcher.automatic(trained)?.taxon?.code)
    }

    @Test fun handsFreeAutoAddsFuzzyAndAliasesWithoutConfirmation() {
        val zaryanka = BirdVoiceMatcher.findBestMatches("зарядка два", dict, emptySet())
        val pickedZaryanka = BirdVoiceMatcher.handsFreePick(zaryanka)
        assertEquals("34010", pickedZaryanka?.taxon?.code)
        assertEquals(2, pickedZaryanka?.count)

        val fuzzyFinch = BirdVoiceMatcher.findBestMatches("три зяблека", dict, setOf("39010"))
        val pickedFinch = BirdVoiceMatcher.handsFreePick(fuzzyFinch)
        assertEquals("39010", pickedFinch?.taxon?.code)
        assertEquals(3, pickedFinch?.count)

        assertNull(BirdVoiceMatcher.handsFreePick(BirdVoiceMatcher.findBestMatches("[unk] шум", dict, emptySet())))
    }
}
