package ru.rubirds.app.voice

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import ru.rubirds.app.data.local.TaxonEntity
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * Debug-only end-to-end audio pipeline test.
 * Feeds real 16 kHz PCM recordings of Russian speech into the production OfflineMicrophone ->
 * TinyAsrSpeechRecognitionEngine -> SmartVoiceLoop ->
 * VoiceCommandExecutor -> parser -> in-memory storage / recording TTS pipeline.
 * The engine uses the same files with airplane mode / no network.
 */
class VoicePipelineInstrumentation : Instrumentation() {
    private val activeCaptures = AtomicInteger(0)
    private val maxCaptures = AtomicInteger(0)
    private val sessionSeq = AtomicInteger(100)
    private var liveEngine: String? = null

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        liveEngine = arguments?.getString("live_engine")
        start()
    }

    override fun onStart() {
        val status = Bundle()
        val code = runCatching {
            val requestedEngine = liveEngine
            if (requestedEngine == null) runAll() else status.putString("live_capture", captureLivePhrase(requestedEngine))
            Activity.RESULT_OK
        }.getOrElse { err ->
            status.putString("failure", err.stackTraceToString())
            Activity.RESULT_CANCELED
        }
        finish(code, status)
    }

    private fun captureLivePhrase(name: String): String = runBlocking {
        val app = targetContext
        require(name == "tinyasr") { "Unknown live engine: $name" }
        val engine = TinyAsrSpeechRecognitionEngine(app)
        try {
            val result = OfflineMicrophone().listen(engine)
            val text = result.frame.finalHypotheses.firstOrNull()?.text.orEmpty()
            val report = JSONObject().put("engine", name).put("samples", result.samples)
                .put("rmsPeak", result.rmsPeak).put("reason", result.endReason.label).put("text", text)
            check(result.samples > 0 && text.isNotBlank()) { report.toString() }
            report.toString()
        } finally {
            engine.close()
        }
    }

    private class Timeline {
        private val items = Collections.synchronizedList(mutableListOf<String>())
        fun add(value: String) { items += value }
        fun snapshot(): List<String> = synchronized(items) { items.toList() }
    }

    private class SimClock(var nowMs: Long = 0L) : MicClock {
        override fun nowMs(): Long = nowMs
    }

    private class PcmQueue(
        private val files: List<File>,
        private val frameSamples: Int,
        private val timeline: Timeline,
        private val simClock: SimClock?,
        private val sleepPerFrameMs: Long,
        private val active: AtomicInteger,
        private val maxActive: AtomicInteger,
    ) {
        var fileIndex = 0
        var currentBytes: ByteArray? = null
        var bytePos = 0
        var framesRead = 0L
        var exhausted = false

        @Synchronized
        fun nextFrame(buffer: ShortArray, offset: Int, size: Int): Int {
            while (true) {
                val bytes = currentBytes
                if (bytes == null || bytePos >= bytes.size) {
                    if (fileIndex >= files.size) {
                        exhausted = true
                        return -1
                    }
                    val file = files[fileIndex++]
                    currentBytes = file.readBytes()
                    bytePos = 0
                    timeline.add("FILE_START:${file.name}")
                    if (currentBytes!!.isEmpty()) continue
                    continue
                }
                val n = minOf(size, (bytes.size - bytePos) / 2)
                for (i in 0 until n) {
                    val lo = bytes[bytePos + i * 2].toInt() and 255
                    val hi = bytes[bytePos + i * 2 + 1].toInt()
                    buffer[offset + i] = (lo or (hi shl 8)).toShort()
                }
                bytePos += n * 2
                framesRead++
                if (sleepPerFrameMs > 0L) Thread.sleep(sleepPerFrameMs)
                if (simClock != null) simClock.nowMs += n * 1000L / 16000L
                if (bytePos >= bytes.size) timeline.add("FILE_END:${files[fileIndex - 1].name}")
                return n
            }
        }
    }

    private inner class QueuePcmSource(
        private val queue: PcmQueue,
        private val timeline: Timeline,
    ) : PcmFrameSource {
        override val name = "FilePcmSource"
        private var counted = false
        private var released = false
        override fun start() {
            counted = true
            val now = activeCaptures.incrementAndGet()
            maxCaptures.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            timeline.add("CAPTURE_START")
        }
        override fun read(buffer: ShortArray, offset: Int, size: Int): Int =
            queue.nextFrame(buffer, offset, size)
        override fun stop() { release() }
        override fun release() {
            if (released) return
            released = true
            if (counted) {
                counted = false
                activeCaptures.decrementAndGet()
                timeline.add("CAPTURE_STOP")
            }
        }
    }

    private class MemoryBackend : VoiceObservationBackend {
        val rows = mutableListOf<VoiceCardObs>()
        private var seq = 0
        override suspend fun getCardObservations(cardLocalId: String): List<VoiceCardObs> = rows.toList()
        override suspend fun addOrIncrementConfirmed(cardLocalId: String, taxon: TaxonEntity, delta: Int): VoiceSaveResult {
            val idx = rows.indexOfFirst { it.taxonCode == taxon.code }
            if (idx >= 0) {
                val prev = rows[idx]
                val updated = prev.copy(count = prev.count + delta)
                rows[idx] = updated
                return VoiceSaveResult.Success(updated.localObsId, taxon.code, taxon.ru, prev.count, updated.count, VoiceOperationType.INCREMENT)
            }
            val row = VoiceCardObs("obs${seq++}", taxon.code, taxon.ru, delta, rows.size)
            rows += row
            return VoiceSaveResult.Success(row.localObsId, taxon.code, taxon.ru, 0, delta, VoiceOperationType.ADD_NEW)
        }
        override suspend fun replaceCountConfirmed(cardLocalId: String, obs: VoiceCardObs, newCount: Int): VoiceSaveResult {
            val idx = rows.indexOfFirst { it.localObsId == obs.localObsId }
            if (idx < 0) return VoiceSaveResult.Failure("not found")
            val prev = rows[idx]
            val updated = prev.copy(count = newCount)
            rows[idx] = updated
            return VoiceSaveResult.Success(updated.localObsId, updated.taxonCode, updated.ruName, prev.count, newCount, VoiceOperationType.REPLACE)
        }
        override suspend fun undoRecordConfirmed(record: VoiceOperationRecord): Boolean = false
    }

    private class RecordingSpeaker(
        private val timeline: Timeline,
        private val delayMs: Long,
    ) : VoiceTtsSpeaker {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val spoken: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override fun speak(text: String, sessionToken: Int, isSessionValid: (Int) -> Boolean, onFinished: () -> Unit) {
            spoken += text
            timeline.add("TTS_START:$text")
            scope.launch {
                delay(delayMs)
                timeline.add("TTS_END:$text")
                onFinished()
            }
        }
        override fun stop() { timeline.add("TTS_STOP") }
        override fun shutdown() { scope.cancel() }
    }

    private data class ExpectedRow(val code: String?, val ruContains: String, val count: Int)
    private data class ScenarioSpec(
        val name: String,
        val files: List<String>,
        val stopAfter: Int,
        val expected: List<ExpectedRow>,
        val expectedTts: Int = 1,
        val expectSilenceTimeoutFirst: Boolean = false,
        val config: OfflineMicConfig = OfflineMicConfig(),
    )

    private data class CatalogData(
        val catalog: List<TaxonEntity>,
        val index: VoiceDictionaryIndex,
    )

    // Emulates a loaded regional checklist: the most probable woodpecker/species get context bonuses.
    private val regionalFrequency = mapOf(
        "19350" to 30.0,
        "36375" to 50.0,
        "36410" to 20.0,
        "39340" to 10.0,
        "37300" to 15.0,
    )
    private val regionalCodes = regionalFrequency.keys

    private fun loadCatalog(app: android.content.Context, dir: File): CatalogData {
        val birds = JSONObject(File(dir, "catalog.json").readText()).getJSONArray("birds")
        val taxa = (0 until birds.length()).mapNotNull { i ->
            val t = birds.getJSONObject(i)
            if (t.optBoolean("isHybridOnly")) return@mapNotNull null
            val name = t.getString("name")
            TaxonEntity(
                t.getString("code"), "", false, true, name, "",
                VoiceTextNormalizer.normalize(name), "", "", "", 0, null,
            )
        }
        val index = VoiceDictionaryIndex(taxa, VoiceResourceLoader.loadAliases(app), VoiceResourceLoader.loadRecognitionErrors(app))
        return CatalogData(taxa, index)
    }

    private fun parserFor(catalogData: CatalogData): VoiceObservationParser =
        VoiceObservationParser(catalogData.index, automatic = true, regionalFrequency = regionalFrequency)

    private fun checkTimeline(timeline: List<String>) {
        var ttsActive = 0
        for (item in timeline) {
            when {
                item.startsWith("TTS_START:") -> ttsActive++
                item.startsWith("TTS_END:") -> ttsActive = maxOf(0, ttsActive - 1)
                item == "CAPTURE_START" && ttsActive > 0 -> error("Microphone capture started while TTS is speaking: $timeline")
            }
        }
    }

    private suspend fun runScenario(
        app: android.content.Context,
        catalogData: CatalogData,
        engine: SpeechRecognitionEngine,
        spec: ScenarioSpec,
        dir: File,
        grammar: List<String>,
    ): String {
        val timeline = Timeline()
        val backend = MemoryBackend()
        val speaker = RecordingSpeaker(timeline, delayMs = 60L)
        val token = sessionSeq.incrementAndGet()
        VoiceDiag.activeSessionId = token
        val executor = VoiceCommandExecutor(
            backend = backend,
            draftStore = VoiceDraftStore(),
            journal = VoiceOperationJournal(),
            ttsSpeaker = speaker,
            automatic = true,
        )
        val clock = SimClock()
        val files = spec.files.map { File(dir, it).also { f -> require(f.isFile) { "Missing PCM ${f.absolutePath}" } } }
        val queue = PcmQueue(files, 1600, timeline, clock, sleepPerFrameMs = 0L, active = activeCaptures, maxActive = maxCaptures)
        lateinit var micRef: OfflineMicrophone
        val mic = OfflineMicrophone(
            config = spec.config,
            sourceFactory = { QueuePcmSource(queue, timeline) },
            clock = clock,
        )
        micRef = mic
        val transcripts = mutableListOf<String>()
        val emptyReasons = mutableListOf<String>()
        val parser = parserFor(catalogData)
        val loop = SmartVoiceLoop(
            mic = mic,
            grammarProvider = { grammar },
            onBeforeListen = { round ->
                timeline.add("LISTEN_START:${round + 1}")
                executor.markListening()
            },
            onEmptyPhrase = { heard ->
                emptyReasons += heard.endReason.label
                timeline.add("EMPTY:${heard.endReason.label}/${heard.engineReason}")
                if (heard.endReason == PhraseEndReason.STREAM_END) {
                    throw IllegalStateException("Unexpected end of PCM before expected ${spec.stopAfter} phrases; transcripts=$transcripts")
                }
            },
            onPhrase = onPhrase@{ phrase, round ->
                transcripts += phrase.transcript
                timeline.add("PHRASE#$round:${phrase.transcript}|${phrase.endReason.label}")
                val result = executor.processUtterance(
                    cardLocalId = "card-${engine.engineId}",
                    engineName = engine.modelVersion,
                    hypotheses = phrase.hypotheses,
                    parser = parser,
                    catalog = catalogData.catalog,
                    regionalCodes = regionalCodes,
                    sessionToken = token,
                    isSessionValid = { it == token },
                    handsFreeSpeak = true,
                    deliveryKey = "$token:$round",
                )
                if (result.state == VoiceDialogState.SPEAKING) {
                    val finished = executor.awaitSpeech(15_000L)
                    timeline.add("TTS_AWAIT:$finished")
                    if (!finished) throw IllegalStateException("TTS wait timed out for phrase '${phrase.transcript}'")
                }
                timeline.add("ROUND_END#$round:${result.state}:${result.notice}:${result.pendingCount}")
                round < spec.stopAfter
            },
        )
        withTimeout(60_000L) {
            loop.run(engine) { true }
        }
        timeline.add("LOOP_DONE")

        // assertions
        val rows = backend.rows.map { Triple(it.taxonCode, it.ruName, it.count) }
        if (rows.size != spec.expected.size) {
            error("Rows mismatch: expected ${spec.expected}, got $rows; transcripts=$transcripts")
        }
        for (i in spec.expected.indices) {
            val e = spec.expected[i]
            val r = rows[i]
            if (e.code != null && r.first != e.code) error("Row #$i code mismatch: expected ${e.code}, got $r; transcripts=$transcripts")
            if (!r.second.lowercase().contains(e.ruContains.lowercase())) error("Row #$i name mismatch: expected contains '${e.ruContains}', got $r")
            if (r.third != e.count) error("Row #$i count mismatch: expected ${e.count}, got $r; transcripts=$transcripts")
        }
        val spoken = speaker.spoken.toList()
        if (spoken.size != spec.expectedTts) error("TTS count mismatch: expected ${spec.expectedTts}, got $spoken; transcripts=$transcripts")
        for (i in spec.expected.indices) {
            val e = spec.expected[i]
            val expectedName = rows[i].second.lowercase()
            val expectedCount = when (e.count) { 1 -> "один"; 2 -> "два"; 3 -> "три"; else -> e.count.toString() }
            if (i < spoken.size) {
                val text = spoken[i].lowercase()
                if (!text.contains(expectedName.substringBefore(" (").trim()) && !text.contains(e.ruContains.lowercase())) {
                    error("TTS #$i does not mention species '${e.ruContains}': '$text'")
                }
                if (!text.contains(expectedCount)) error("TTS #$i does not mention count '$expectedCount': '$text'")
            }
        }
        if (spec.expectSilenceTimeoutFirst) {
            if (emptyReasons.none { it == PhraseEndReason.NO_SPEECH_TIMEOUT.label }) {
                error("Expected no_speech_timeout before phrase; emptyReasons=$emptyReasons timeline=${timeline.snapshot()}")
            }
            if (spoken.isNotEmpty() && transcripts.isEmpty()) error("Silence must not produce TTS")
        }
        checkTimeline(timeline.snapshot())
        speaker.shutdown()
        return JSONObject()
            .put("scenario", spec.name)
            .put("engine", engine.engineId)
            .put("status", "PASS")
            .put("grammarWords", grammar.size)
            .put("transcripts", JSONArray(transcripts))
            .put("rows", JSONArray(rows.map { JSONArray().put(it.first).put(it.second).put(it.third) }))
            .put("spoken", JSONArray(spoken))
            .put("empty", JSONArray(emptyReasons))
            .put("timeline", JSONArray(timeline.snapshot()))
            .toString()
    }

    private suspend fun runFinishScenario(
        app: android.content.Context,
        catalogData: CatalogData,
        engine: SpeechRecognitionEngine,
        dir: File,
        grammar: List<String>,
    ): String {
        val timeline = Timeline()
        val backend = MemoryBackend()
        val speaker = RecordingSpeaker(timeline, delayMs = 60L)
        val token = sessionSeq.incrementAndGet()
        VoiceDiag.activeSessionId = token
        val executor = VoiceCommandExecutor(backend, VoiceDraftStore(), VoiceOperationJournal(), speaker, automatic = true)
        val clock = SimClock()
        val files = listOf(File(dir, "big_tit.pcm"))
        val queue = PcmQueue(files, 1600, timeline, simClock = null, sleepPerFrameMs = 100L, active = activeCaptures, maxActive = maxCaptures)
        val mic = OfflineMicrophone(
            config = OfflineMicConfig(),
            sourceFactory = { QueuePcmSource(queue, timeline) },
            clock = SystemMicClock,
        )
        val transcripts = mutableListOf<String>()
        val endReasons = mutableListOf<String>()
        val parser = parserFor(catalogData)
        val loop = SmartVoiceLoop(
            mic = mic,
            grammarProvider = { grammar },
            onBeforeListen = { round -> timeline.add("LISTEN_START:${round + 1}"); executor.markListening() },
            onEmptyPhrase = { heard -> timeline.add("EMPTY:${heard.endReason.label}") },
            onPhrase = { phrase, round ->
                transcripts += phrase.transcript
                endReasons += phrase.endReason.label
                timeline.add("PHRASE#$round:${phrase.transcript}|${phrase.endReason.label}")
                val result = executor.processUtterance(
                    cardLocalId = "card-finish",
                    engineName = engine.modelVersion,
                    hypotheses = phrase.hypotheses,
                    parser = parser,
                    catalog = catalogData.catalog,
                    regionalCodes = regionalCodes,
                    sessionToken = token,
                    isSessionValid = { it == token },
                    handsFreeSpeak = true,
                    deliveryKey = "$token:$round",
                )
                if (result.state == VoiceDialogState.SPEAKING) executor.awaitSpeech(15_000L)
                timeline.add("ROUND_END#$round:${result.state}")
                true
            },
        )
        withTimeout(20_000L) {
            val job = launch(Dispatchers.Default) { loop.run(engine) { true } }
            delay(1_650L)
            timeline.add("REQUEST_FINISH")
            loop.requestFinish()
            withTimeout(12_000L) { job.join() }
        }
        timeline.add("LOOP_DONE")
        val rows = backend.rows.map { Triple(it.taxonCode, it.ruName, it.count) }
        if (rows.size != 1 || rows.single().first != "36375" || rows.single().third != 1) {
            error("Finish lost or duplicated last phrase: rows=$rows transcripts=$transcripts timeline=${timeline.snapshot()}")
        }
        if (speaker.spoken.size != 1) error("Finish expected one TTS confirmation, got ${speaker.spoken}")
        if (transcripts.size != 1) error("Finish expected exactly one processed phrase, got $transcripts")
        checkTimeline(timeline.snapshot())
        speaker.shutdown()
        return JSONObject()
            .put("scenario", "finish_request")
            .put("engine", engine.engineId)
            .put("status", "PASS")
            .put("transcripts", JSONArray(transcripts))
            .put("endReasons", JSONArray(endReasons))
            .put("rows", JSONArray(rows.map { JSONArray().put(it.first).put(it.second).put(it.third) }))
            .put("spoken", JSONArray(speaker.spoken.toList()))
            .put("timeline", JSONArray(timeline.snapshot()))
            .toString()
    }

    private suspend fun runCancelAndRestartScenario(
        app: android.content.Context,
        catalogData: CatalogData,
        engine: SpeechRecognitionEngine,
        dir: File,
        grammar: List<String>,
    ): String {
        val timeline = Timeline()
        val backend = MemoryBackend()
        val speaker = RecordingSpeaker(timeline, delayMs = 60L)
        val token = sessionSeq.incrementAndGet()
        VoiceDiag.activeSessionId = token
        val executor = VoiceCommandExecutor(backend, VoiceDraftStore(), VoiceOperationJournal(), speaker, automatic = true)
        val parser = parserFor(catalogData)
        val files = listOf(File(dir, "big_tit.pcm"))
        val queue = PcmQueue(files, 1600, timeline, simClock = null, sleepPerFrameMs = 100L, active = activeCaptures, maxActive = maxCaptures)
        val mic = OfflineMicrophone(OfflineMicConfig(), { QueuePcmSource(queue, timeline) }, SystemMicClock)
        val loop = SmartVoiceLoop(
            mic = mic,
            grammarProvider = { grammar },
            onBeforeListen = { executor.markListening() },
            onEmptyPhrase = { },
            onPhrase = { phrase, round ->
                executor.processUtterance(
                    cardLocalId = "card-cancel",
                    engineName = engine.modelVersion,
                    hypotheses = phrase.hypotheses,
                    parser = parserFor(catalogData),
                    catalog = catalogData.catalog,
                    regionalCodes = regionalCodes,
                    sessionToken = token,
                    isSessionValid = { it == token },
                    handsFreeSpeak = true,
                    deliveryKey = "$token:$round",
                )
                if (executor.dialogState.value == VoiceDialogState.SPEAKING) executor.awaitSpeech(15_000L)
                true
            },
        )
        withTimeout(10_000L) {
            val job = launch(Dispatchers.Default) { loop.run(engine) { true } }
            delay(1_350L)
            timeline.add("REQUEST_CANCEL")
            mic.requestCancel()
            job.cancelAndJoin()
        }
        timeline.add("LOOP_DONE")
        delay(150L)
        if (backend.rows.isNotEmpty()) error("Cancel must discard current phrase, saved rows=${backend.rows}")
        if (speaker.spoken.isNotEmpty()) error("Cancel must not speak, spoken=${speaker.spoken}")
        if (activeCaptures.get() != 0) error("Cancel must release microphone, activeCaptures=${activeCaptures.get()}")
        if (mic.state.value !is SpeechEngineState.Idle) error("Mic state after cancel is not Idle: ${mic.state.value}")

        // Restart on the same engine after cancel.
        val restart = runScenario(
            app, catalogData, engine,
            ScenarioSpec("restart_after_cancel", listOf("big_tit.pcm"), 1, listOf(ExpectedRow("36375", "синица", 1))),
            dir, grammar,
        )
        speaker.shutdown()
        return JSONObject()
            .put("scenario", "cancel_discard_and_restart")
            .put("engine", engine.engineId)
            .put("status", "PASS")
            .put("restart", JSONObject(restart))
            .put("timeline", JSONArray(timeline.snapshot()))
            .toString()
    }

    private suspend fun runAudioRecordSmoke(
        app: android.content.Context,
        catalogData: CatalogData,
        engine: SpeechRecognitionEngine,
        grammar: List<String>,
    ): String {
        val mic = OfflineMicrophone(
            config = OfflineMicConfig(noSpeechTimeoutMs = 1_500L, silenceAfterSpeechMs = 1_000L, maxPhraseMs = 3_000L),
            clock = SystemMicClock,
        )
        val token = sessionSeq.incrementAndGet()
        VoiceDiag.activeSessionId = token
        val res = withTimeoutOrNull(8_000L) {
            val deferred = async(Dispatchers.Default) {
                runCatching { mic.listen(engine, RecognitionOptions(grammar = grammar)) }
            }
            delay(1_300L)
            mic.requestFinish()
            deferred.await()
        }
        return if (res == null) {
            JSONObject().put("scenario", "audiorecord_smoke").put("engine", engine.engineId)
                .put("status", "TIMEOUT").put("message", "AudioRecord listen did not stop in 8s").toString()
        } else {
            val outcome = res.getOrElse { err ->
                return JSONObject().put("scenario", "audiorecord_smoke").put("engine", engine.engineId)
                    .put("status", "ERROR").put("message", "${err.javaClass.simpleName}: ${err.message}").toString()
            }
            JSONObject().put("scenario", "audiorecord_smoke").put("engine", engine.engineId)
                .put("status", "PASS")
                .put("endReason", outcome.endReason.label)
                .put("engineReason", outcome.engineReason)
                .put("samples", outcome.samples)
                .put("durationMs", outcome.durationMs)
                .put("rmsPeak", outcome.rmsPeak)
                .put("speechDetected", outcome.speechDetected)
                .toString()
        }
    }

    private fun runAll() {
        val app = targetContext
        val dir = File(app.filesDir, "asr-bench/pipeline").apply { mkdirs() }
        val report = File(dir, "result.txt").bufferedWriter()
        val failures = mutableListOf<String>()
        try {
            val catalogData = loadCatalog(app, dir)
            val specs = listOf(
                ScenarioSpec("big_tit", listOf("big_tit.pcm"), 1, listOf(ExpectedRow("36375", "синица", 1))),
                ScenarioSpec("three_big_tits", listOf("three_big_tits.pcm"), 1, listOf(ExpectedRow("36375", "синица", 3))),
                ScenarioSpec("dyatel_two", listOf("dyatel_two.pcm"), 1, listOf(ExpectedRow("19350", "дятел", 2))),
                ScenarioSpec(
                    "sequence_three_phrases", listOf("snegir.pcm", "galka.pcm", "dyatel_two.pcm"), 3,
                    listOf(ExpectedRow("39340", "снегирь", 1), ExpectedRow("37300", "галка", 1), ExpectedRow("19350", "дятел", 2)),
                    expectedTts = 3,
                ),
                ScenarioSpec(
                    "multi_species_one_phrase", listOf("galka_i_snegir.pcm"), 1,
                    listOf(ExpectedRow("37300", "галка", 1), ExpectedRow("39340", "снегирь", 1)),
                    expectedTts = 1,
                ),
                ScenarioSpec(
                    "long_silence_then_phrase", listOf("silence_9s.pcm", "snegir.pcm"), 1,
                    listOf(ExpectedRow("39340", "снегирь", 1)),
                    expectSilenceTimeoutFirst = true,
                ),
                ScenarioSpec("commons_jackdaw", listOf("commons-jackdaw.pcm"), 1, listOf(ExpectedRow("37300", "галка", 1))),
                ScenarioSpec("commons_snow", listOf("commons-snow.pcm"), 1, listOf(ExpectedRow("39340", "снегирь", 1))),
            )
            TinyAsrSpeechRecognitionEngine(app).use { engine ->
                val engineName = engine.engineId
                report.appendLine("=== ENGINE $engineName ==="); report.flush()
                runBlocking {
                    if (!engine.isAvailable()) {
                        val msg = "{\"scenario\":\"availability\",\"engine\":\"$engineName\",\"status\":\"FAIL\",\"details\":\"${engine.availabilityDetails()}\"}"
                        report.appendLine(msg); report.flush()
                        failures += "$engineName unavailable: ${engine.availabilityDetails()}"
                        return@runBlocking
                    }
                    val grammar = emptyList<String>()
                    for (spec in specs) {
                        val line = runCatching { runScenario(app, catalogData, engine, spec, dir, grammar) }
                            .getOrElse { err ->
                                failures += "$engineName/${spec.name}: ${err.message}"
                                JSONObject().put("scenario", spec.name).put("engine", engineName)
                                    .put("status", "FAIL").put("error", "${err.javaClass.simpleName}: ${err.message}").toString()
                            }
                        report.appendLine(line); report.flush()
                    }
                    val finishLine = runCatching { runFinishScenario(app, catalogData, engine, dir, grammar) }
                        .getOrElse { err ->
                            failures += "$engineName/finish_request: ${err.message}"
                            JSONObject().put("scenario", "finish_request").put("engine", engineName)
                                .put("status", "FAIL").put("error", "${err.javaClass.simpleName}: ${err.message}").toString()
                        }
                    report.appendLine(finishLine); report.flush()
                    val cancelLine = runCatching { runCancelAndRestartScenario(app, catalogData, engine, dir, grammar) }
                        .getOrElse { err ->
                            failures += "$engineName/cancel_discard_and_restart: ${err.message}"
                            JSONObject().put("scenario", "cancel_discard_and_restart").put("engine", engineName)
                                .put("status", "FAIL").put("error", "${err.javaClass.simpleName}: ${err.message}").toString()
                        }
                    report.appendLine(cancelLine); report.flush()
                    val audioLine = runCatching { runAudioRecordSmoke(app, catalogData, engine, grammar) }
                        .getOrElse { err ->
                            JSONObject().put("scenario", "audiorecord_smoke").put("engine", engineName)
                                .put("status", "ERROR").put("message", "${err.javaClass.simpleName}: ${err.message}").toString()
                        }
                    report.appendLine(audioLine); report.flush()
                    val diag = VoiceDiag.format(VoiceDiag.entries.value)
                    report.appendLine("=== DIAGNOSTICS ($engineName, ${VoiceDiag.entries.value.size} entries) ===")
                    report.appendLine(diag.takeLast(8000)); report.flush()
                }
            }
            report.appendLine(JSONObject().put("scenario", "single_capture").put("status", if (maxCaptures.get() <= 1) "PASS" else "FAIL")
                .put("maxConcurrentCaptures", maxCaptures.get()).toString())
            if (maxCaptures.get() > 1) failures += "Concurrent microphone captures detected: ${maxCaptures.get()}"
            val diagCategories = listOf("LOOP", "MODEL", "AUDIO", "ASR", "PARSE", "SAVE", "TTS")
            val text = VoiceDiag.format(VoiceDiag.entries.value)
            for (cat in diagCategories) {
                val ok = text.contains("[$cat]")
                report.appendLine(JSONObject().put("scenario", "diag_category_$cat").put("status", if (ok) "PASS" else "FAIL").toString())
                if (!ok) failures += "Diagnostics missing category $cat"
            }
            report.appendLine("=== SUMMARY: " + (if (failures.isEmpty()) "ALL PASS" else "FAILURES: " + failures.joinToString(" || ")))
        } catch (err: Throwable) {
            failures += "fatal: ${err.stackTraceToString()}"
            report.appendLine("FATAL ${err.stackTraceToString()}")
        } finally {
            report.close()
        }
        if (failures.isNotEmpty()) throw IllegalStateException("Voice pipeline failures: " + failures.joinToString(" || "))
    }
}
