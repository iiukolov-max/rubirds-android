package ru.rubirds.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class TinyAsrContractTest {
    private fun events(vararg json: String): ByteArray = json.joinToString(",", "[", "]").encodeToByteArray()

    @Test fun partialAndPositiveEouAloneNeverFinishPhrase() {
        val acc = TinyAsrPhraseAccumulator()
        val frame = acc.accept(
            events(
                """{"type":"partial","open":[{"text":"Три"}],"tail":[{"text":"пеночки"}]}""",
                """{"type":"eou","at":1.1,"p":0.93}""",
            ),
        )
        assertEquals("Три пеночки", frame.partial)
        assertTrue(frame.finalHypotheses.isEmpty())
        assertFalse(frame.phraseEnded)
        assertEquals(0.93, acc.lastEouP, 0.0001)
    }

    @Test fun intermediateCommitWithoutEouIsAccumulatedNotFinished() {
        val acc = TinyAsrPhraseAccumulator()
        val frame = acc.accept(events("""{"type":"commit","words":[{"text":"Большая"},{"text":"синица"}]}"""))
        assertTrue("First intermediate commit must not finish the phrase", frame.finalHypotheses.isEmpty())
        assertFalse(frame.phraseEnded)
        assertEquals("Большая синица", frame.committedText)
        assertEquals("Большая синица", acc.committedText)
    }

    @Test fun negativeEouIsUnfinishedPauseAndCommitDoesNotEndPhrase() {
        val acc = TinyAsrPhraseAccumulator()
        acc.accept(events("""{"type":"eou","at":1.7,"p":0.212}"""))
        val frame = acc.accept(events("""{"type":"commit","words":[{"text":"Большая"},{"text":"синица"}]}"""))
        assertTrue(frame.finalHypotheses.isEmpty())
        assertFalse(frame.phraseEnded)
        assertEquals("Большая синица", frame.committedText)
    }

    @Test fun positiveEouThenFollowingCommitIsOneFinalPhrase() {
        val acc = TinyAsrPhraseAccumulator()
        val eou = acc.accept(events(
            """{"type":"partial","open":[{"text":"Большая"},{"text":"синица."}],"tail":[]}""",
            """{"type":"eou","at":1.76,"p":0.942}""",
        ))
        assertTrue(eou.finalHypotheses.isEmpty())
        val commit = acc.accept(events(
            """{"type":"commit","words":[{"text":"Большая"},{"text":"синица."}]}""",
            """{"type":"partial","open":[],"tail":[]}""",
        ))
        assertEquals(listOf(SpeechHypothesis("Большая синица.")), commit.finalHypotheses)
        assertTrue(commit.phraseEnded)
        assertEquals("tinyasr_eou_commit", commit.endReason)
    }

    @Test fun multipleCommitsAccumulateUntilEndOfPhrase() {
        val acc = TinyAsrPhraseAccumulator()
        val first = acc.accept(events("""{"type":"commit","words":[{"text":"Большая"},{"text":"синица"}]}"""))
        assertTrue(first.finalHypotheses.isEmpty())
        val second = acc.accept(events("""{"type":"commit","words":[{"text":"и"},{"text":"поползень"}]}"""))
        assertTrue(second.finalHypotheses.isEmpty())
        assertEquals("Большая синица и поползень", second.committedText)
        acc.accept(events("""{"type":"eou","at":3.0,"p":0.88}"""))
        val end = acc.accept(events("""{"type":"commit","words":[{"text":"и"},{"text":"поползень."}]}"""))
        // The final commit carries the frozen sentence; previously committed words are kept as context.
        assertTrue(end.phraseEnded)
        assertTrue(end.finalHypotheses.single().text.contains("Большая синица"))
        assertTrue(end.finalHypotheses.single().text.contains("поползень"))
    }

    @Test fun finishFlushesCommittedOrPartialText() {
        val acc = TinyAsrPhraseAccumulator()
        acc.accept(events("""{"type":"partial","open":[{"text":"Три"},{"text":"синицы"}],"tail":[]}"""))
        val fin = acc.accept(events("""{"type":"commit","words":[{"text":"Три"},{"text":"синицы."}]}"""), flush = true)
        assertEquals(listOf(SpeechHypothesis("Три синицы.")), fin.finalHypotheses)
        assertTrue(fin.phraseEnded)
        assertEquals("tinyasr_finish", fin.endReason)

        val acc2 = TinyAsrPhraseAccumulator()
        acc2.accept(events("""{"type":"partial","open":[{"text":"Дятел"}],"tail":[]}"""))
        val fin2 = acc2.accept(ByteArray(0), flush = true)
        assertEquals(listOf(SpeechHypothesis("Дятел")), fin2.finalHypotheses)
    }
}
