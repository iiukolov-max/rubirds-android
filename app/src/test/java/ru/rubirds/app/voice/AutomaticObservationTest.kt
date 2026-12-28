package ru.rubirds.app.voice

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.local.TaxonEntity
import java.io.File

class AutomaticObservationTest {
    private val catalog = Json.parseToJsonElement(
        javaClass.classLoader!!.getResourceAsStream("voice/ru_birds_catalog.json")!!.bufferedReader().use { it.readText() }
    ).jsonObject.getValue("birds").jsonArray.mapNotNull {
        val x = it.jsonObject
        if (x["isHybridOnly"]!!.jsonPrimitive.boolean) return@mapNotNull null
        val name = x.getValue("name").jsonPrimitive.content.substringBefore(" (")
        TaxonEntity(x.getValue("code").jsonPrimitive.content, "", false, true, name, "",
            VoiceTextNormalizer.normalize(name), "", "", "", 0, null)
    }
    private fun errors(): Map<String, String> = Json.parseToJsonElement(
        File("src/main/assets/voice/voice_recognition_errors.json").readText()
    ).jsonObject.mapValues { it.value.jsonPrimitive.content }

    private fun species(name: String): TaxonEntity = catalog.first {
        VoiceTextNormalizer.normalize(it.ru).split(' ').sorted() == VoiceTextNormalizer.normalize(name).split(' ').sorted()
    }

    private class Storage : VoiceObservationBackend {
        val rows = mutableListOf<VoiceCardObs>()
        override suspend fun getCardObservations(cardLocalId: String) = rows.toList()
        override suspend fun addOrIncrementConfirmed(cardLocalId: String, taxon: TaxonEntity, delta: Int): VoiceSaveResult {
            val row = VoiceCardObs("id" + rows.size, taxon.code, taxon.ru, delta, rows.size)
            rows += row
            return VoiceSaveResult.Success(row.localObsId, row.taxonCode, row.ruName, 0, delta, VoiceOperationType.ADD_NEW)
        }
        override suspend fun replaceCountConfirmed(cardLocalId: String, obs: VoiceCardObs, newCount: Int): VoiceSaveResult {
            rows[rows.indexOf(obs)] = obs.copy(count = newCount)
            return VoiceSaveResult.Success(obs.localObsId, obs.taxonCode, obs.ruName, obs.count, newCount, VoiceOperationType.REPLACE)
        }
        override suspend fun replaceSpeciesConfirmed(cardLocalId: String, obs: VoiceCardObs, taxon: TaxonEntity): VoiceSaveResult {
            rows[rows.indexOf(obs)] = obs.copy(taxonCode = taxon.code, ruName = taxon.ru)
            return VoiceSaveResult.Success(obs.localObsId, taxon.code, taxon.ru, obs.count, obs.count, VoiceOperationType.REPLACE_SPECIES)
        }
        override suspend fun undoRecordConfirmed(record: VoiceOperationRecord): Boolean {
            val i = rows.indexOfFirst { it.localObsId == record.localObsId }
            if (i < 0) return false
            val row = rows[i]
            if (record.previousTaxonCode.isNotBlank()) rows[i] = row.copy(taxonCode = record.previousTaxonCode, ruName = record.previousTaxonRu)
            else if (record.previousCount == 0) rows.removeAt(i)
            else rows[i] = row.copy(count = record.previousCount)
            return true
        }
    }

    private class Speaker : VoiceTtsSpeaker {
        val spoken = mutableListOf<String>()
        override fun speak(text: String, sessionToken: Int, isSessionValid: (Int) -> Boolean, onFinished: () -> Unit) {
            assertTrue(isSessionValid(sessionToken))
            spoken += text
            onFinished()
        }
        override fun stop() {}
        override fun shutdown() {}
    }

    @Test fun requiredPhrasesAreSavedAndSpoken() = runBlocking {
        val tit = species("большая синица")
        val nuthatch = species("поползень")
        val aliases = emptyMap<String, List<String>>()
        val parser = VoiceObservationParser(VoiceDictionaryIndex(catalog, aliases, errors()), automatic = true)
        val cases = listOf(
            "большая синица" to listOf(tit to 1),
            "большая синица одна" to listOf(tit to 1),
            "большая синица две" to listOf(tit to 2),
            "одна большая синица" to listOf(tit to 1),
            "две большие синицы" to listOf(tit to 2),
            "синица большая две" to listOf(tit to 2),
            "большая снится две" to listOf(tit to 2),
            "больше синица две" to listOf(tit to 2),
            "большая синицы две" to listOf(tit to 2),
            "снегирь" to listOf(species("снегирь") to 1),
            "вальшнеп пять" to listOf(species("вальдшнеп") to 5),
            "большая синица две поползень три" to listOf(tit to 2, nuthatch to 3),
            "грач и галка" to listOf(species("грач") to 1, species("галка") to 1),
            "зарядка три" to listOf(species("зарянка") to 3),
            "зяблек пять" to listOf(species("зяблик") to 5),
            "пеночка вестничка пять" to listOf(species("пеночка весничка") to 5),
        )
        for ((phrase, expected) in cases) {
            val storage = Storage()
            val speaker = Speaker()
            val executor = VoiceCommandExecutor(storage, VoiceDraftStore(), VoiceOperationJournal(), speaker, automatic = true)
            val actual = executor.processUtterance("card", "fixture", listOf(SpeechHypothesis(phrase)), parser,
                catalog, sessionToken = 1, isSessionValid = { it == 1 }, deliveryKey = "1")
            assertEquals(phrase, expected.map { it.first.code to it.second }, storage.rows.map { it.taxonCode to it.count })
            assertEquals(phrase, 0, actual.pendingCount)
            assertEquals(phrase, expected.joinToString(" ") { VoiceSpeechFormatter.confirmAdded(it.first.ru, it.second) }, speaker.spoken.single())
            assertEquals(phrase, VoiceDialogState.LISTENING, executor.dialogState.value)
            executor.processUtterance("card", "fixture", listOf(SpeechHypothesis(phrase)), parser,
                catalog, sessionToken = 1, isSessionValid = { it == 1 }, deliveryKey = "1")
            assertEquals(phrase, expected.size, storage.rows.size)
        }
    }

    @Test fun voiceUsesRussianNamesFromCatalogLabelsWithScientificSuffixes() = runBlocking {
        val tit = species("большая синица").copy(ru = "Синица большая (Parus major)", lat = "Parus major")
        val woodcock = species("вальдшнеп").copy(ru = "Вальдшнеп (Scolopax rusticola)")
        val otherTit = species("хохлатая синица").copy(ru = "Синица (хохлатая)")
        val rawCatalog = listOf(tit, woodcock, otherTit)
        val index = VoiceDictionaryIndex(rawCatalog, recognitionErrorsByHeard = errors())
        val grammar = index.buildVoskGrammar()
        assertTrue("большая синица" in grammar)
        assertTrue("вальдшнеп" in grammar)
        assertFalse(grammar.any { "parus" in it || "scolopax" in it })
        assertEquals(listOf(otherTit), index.exactCanonical["синица хохлатая"])

        val parser = VoiceObservationParser(index, automatic = true)
        val cases = listOf(
            Triple(listOf("большая синица", "синица"), tit, 1),
            Triple(listOf("большая синица две", "большая"), tit, 2),
            Triple(listOf("Синица большая, пять."), tit, 5),
            Triple(listOf("вальдшнеп", "лесная"), woodcock, 1),
        )
        for ((hypotheses, taxon, count) in cases) {
            val storage = Storage()
            val speaker = Speaker()
            val executor = VoiceCommandExecutor(storage, VoiceDraftStore(), VoiceOperationJournal(), speaker, automatic = true)
            executor.processUtterance("card", "fixture", hypotheses.mapIndexed { rank, text ->
                SpeechHypothesis(text, rank = rank)
            }, parser, rawCatalog, sessionToken = 1, isSessionValid = { it == 1 })
            val row = storage.rows.single()
            assertEquals(taxon.code, row.taxonCode)
            assertEquals(taxon.ru, row.ruName)
            assertEquals(count, row.count)
            assertTrue(speaker.spoken.single().startsWith(taxon.ru.substringBefore(" (") + ","))
            assertFalse(speaker.spoken.single().any { it in 'a'..'z' || it in 'A'..'Z' })
            assertFalse(speaker.spoken.single().contains("Не разобрал"))
        }
    }

    @Test fun contextualCorrectionAndInvalidSpeechDoNotAddRows() = runBlocking {
        val tit = species("большая синица")
        val crested = species("хохлатая синица")
        val parser = VoiceObservationParser(VoiceDictionaryIndex(catalog, emptyMap(), errors()), automatic = true)
        val storage = Storage()
        val executor = VoiceCommandExecutor(storage, VoiceDraftStore(), VoiceOperationJournal(), Speaker(), automatic = true)
        var round = 0
        suspend fun say(phrase: String) = executor.processUtterance("card", "fixture",
            listOf(SpeechHypothesis(phrase)), parser, catalog, regionalCodes = setOf(tit.code),
            recentCodes = setOf(tit.code), sessionToken = 2, isSessionValid = { true }, deliveryKey = (++round).toString())
        for (invalid in listOf("", "большая", "вальдшнеп минус пять", "синица несколько", "мне надо завтра открыть окно",
            "Он не смог принять препараты, необходимые для облегчения боли, так как они запрещены в играх.",
            "он не смог принять препараты необходимые для облегчения боли так как они запрещена в играх")) {
            say(invalid)
            assertTrue(invalid, storage.rows.isEmpty())
        }
        say("синица три")
        assertEquals(tit.code, storage.rows.single().taxonCode)
        val id = storage.rows.single().localObsId
        say("не большая а хохлатая")
        assertEquals(crested.code, storage.rows.single().taxonCode)
        assertEquals(id, storage.rows.single().localObsId)
        assertEquals(3, storage.rows.single().count)
        say("отмени последнее")
        assertEquals(tit.code, storage.rows.single().taxonCode)
        say("исправь на пять")
        say("еще две")
        assertEquals(7, storage.rows.single().count)
    }
}
