package ru.rubirds.app.voice

import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [33], application = android.app.Application::class)
class TinyAsrContractTest {
    @Test fun partialAndEndOfTurnAreNeverFinal() {
        val frame = TinyAsrSpeechRecognitionEngine.decodeTinyAsrFrame(
            """[{"type":"partial","open":[{"text":"три"}],"tail":[{"text":"пеночки"}]},{"type":"eou","p":0.93}]""".encodeToByteArray()
        )
        assertEquals("три пеночки", frame.partial)
        assertTrue(frame.finalHypotheses.isEmpty())
    }

    @Test fun committedWordsProduceOneFinalWithNoInventedHypotheses() {
        val frame = TinyAsrSpeechRecognitionEngine.decodeTinyAsrFrame(
            """[{"type":"commit","words":[{"text":"три"},{"text":"пеночки"},{"text":"теньковки"}]}]""".encodeToByteArray()
        )
        assertEquals(listOf(SpeechHypothesis("три пеночки теньковки")), frame.finalHypotheses)
    }
}
