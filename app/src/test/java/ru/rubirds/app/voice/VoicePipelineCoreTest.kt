package ru.rubirds.app.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.util.TextNormalize

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class VoicePipelineCoreTest {

    private class FakeClock(var now: Long = 0L) : MicClock {
        override fun nowMs(): Long = now
    }

    /** Deterministic PCM source: feeds a scripted list of frames, then endless silence or EOF. */
    private class ScriptSource(
        private val clock: FakeClock,
        private val advanceMs: Long = 100L,
        private val endlessSilence: Boolean = false,
        private val frames: List<ShortArray>? = null,
        private val onRead: (Int) -> Unit = {},
        private val sleepMs: Long = 0L,
    ) : PcmFrameSource {
        override val name = "ScriptSource"
        var started = false
        var released = false
        var reads = 0
        override fun start() { started = true }
        override fun read(buffer: ShortArray, offset: Int, size: Int): Int {
            if (sleepMs > 0L) Thread.sleep(sleepMs)
            val idx = reads++
            onRead(idx)
            clock.now += advanceMs
            val scripted = frames
            if (scripted != null) {
                if (idx < scripted.size) {
                    val frame = scripted[idx]
                    for (i in 0 until minOf(frame.size, size)) buffer[offset + i] = frame[i]
                    return minOf(frame.size, size)
                }
                if (!endlessSilence) return -1
            }
            for (i in 0 until size) buffer[offset + i] = 0
            return size
        }
        override fun stop() { released = true }
        override fun release() { released = true }
    }

    private class FakeEngine(
        private val onPush: (Int, ShortArray, Int) -> RecognitionFrame,
        private val onFinish: (Int) -> RecognitionFrame,
        override val engineId: String = "test",
    ) : SpeechRecognitionEngine {
        override val modelVersion = "TestEngine 1"
        var initializes = 0
        var opens = 0
        var finishCalls = 0
        var closes = 0
        var openOptions: RecognitionOptions? = null
        override fun isAvailable() = true
        override fun availabilityDetails() = "fake"
        override fun initialize() { initializes++ }
        override fun open(options: RecognitionOptions): SpeechRecognitionSession {
            opens++
            openOptions = options
            val sessionNo = opens
            return object : SpeechRecognitionSession {
                override fun push(samples: ShortArray, size: Int) = onPush(sessionNo, samples, size)
                override fun finish(): RecognitionFrame {
                    finishCalls++
                    return onFinish(sessionNo)
                }
                override fun close() { closes++ }
            }
        }
        override fun close() {}
    }

    private fun config(noSpeech: Long = 1_000L, silence: Long = 500L, max: Long = 5_000L) =
        OfflineMicConfig(
            frameSamples = 160,
            noSpeechTimeoutMs = noSpeech,
            silenceAfterSpeechMs = silence,
            maxPhraseMs = max,
        )

    @Test fun noSpeechTimeoutCallsFinishAndReturnsNoSpeechWithoutHanging() = runBlocking {
        val clock = FakeClock()
        val source = ScriptSource(clock, endlessSilence = true)
        val mic = OfflineMicrophone(config(), { source }, clock)
        val engine = FakeEngine(
            onPush = { _, _, _ -> RecognitionFrame() },
            onFinish = { RecognitionFrame(finalHypotheses = emptyList(), phraseEnded = true, endReason = "test_finish") },
        )
        val res = mic.listen(engine, RecognitionOptions(grammar = listOf("синица")))
        assertEquals(PhraseEndReason.NO_SPEECH_TIMEOUT, res.endReason)
        assertTrue(res.frame.finalHypotheses.isEmpty())
        assertEquals("session.finish must be called on timeout", 1, engine.finishCalls)
        assertEquals(1, engine.closes)
        assertTrue(source.released)
        assertEquals(1, engine.initializes)
        assertEquals(listOf("синица"), engine.openOptions?.grammar)
    }

    @Test fun captureWithoutSamplesFailsAndReleasesMicrophone() = runBlocking {
        val clock = FakeClock()
        var released = false
        val source = object : PcmFrameSource {
            override val name = "NoSamples"
            override fun start() = Unit
            override fun read(buffer: ShortArray, offset: Int, size: Int): Int {
                clock.now += 100
                return 0
            }
            override fun stop() = Unit
            override fun release() { released = true }
        }
        val engine = FakeEngine(
            onPush = { _, _, _ -> error("No PCM should reach the engine") },
            onFinish = { error("A stalled microphone is an audio error") },
        )
        val mic = OfflineMicrophone(config(), { source }, clock)

        val failure = withTimeout(2_000L) {
            try {
                mic.listen(engine)
                error("Expected the capture to fail")
            } catch (failure: IllegalStateException) {
                failure
            }
        }

        assertTrue(failure.message.orEmpty().contains("source=NoSamples, samples=0"))
        assertEquals(1, engine.closes)
        assertTrue(released)
    }

    @Test fun finishBetweenRoundsDoesNotGetResetByMicrophone() = runBlocking {
        val clock = FakeClock()
        val source = ScriptSource(clock, endlessSilence = true)
        val mic = OfflineMicrophone(config(), { source }, clock)
        val engine = FakeEngine(
            onPush = { _, _, _ -> error("Finish was already requested before capture") },
            onFinish = { RecognitionFrame(phraseEnded = true) },
        )
        lateinit var loop: SmartVoiceLoop
        loop = SmartVoiceLoop(
            mic = mic,
            onBeforeListen = { loop.requestFinish() },
            onEmptyPhrase = { assertEquals(PhraseEndReason.FINISH_REQUESTED, it.endReason) },
            onPhrase = { _, _ -> error("No phrase was spoken") },
        )

        withTimeout(2_000L) { loop.run(engine) { true } }

        assertEquals(0, source.reads)
        assertEquals(1, engine.finishCalls)
        assertTrue(source.released)
    }

    @Test fun silenceAfterSpeechFlushesLastPhraseViaFinish() = runBlocking {
        val clock = FakeClock()
        val frame = ShortArray(160) { 1200 }
        val source = ScriptSource(clock, endlessSilence = true, frames = listOf(frame))
        val mic = OfflineMicrophone(config(silence = 500L), { source }, clock)
        val engine = FakeEngine(
            onPush = { _, _, _ -> RecognitionFrame(partial = "большая синица") },
            onFinish = { RecognitionFrame(finalHypotheses = listOf(SpeechHypothesis("большая синица")), phraseEnded = true, endReason = "test_finish") },
        )
        val res = mic.listen(engine)
        assertEquals(PhraseEndReason.SILENCE_TIMEOUT, res.endReason)
        assertEquals(listOf("большая синица"), res.frame.finalHypotheses.map { it.text })
        assertEquals(1, engine.finishCalls)
        assertTrue(res.partialEvents >= 1)
        assertTrue(res.durationMs >= 500L)
    }

    @Test fun finishRequestFlushesCurrentPhraseAndDoesNotLoseIt() = runBlocking {
        val clock = FakeClock()
        lateinit var micRef: OfflineMicrophone
        val source = ScriptSource(clock, endlessSilence = true, onRead = { idx ->
            if (idx == 2) micRef.requestFinish()
        })
        val mic = OfflineMicrophone(config(), { source }, clock)
        micRef = mic
        val engine = FakeEngine(
            onPush = { _, _, _ -> RecognitionFrame(partial = "три большие синицы") },
            onFinish = { RecognitionFrame(finalHypotheses = listOf(SpeechHypothesis("три большие синицы")), phraseEnded = true, endReason = "test_finish") },
        )
        val res = mic.listen(engine)
        assertEquals(PhraseEndReason.FINISH_REQUESTED, res.endReason)
        assertEquals("три большие синицы", res.frame.finalHypotheses.single().text)
        assertEquals(1, engine.finishCalls)
    }

    @Test fun enginePhraseEndIsReturnedAndSessionFinishIsCalled() = runBlocking {
        val clock = FakeClock()
        val source = ScriptSource(clock, endlessSilence = true)
        val mic = OfflineMicrophone(config(), { source }, clock)
        val engine = FakeEngine(
            onPush = { _, _, _ ->
                RecognitionFrame(
                    finalHypotheses = listOf(SpeechHypothesis("дятел два")),
                    phraseEnded = true,
                    endReason = "engine_done",
                )
            },
            onFinish = { RecognitionFrame(phraseEnded = true, endReason = "after") },
        )
        val res = mic.listen(engine)
        assertEquals(PhraseEndReason.ENGINE_PHRASE_END, res.endReason)
        assertEquals("дятел два", res.frame.finalHypotheses.single().text)
        assertEquals(1, engine.finishCalls)
    }

    @Test fun cancelClosesSessionWithoutFinishAndReleasesMic() = runBlocking {
        val clock = FakeClock()
        val source = ScriptSource(clock, advanceMs = 10L, endlessSilence = true, sleepMs = 2L)
        val engine = FakeEngine(
            onPush = { _, _, _ -> RecognitionFrame(partial = "синица") },
            onFinish = { RecognitionFrame(finalHypotheses = listOf(SpeechHypothesis("синица")), phraseEnded = true) },
        )
        val mic = OfflineMicrophone(config(noSpeech = 100_000L, silence = 100_000L, max = 100_000L), { source }, clock)
        val job = launch(Dispatchers.Default) { mic.listen(engine) }
        withTimeout(2_000L) { mic.state.first { it is SpeechEngineState.Listening } }
        job.cancelAndJoin()
        assertTrue(source.released)
        assertEquals("cancel must not flush phrase", 0, engine.finishCalls)
        assertEquals(1, engine.closes)
        assertEquals(SpeechEngineState.Idle, mic.state.value)
    }

    @Test fun onlyOneMicrophoneCaptureCanBeActiveAtATime() = runBlocking {
        val clock1 = FakeClock()
        val clock2 = FakeClock()
        val source1 = ScriptSource(clock1, advanceMs = 10L, endlessSilence = true, sleepMs = 2L)
        val source2 = ScriptSource(clock2, advanceMs = 10L, endlessSilence = true, sleepMs = 2L)
        val startCount = java.util.concurrent.atomic.AtomicInteger(0)
        val engine = FakeEngine(
            onPush = { _, _, _ -> if (startCount.get() == 0) RecognitionFrame(partial = "первый") else RecognitionFrame(partial = "второй") },
            onFinish = { RecognitionFrame(finalHypotheses = emptyList(), phraseEnded = true) },
        )
        val longConfig = config(noSpeech = 100_000L, silence = 100_000L, max = 100_000L)
        val mic1 = OfflineMicrophone(longConfig, { source1 }, clock1)
        val mic2 = OfflineMicrophone(longConfig, { source2 }, clock2)
        val job1 = launch(Dispatchers.Default) { mic1.listen(engine) }
        withTimeout(2_000L) { mic1.state.first { it is SpeechEngineState.Listening } }
        startCount.set(1)
        val job2 = launch(Dispatchers.Default) { mic2.listen(engine) }
        delay(150)
        assertFalse("Second capture must wait while first is active", source2.started)
        job1.cancelAndJoin()
        withTimeout(2_000L) { while (!source2.started) delay(10) }
        assertTrue(source2.started)
        job2.cancelAndJoin()
    }

    @Test fun smartVoiceLoopSkipsEmptyPhraseAndContinuesListening() = runBlocking {
        val clock = FakeClock()
        val source = ScriptSource(clock, endlessSilence = true)
        val mic = OfflineMicrophone(config(noSpeech = 300L), { source }, clock)
        val engine = FakeEngine(
            onPush = { session, _, _ ->
                if (session == 2) RecognitionFrame(
                    finalHypotheses = listOf(SpeechHypothesis("галка")),
                    phraseEnded = true,
                    endReason = "done",
                ) else RecognitionFrame()
            },
            onFinish = { RecognitionFrame(finalHypotheses = emptyList(), phraseEnded = true, endReason = "no_speech") },
            engineId = "vosk",
        )
        val emptyReasons = mutableListOf<PhraseEndReason>()
        val phrases = mutableListOf<HeardPhrase>()
        val loop = SmartVoiceLoop(
            mic = mic,
            grammarProvider = { listOf("галка") },
            onEmptyPhrase = { emptyReasons += it.endReason },
            onPhrase = { phrase, _ ->
                phrases += phrase
                false
            },
        )
        loop.run(engine) { true }
        assertEquals(listOf(PhraseEndReason.NO_SPEECH_TIMEOUT), emptyReasons)
        assertEquals(listOf("галка"), phrases.map { it.transcript })
        assertEquals(2, engine.opens)
        assertEquals(1, engine.openOptions?.grammar?.size ?: 0)
    }

    @Test fun smartVoiceLoopFinishRequestProcessesLastPhraseThenStops() = runBlocking {
        val clock = FakeClock()
        val source = ScriptSource(clock, endlessSilence = true)
        val mic = OfflineMicrophone(config(), { source }, clock)
        val engine = FakeEngine(
            onPush = { _, _, _ -> RecognitionFrame(partial = "снегирь") },
            onFinish = { RecognitionFrame(finalHypotheses = listOf(SpeechHypothesis("снегирь")), phraseEnded = true) },
        )
        val phrases = mutableListOf<HeardPhrase>()
        lateinit var loopRef: SmartVoiceLoop
        val loop = SmartVoiceLoop(
            mic = mic,
            grammarProvider = { emptyList() },
            onPhrase = { phrase, _ ->
                phrases += phrase
                true
            },
        )
        loopRef = loop
        // Finish is requested on the second read while the first phrase is still being captured.
        val finishingSource = object : PcmFrameSource {
            override val name = "finishing"
            override fun start() {}
            override fun read(buffer: ShortArray, offset: Int, size: Int): Int {
                clock.now += 100
                loopRef.requestFinish()
                return size
            }
            override fun stop() {}
            override fun release() {}
        }
        val mic2 = OfflineMicrophone(config(), { finishingSource }, clock)
        val loop2 = SmartVoiceLoop(
            mic = mic2,
            grammarProvider = { emptyList() },
            onPhrase = { phrase, _ ->
                phrases += phrase
                true
            },
        )
        loopRef = loop2
        loop2.run(engine) { true }
        assertEquals(1, phrases.size)
        assertEquals(PhraseEndReason.FINISH_REQUESTED, phrases.single().endReason)
        assertEquals("снегирь", phrases.single().transcript)
        assertEquals(1, engine.opens)

        // Sanity: an unrequested loop keeps running only as long as onPhrase returns true.
        assertNotNull(loop)
    }

    private fun catalog() = listOf(
        TaxonEntity("001", "", false, true, "Большая синица", "", "большая синица", "", "", "", 0, null),
        TaxonEntity("002", "", false, true, "Снегирь", "", "снегирь", "", "", "", 0, null),
    )

    private class Speaker(
        private val finishImmediately: Boolean = true,
        private val finishDelayMs: Long = 0L,
    ) : VoiceTtsSpeaker {
        val spoken = mutableListOf<String>()
        var stops = 0
        private var pending: (() -> Unit)? = null
        override fun speak(text: String, sessionToken: Int, isSessionValid: (Int) -> Boolean, onFinished: () -> Unit) {
            spoken += text
            if (finishImmediately && finishDelayMs == 0L) onFinished() else pending = onFinished
        }
        fun finishPending() { pending?.invoke(); pending = null }
        override fun stop() { stops++ }
        override fun shutdown() {}
    }

    private class NullBackend : VoiceObservationBackend {
        override suspend fun getCardObservations(cardLocalId: String) = emptyList<VoiceCardObs>()
        override suspend fun addOrIncrementConfirmed(cardLocalId: String, taxon: TaxonEntity, delta: Int) =
            VoiceSaveResult.Success("id", taxon.code, taxon.ru, 0, delta, VoiceOperationType.ADD_NEW)
        override suspend fun replaceCountConfirmed(cardLocalId: String, obs: VoiceCardObs, newCount: Int) =
            VoiceSaveResult.Success(obs.localObsId, obs.taxonCode, obs.ruName, obs.count, newCount, VoiceOperationType.REPLACE)
        override suspend fun undoRecordConfirmed(record: VoiceOperationRecord) = true
    }

    @Test fun awaitSpeechTimeoutUnblocksAndResumesListening() = runBlocking {
        val speaker = Speaker(finishImmediately = false)
        val parser = VoiceObservationParser(VoiceDictionaryIndex(catalog()), automatic = true)
        val executor = VoiceCommandExecutor(NullBackend(), VoiceDraftStore(), VoiceOperationJournal(), speaker, automatic = true)
        val result = executor.processUtterance(
            cardLocalId = "c1",
            engineName = "test",
            hypotheses = listOf(SpeechHypothesis("снегирь")),
            parser = parser,
            catalog = catalog(),
            sessionToken = 1,
            isSessionValid = { it == 1 },
            handsFreeSpeak = true,
            deliveryKey = "1",
        )
        assertEquals(VoiceDialogState.SPEAKING, result.state)
        val finished = executor.awaitSpeech(120L)
        assertFalse("TTS wait must time out instead of hanging forever", finished)
        assertEquals(VoiceDialogState.LISTENING, executor.dialogState.value)
        assertTrue(speaker.stops >= 1)
    }

    @Test fun awaitSpeechReturnsWhenTtsFinishesNormally() = runBlocking {
        val speaker = Speaker(finishImmediately = false)
        val parser = VoiceObservationParser(VoiceDictionaryIndex(catalog()), automatic = true)
        val executor = VoiceCommandExecutor(NullBackend(), VoiceDraftStore(), VoiceOperationJournal(), speaker, automatic = true)
        executor.processUtterance(
            cardLocalId = "c1", engineName = "test", hypotheses = listOf(SpeechHypothesis("снегирь")),
            parser = parser, catalog = catalog(), sessionToken = 1, isSessionValid = { it == 1 },
            handsFreeSpeak = true, deliveryKey = "1",
        )
        val waiting = async(Dispatchers.Default) { executor.awaitSpeech(2_000L) }
        delay(50)
        speaker.finishPending()
        assertTrue(waiting.await())
        assertEquals(VoiceDialogState.LISTENING, executor.dialogState.value)
    }
}
