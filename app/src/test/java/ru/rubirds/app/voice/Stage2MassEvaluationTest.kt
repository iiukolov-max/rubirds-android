package ru.rubirds.app.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.util.TextNormalize
import java.io.File
import java.util.Locale

class Stage2MassEvaluationTest {

    private data class CatStats(
        var total: Int = 0,
        var fullMatch: Int = 0,
        var top1SpeciesOk: Int = 0,
        var countExactOk: Int = 0,
        var falseAutoAdd: Int = 0,
        var askedClarification: Int = 0,
        var unrecognized: Int = 0,
        var totalMs: Double = 0.0,
        var maxMs: Double = 0.0,
    )

    private fun canAutoAdd(item: VoiceParsedItem): Boolean =
        item.matchedTaxon != null &&
            !item.isAmbiguous &&
            item.tier == VoiceConfidenceTier.HIGH &&
            item.count.kind == VoiceCountKind.EXACT &&
            item.count.value != null &&
            !item.count.needsConfirmation &&
            item.count.value in 1..RussianNumberParser.MAX_ALLOWED_COUNT

    @Test
    fun evaluate25967IndependentPhrasesAndWriteReport() {
        val catStream = javaClass.classLoader?.getResourceAsStream("voice/ru_birds_catalog.json")
            ?: error("Missing ru_birds_catalog.json")
        val catJson = Json.parseToJsonElement(catStream.bufferedReader(Charsets.UTF_8).use { it.readText() }).jsonObject
        val species = catJson["birds"]!!.jsonArray.mapNotNull { el ->
            val o = el.jsonObject
            if (o["isHybridOnly"]!!.jsonPrimitive.boolean) return@mapNotNull null
            val ru = o["name"]!!.jsonPrimitive.content.substringBefore(" (").trim()
            if (ru.isBlank()) return@mapNotNull null
            TaxonEntity(
                code = o["code"]!!.jsonPrimitive.content,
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
        }

        val aliasesFile = File("src/main/assets/voice/voice_species_aliases.json")
        val aliases = if (aliasesFile.exists()) {
            Json.parseToJsonElement(aliasesFile.readText(Charsets.UTF_8)).jsonObject.entries.associate { (k, v) ->
                k to v.jsonArray.map { it.jsonPrimitive.content }
            }
        } else emptyMap()

        val errorsFile = File("src/main/assets/voice/voice_recognition_errors.json")
        val errors = if (errorsFile.exists()) {
            Json.parseToJsonElement(errorsFile.readText(Charsets.UTF_8)).jsonObject.entries.associate { (k, v) ->
                k to v.jsonPrimitive.content
            }
        } else emptyMap()

        val index = VoiceDictionaryIndex(species, aliases, errors)
        val parser = VoiceObservationParser(index)

        fun readFixture(name: String): List<String> =
            checkNotNull(javaClass.classLoader?.getResourceAsStream("voice/stage2/$name")) {
                "Missing Stage 2 fixture $name"
            }.bufferedReader(Charsets.UTF_8).use { it.readLines().filter(String::isNotBlank) }
        val lines = readFixture("index.txt").flatMap(::readFixture)
        assertTrue("Expected >= 20000 phrases, got ${lines.size}", lines.size >= 20000)

        val stats = linkedMapOf<String, CatStats>()
        val failuresCsv = StringBuilder("category,phrase,expected_codes,expected_counts,got_summary,reason\n")
        val failureSamples = mutableListOf<String>()

        for (line in lines) {
            val parts = line.split('\t')
            if (parts.size < 6) continue
            val cat = parts[0]
            val phrase = parts[1]
            val expCodes = parts[2].split(',').filter { it.isNotBlank() }
            val expCounts = parts[3].split(',').filter { it.isNotBlank() }.mapNotNull { it.toIntOrNull() }
            val expectAuto = parts[4] == "true"

            val st = stats.getOrPut(cat) { CatStats() }
            st.total++

            val t0 = System.nanoTime()
            val report = parser.parse(phrase)
            val ms = (System.nanoTime() - t0) / 1_000_000.0
            st.totalMs += ms
            if (ms > st.maxMs) st.maxMs = ms

            val items = report.items
            if (items.isEmpty()) {
                st.unrecognized++
                if (expectAuto) {
                    if (failureSamples.size < 40) failureSamples += "[$cat] '$phrase' -> UNRECOGNIZED"
                    failuresCsv.append("\"$cat\",\"${phrase.replace("\"", "\"\"")}\",\"${parts[2]}\",\"${parts[3]}\",\"UNRECOGNIZED\",\"empty\"\n")
                }
                continue
            }

            val anyAuto = items.any { canAutoAdd(it) }
            val anyNeedsClarif = items.any { !canAutoAdd(it) }
            if (anyNeedsClarif) st.askedClarification++

            if (cat == "canonical_nocount") {
                // Under the new spec, species without count explicitly defaults to DEFAULT_ONE = 1 (ready to save).
                val ok = items.size == 1 &&
                    items[0].count.kind == VoiceCountKind.DEFAULT_ONE &&
                    items[0].count.value == 1 &&
                    items[0].isReadyToSave() &&
                    items[0].matchedTaxon?.code == expCodes.firstOrNull()
                if (ok) st.fullMatch++ else st.falseAutoAdd++
                if (items.firstOrNull()?.count?.value == 1) st.countExactOk++
                continue
            }
            if (cat == "ambiguous" || cat == "invalid_commands") {
                if (anyAuto) {
                    st.falseAutoAdd++
                    if (failureSamples.size < 40) failureSamples += "[$cat] '$phrase' -> FALSE_AUTO_ADD ${items.map { "${it.matchedTaxon?.ru}:${it.count.value}" }}"
                    failuresCsv.append("\"$cat\",\"${phrase.replace("\"", "\"\"")}\",\"${parts[2]}\",\"${parts[3]}\",\"${items.joinToString("|") { "${it.matchedTaxon?.code}:${it.count.value}" }}\",\"false_auto_add\"\n")
                } else {
                    st.fullMatch++
                }
                if (expCounts.isNotEmpty() && items.firstOrNull()?.count?.value == expCounts.first()) {
                    st.countExactOk++
                }
                continue
            }

            val gotTop1 = items.map { it.candidates.firstOrNull()?.taxon?.code }
            val gotCounts = items.map { it.count.value }

            val speciesOk = gotTop1 == expCodes
            val countsOk = expCounts.isEmpty() || gotCounts == expCounts
            if (speciesOk) st.top1SpeciesOk++
            if (countsOk) st.countExactOk++

            if (expectAuto && anyAuto && !speciesOk) {
                st.falseAutoAdd++
            }

            if (speciesOk && countsOk) {
                st.fullMatch++
            } else {
                val summary = items.joinToString("|") { "${it.candidates.firstOrNull()?.taxon?.code}:${it.count.value}:${it.tier}" }
                if (failureSamples.size < 60) {
                    failureSamples += "[$cat] '$phrase' -> exp=${expCodes.zip(expCounts)} got=$summary"
                }
                failuresCsv.append("\"$cat\",\"${phrase.replace("\"", "\"\"")}\",\"${parts[2]}\",\"${parts[3]}\",\"$summary\",\"mismatch\"\n")
            }
        }

        val outDir = File("build/reports/voice/stage2")
        outDir.mkdirs()
        File(outDir, "stage2_failures.csv").writeText(failuresCsv.toString(), Charsets.UTF_8)

        val md = StringBuilder()
        md.appendLine("# Stage 2 — Массовая оценка голосового парсера RU-BIRDS")
        md.appendLine()
        md.appendLine("- **Каталог:** ${species.size} видов (без 1 hybrid-only)")
        md.appendLine("- **Всего тестовых фраз:** ${lines.size}")
        md.appendLine("- **Словоформ в индексе:** ${index.stats.generatedFormsCount}")
        md.appendLine("- **Алиасов привязано:** ${index.stats.aliasCount}")
        md.appendLine("- **Конфликтов алиасов:** ${index.stats.conflictCount}")
        md.appendLine()
        md.appendLine("> Примечание: это синтетические **текстовые** тесты парсера. Реальные испытания микрофона на устройстве (шум, ветер, разные голоса/движки) не выполнялись и не объединяются с этими показателями.")
        md.appendLine()
        md.appendLine("| Категория | Фраз | Полное совп. % | Top-1 вид % | Точное кол-во % | Ложн. автодобав. % | Уточнение % | Нераспозн. % | Avg / Max ms |")
        md.appendLine("|---|---:|---:|---:|---:|---:|---:|---:|---:|")
        for ((cat, s) in stats) {
            fun pct(x: Int) = String.format(Locale.US, "%.2f%%", (x * 100.0) / s.total.coerceAtLeast(1))
            val avg = s.totalMs / s.total.coerceAtLeast(1)
            md.appendLine(
                "| `$cat` | ${s.total} | ${pct(s.fullMatch)} | ${pct(s.top1SpeciesOk)} | ${pct(s.countExactOk)} | ${pct(s.falseAutoAdd)} | ${pct(s.askedClarification)} | ${pct(s.unrecognized)} | ${String.format(Locale.US, "%.3f / %.1f", avg, s.maxMs)} |"
            )
        }
        md.appendLine()
        md.appendLine("## Примеры неуспешных фраз (первые 40)")
        md.appendLine()
        if (failureSamples.isEmpty()) {
            md.appendLine("Неуспешных фраз не зафиксировано.")
        } else {
            failureSamples.take(40).forEach { md.appendLine("- $it") }
        }
        File(outDir, "STAGE2_VOICE_REPORT.md").writeText(md.toString(), Charsets.UTF_8)
        println(md.toString())
    }
}
