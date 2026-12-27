package ru.rubirds.app.voice

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.util.TextNormalize
import java.io.File

class FullRussiaCatalogVoiceTest {

    private data class CatalogRow(
        val code: String,
        val name: String,
        val inRussia: Boolean,
        val isHybridOnly: Boolean,
    )

    private fun loadCatalog(): List<CatalogRow> {
        val stream = javaClass.classLoader?.getResourceAsStream("voice/ru_birds_catalog.json")
            ?: error("Missing test resource voice/ru_birds_catalog.json")
        val raw = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val root = Json.parseToJsonElement(raw).jsonObject
        val arr = root["birds"]!!.jsonArray
        return arr.map { el ->
            val o = el.jsonObject
            val rawName = o["name"]!!.jsonPrimitive.content
            val ruOnly = rawName.substringBefore(" (").trim()
            CatalogRow(
                code = o["code"]!!.jsonPrimitive.content,
                name = ruOnly,
                inRussia = o["inRussia"]!!.jsonPrimitive.boolean,
                isHybridOnly = o["isHybridOnly"]!!.jsonPrimitive.boolean,
            )
        }.filter { !it.isHybridOnly && it.name.isNotBlank() }
    }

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

    @Test
    fun fullCatalogCoverageAccuracyAndPerformance() {
        val rows = loadCatalog()
        assertTrue("Catalog should have > 700 species", rows.size > 700)

        val taxons = rows.map { r ->
            TaxonEntity(
                code = r.code,
                parentCode = "",
                isFolder = false,
                isSpecies = true,
                ru = r.name,
                lat = "",
                ruNorm = TextNormalize.norm(r.name),
                latNorm = "",
                guid = "",
                rarity = "",
                gbifKey = 0,
                thumb = null,
            )
        }

        val buildStartNs = System.nanoTime()
        val aliases = loadAliases()
        val errors = loadErrors()
        val index = VoiceDictionaryIndex(taxons, aliases, errors)
        val parser = VoiceObservationParser(index)
        val buildMs = (System.nanoTime() - buildStartNs) / 1_000_000L

        val russiaRows = rows.filter { it.inRussia }

        val canonicalFailures = mutableListOf<String>()
        val countBeforeFailures = mutableListOf<String>()
        val countAfterFailures = mutableListOf<String>()
        val yoFailures = mutableListOf<String>()
        val hyphenFailures = mutableListOf<String>()
        val wordOrderFailures = mutableListOf<String>()
        val aliasFailures = mutableListOf<String>()
        val latenciesNs = mutableListOf<Long>()

        var duplicateNames = 0
        val nameCounts = rows.groupBy { VoiceTextNormalizer.normalize(it.name) }
        val dupNameGroups = nameCounts.filter { it.value.size > 1 }
        duplicateNames = dupNameGroups.size

        for (r in rows) {
            val norm = VoiceTextNormalizer.normalize(r.name)
            val isDupName = (nameCounts[norm]?.size ?: 0) > 1

            // 1. Canonical + digit after
            val r1 = parser.parse("${r.name} 1")
            latenciesNs += r1.elapsedMs
            if (!isDupName && (r1.items.size != 1 || r1.items[0].matchedTaxon?.code != r.code || r1.items[0].count.value != 1)) {
                canonicalFailures += "${r.code} | '${r.name} 1' -> ${r1.items.map { "${it.matchedTaxon?.code}:${it.matchedTaxon?.ru}:${it.count.value}:${it.tier}" }} unrec=${r1.unrecognizedFragments}"
            }

            // 2. Word count before (Russia species + full catalog)
            val r2 = parser.parse("двадцать пять ${r.name}")
            if (!isDupName && (r2.items.size != 1 || r2.items[0].matchedTaxon?.code != r.code || r2.items[0].count.value != 25)) {
                countBeforeFailures += "${r.code} | 'двадцать пять ${r.name}' -> ${r2.items.map { "${it.matchedTaxon?.code}:${it.count.value}" }}"
            }

            // 3. Compound word count after
            val r3 = parser.parse("${r.name} сто двадцать три")
            if (!isDupName && (r3.items.size != 1 || r3.items[0].matchedTaxon?.code != r.code || r3.items[0].count.value != 123)) {
                countAfterFailures += "${r.code} | '${r.name} сто двадцать три' -> ${r3.items.map { "${it.matchedTaxon?.code}:${it.count.value}" }}"
            }

            // 4. ё -> е variant
            if (r.name.contains('ё') || r.name.contains('Ё')) {
                val noYo = r.name.replace('ё', 'е').replace('Ё', 'Е')
                val rYo = parser.parse("$noYo три")
                if (!isDupName && (rYo.items.size != 1 || rYo.items[0].matchedTaxon?.code != r.code || rYo.items[0].count.value != 3)) {
                    yoFailures += "${r.code} | '$noYo три' -> ${rYo.items.map { "${it.matchedTaxon?.code}:${it.count.value}" }}"
                }
            }

            // 5. Hyphen -> space variant
            if (r.name.contains('-')) {
                val noHyphen = r.name.replace('-', ' ')
                val rH = parser.parse("$noHyphen два")
                if (!isDupName && (rH.items.size != 1 || rH.items[0].matchedTaxon?.code != r.code || rH.items[0].count.value != 2)) {
                    hyphenFailures += "${r.code} | '$noHyphen два' -> ${rH.items.map { "${it.matchedTaxon?.code}:${it.count.value}" }}"
                }
            }

            // 6. Reversed word order for 2-word names
            val words = norm.split(' ').filter { it.isNotEmpty() }
            if (words.size == 2 && !isDupName) {
                val rev = "${words[1]} ${words[0]}"
                val rRev = parser.parse("$rev два")
                if (rRev.items.size != 1 || rRev.items[0].matchedTaxon?.code != r.code || rRev.items[0].count.value != 2) {
                    wordOrderFailures += "${r.code} | '$rev два' -> ${rRev.items.map { "${it.matchedTaxon?.code}:${it.matchedTaxon?.ru}:${it.count.value}:${it.tier}" }}"
                }
            }
        }

        // 7. Verify all aliases from JSON pointing to species present in catalog
        for ((canon, aliasList) in aliases) {
            val targetTaxons = index.exactCanonical[canon].orEmpty()
            if (targetTaxons.isEmpty()) continue
            val targetCodes = targetTaxons.map { it.code }.toSet()
            for (alias in aliasList) {
                val normAlias = VoiceTextNormalizer.normalize(alias)
                // Skip aliases intentionally shared by 2+ distinct species in the full catalog
                val aliasOwners = index.exactAlias[normAlias].orEmpty().map { it.code }.toSet()
                if (aliasOwners.size > 1) continue
                val res = parser.parse("$alias два")
                val gotCode = res.items.firstOrNull()?.matchedTaxon?.code
                if (gotCode == null || gotCode !in targetCodes || res.items.firstOrNull()?.count?.value != 2) {
                    aliasFailures += "alias '$alias' -> expected $targetCodes ($canon), got ${res.items.map { "${it.matchedTaxon?.code}:${it.matchedTaxon?.ru}:${it.count.value}:${it.tier}" }}"
                }
            }
        }

        // 8. Real natural Russian dictation phrases against the real 1,213-species RU-BIRDS noun-first catalog!
        val naturalChecks = listOf(
            "большая синица одна" to ("Синица большая" to 1),
            "одна большая синица" to ("Синица большая" to 1),
            "три большие синицы" to ("Синица большая" to 3),
            "пять больших синиц" to ("Синица большая" to 5),
            "большак два" to ("Синица большая" to 2),
            "большую синицу одну" to ("Синица большая" to 1),
            "две серые вороны" to ("Ворона серая" to 2),
            "пеночка-весничка три" to ("Пеночка-весничка" to 3),
            "весничка три" to ("Пеночка-весничка" to 3),
            "пухляк два" to ("Пухляк" to 2),
            "буроголовая гаичка два" to ("Пухляк" to 2),
            "желна одна" to ("Желна" to 1),
            "черный дятел один" to ("Желна" to 1),
            "юрок один" to ("Юрок" to 1),
            "снегирь пять" to ("Снегирь" to 5),
            "поползень один" to ("Поползень" to 1),
        )
        val naturalFailures = mutableListOf<String>()
        for ((phrase, expected) in naturalChecks) {
            val res = parser.parse(phrase)
            val got = res.items.firstOrNull()
            if (got?.matchedTaxon?.ru != expected.first || got?.count?.value != expected.second) {
                naturalFailures += "'$phrase' -> expected ${expected.first}:${expected.second}, got ${res.items.map { "${it.matchedTaxon?.ru}:${it.count.value}:${it.tier}" }}"
            }
        }

        val avgMs = if (latenciesNs.isNotEmpty()) latenciesNs.average() else 0.0
        val maxMs = latenciesNs.maxOrNull() ?: 0L
        val multiReport = parser.parse("Большая синица три, поползень один, снегирь пять, свиристель двадцать, сорока одна")

        val reportFile = File("""build/reports/voice/full_catalog_report.json""")
        reportFile.parentFile.mkdirs()
        val jsonReport = buildJsonObject {
            put("total_catalog_species", rows.size)
            put("in_russia_species", russiaRows.size)
            put("covered_species", index.stats.coveredSpecies)
            put("coverage_percent", index.stats.coveragePercent)
            put("alias_count", index.stats.aliasCount)
            put("generated_forms_count", index.stats.generatedFormsCount)
            put("conflict_count", index.stats.conflictCount)
            putJsonArray("conflicts") { index.stats.conflicts.forEach { add(it) } }
            put("duplicate_normalized_names", duplicateNames)
            putJsonArray("duplicate_name_groups") { dupNameGroups.keys.take(20).forEach { add(it) } }
            put("index_build_ms", buildMs)
            put("single_phrase_avg_ms", avgMs)
            put("single_phrase_max_ms", maxMs)
            put("multi_phrase_ms", multiReport.elapsedMs)
            put("canonical_failures_count", canonicalFailures.size)
            putJsonArray("canonical_failures") { canonicalFailures.take(50).forEach { add(it) } }
            put("count_before_failures_count", countBeforeFailures.size)
            putJsonArray("count_before_failures") { countBeforeFailures.take(50).forEach { add(it) } }
            put("count_after_failures_count", countAfterFailures.size)
            putJsonArray("count_after_failures") { countAfterFailures.take(50).forEach { add(it) } }
            put("yo_failures_count", yoFailures.size)
            putJsonArray("yo_failures") { yoFailures.take(30).forEach { add(it) } }
            put("hyphen_failures_count", hyphenFailures.size)
            putJsonArray("hyphen_failures") { hyphenFailures.take(30).forEach { add(it) } }
            put("word_order_failures_count", wordOrderFailures.size)
            putJsonArray("word_order_failures") { wordOrderFailures.take(30).forEach { add(it) } }
            put("alias_failures_count", aliasFailures.size)
            putJsonArray("alias_failures") { aliasFailures.take(30).forEach { add(it) } }
            put("natural_failures_count", naturalFailures.size)
            putJsonArray("natural_failures") { naturalFailures.forEach { add(it) } }
        }
        reportFile.writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), jsonReport), Charsets.UTF_8)

        assertTrue("Canonical name errors: $canonicalFailures", canonicalFailures.isEmpty())
        assertTrue("Count before name errors: $countBeforeFailures", countBeforeFailures.isEmpty())
        assertTrue("Count after name errors: $countAfterFailures", countAfterFailures.isEmpty())
        assertTrue("Natural Russian dictation failures against real catalog: $naturalFailures", naturalFailures.isEmpty())

        // 9. Exact driving-mode regression: ONE phrase must ALWAYS produce ONE single best row!
        val drivingChecks = listOf(
            "большая синица две штуки" to ("Синица большая" to 2),
            "две большие синицы" to ("Синица большая" to 2),
            "синица большая две штуки" to ("Синица большая" to 2),
            "большая синица одна" to ("Синица большая" to 1),
        )
        for ((phrase, expected) in drivingChecks) {
            val dr = parser.parseHypotheses(listOf(SpeechHypothesis(phrase)))
            assertEquals("Unified parser must produce exactly 1 row for '$phrase', got ${dr.items}", 1, dr.items.size)
            assertEquals("Wrong species for '$phrase'", expected.first, dr.items[0].matchedTaxon?.ru)
            assertEquals("Wrong count for '$phrase'", expected.second, dr.items[0].count.value)
        }
        // Known mishearings / ungrammatical ASR variants must surface Синица большая as top candidate, NOT auto-add blindly.
        for (badPhrase in listOf("больше синица две штуки", "большая синицы две")) {
            val mishearing = parser.parseHypotheses(listOf(SpeechHypothesis(badPhrase)))
            assertEquals("Expected a single correction for $badPhrase", 1, mishearing.items.size)
            assertEquals("Синица большая", mishearing.items[0].candidates.firstOrNull()?.taxon?.ru)
            assertFalse(mishearing.items[0].isReadyToSave())
        }

        println(
            "FULL_CATALOG_SUMMARY: total=${rows.size}, inRussia=${russiaRows.size}, covered=${index.stats.coveredSpecies} (${index.stats.coveragePercent}%), " +
                "forms=${index.stats.generatedFormsCount}, aliases=${index.stats.aliasCount}, conflicts=${index.stats.conflictCount}, " +
                "buildMs=$buildMs, avgMs=${"%.2f".format(avgMs)}, maxMs=$maxMs, multiMs=${multiReport.elapsedMs}, " +
                "fails=[canon=${canonicalFailures.size}, before=${countBeforeFailures.size}, after=${countAfterFailures.size}, " +
                "yo=${yoFailures.size}, hyphen=${hyphenFailures.size}, order=${wordOrderFailures.size}, alias=${aliasFailures.size}]"
        )
    }
}

