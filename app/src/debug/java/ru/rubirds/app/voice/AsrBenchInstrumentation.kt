package ru.rubirds.app.voice

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import java.io.File
import org.json.JSONObject
import org.json.JSONArray
import ru.rubirds.app.data.local.TaxonEntity

/** Run with adb am instrument -w on the isolated debug package. No microphone or network. */
class AsrBenchInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val status = Bundle()
        val code = runCatching { runBenchmark(); Activity.RESULT_OK }.getOrElse { e ->
            status.putString("failure", e.stackTraceToString())
            Activity.RESULT_CANCELED
        }
        finish(code, status)
    }

    private fun runBenchmark() {
        val app = targetContext
        val samples = File(app.filesDir, "asr-bench").listFiles { p -> p.isFile && p.extension == "pcm" }.orEmpty().sortedBy { it.name }
        require(samples.isNotEmpty())
        val catalog = JSONObject(File(app.filesDir, "asr-bench/catalog.json").readText()).getJSONArray("birds")
        val taxa = (0 until catalog.length()).mapNotNull { i ->
            val t = catalog.getJSONObject(i)
            val name = t.getString("name").substringBefore(" (")
            if (t.optBoolean("isHybridOnly")) null else TaxonEntity(t.getString("code"), "", false, true, name, "",
                VoiceTextNormalizer.normalize(name), "", "", "", 0, null)
        }
        val index = VoiceDictionaryIndex(taxa, VoiceResourceLoader.loadAliases(app), VoiceResourceLoader.loadRecognitionErrors(app))
        val parser = VoiceObservationParser(index, automatic = true)
        val outfile = File(app.filesDir, "asr-bench/result.jsonl")
        outfile.bufferedWriter().use { out ->
            for (engine in listOf(TinyAsrSpeechRecognitionEngine(app), VoskSpeechRecognitionEngine(app))) engine.use {
                val cold = SystemClock.elapsedRealtimeNanos()
                engine.initialize()
                val coldMs = (SystemClock.elapsedRealtimeNanos() - cold) / 1e6
                for (file in samples) {
                    var firstPartialMs: Double? = null
                    var firstCommitMs: Double? = null
                    var firstPartialAudioMs: Double? = null
                    val final = mutableListOf<String>()
                    val start = SystemClock.elapsedRealtimeNanos()
                    var audioMs = 0.0
                    engine.open().use { session ->
                        val raw = ByteArray(3200)
                        val pcm = ShortArray(raw.size / 2)
                        file.inputStream().buffered().use { input ->
                            while (true) {
                                val n = input.read(raw)
                                if (n < 0) break
                                check(n % 2 == 0)
                                for (i in 0 until n / 2) {
                                    pcm[i] = ((raw[i * 2].toInt() and 255) or (raw[i * 2 + 1].toInt() shl 8)).toShort()
                                }
                                val frame = session.push(pcm, n / 2)
                                audioMs += n / 32.0
                                if (firstPartialMs == null && frame.partial.isNotBlank()) {
                                    firstPartialMs = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                                    firstPartialAudioMs = audioMs
                                }
                                if (firstCommitMs == null && frame.finalHypotheses.isNotEmpty())
                                    firstCommitMs = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                                frame.finalHypotheses.firstOrNull()?.text?.let(final::add)
                            }
                        }
                        session.finish().finalHypotheses.firstOrNull()?.text?.let(final::add)
                    }
                    val decodeMs = (SystemClock.elapsedRealtimeNanos() - start) / 1e6
                    val transcript = final.joinToString(" ")
                    val parsed = parser.parse(transcript)
                    val observations = JSONArray()
                    parsed.items.filter { it.isReadyToSave() }.forEach {
                        observations.put(JSONObject().put("code", it.matchedTaxon?.code).put("count", it.count.value))
                    }
                    out.appendLine(JSONObject().put("engine", engine.modelVersion).put("sample", file.name)
                        .put("cold_ms", coldMs).put("decode_ms", decodeMs)
                        .put("first_partial_cpu_ms", firstPartialMs).put("first_partial_audio_ms", firstPartialAudioMs)
                        .put("first_commit_cpu_ms", firstCommitMs).put("audio_ms", audioMs)
                        .put("transcript", transcript).put("normalized", VoiceTextNormalizer.normalize(transcript))
                        .put("observations", observations).toString())
                    out.flush()
                }
            }
        }
    }
}
