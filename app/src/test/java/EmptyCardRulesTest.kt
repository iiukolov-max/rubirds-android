import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.repository.canFinishOrUploadCard
import ru.rubirds.app.data.repository.shouldDiscardEmptyLocalDraft

class EmptyCardRulesTest {

    @Test
    fun zeroSpeciesCannotFinishOrUpload() {
        assertFalse(canFinishOrUploadCard(0))
        assertTrue(canFinishOrUploadCard(1))
        assertTrue(canFinishOrUploadCard(15))
    }

    @Test
    fun emptyLocalDraftIsDiscardedOnlyWhenSafe() {
        assertTrue(
            shouldDiscardEmptyLocalDraft(
                observationsCount = 0,
                trackPointsCount = 0,
                serverId = "",
                number = "",
                isRecordingTrack = false,
            )
        )
        assertFalse(
            shouldDiscardEmptyLocalDraft(
                observationsCount = 1,
                trackPointsCount = 0,
                serverId = "",
                number = "",
                isRecordingTrack = false,
            )
        )
        assertFalse(
            shouldDiscardEmptyLocalDraft(
                observationsCount = 0,
                trackPointsCount = 5,
                serverId = "",
                number = "",
                isRecordingTrack = false,
            )
        )
        assertFalse(
            shouldDiscardEmptyLocalDraft(
                observationsCount = 0,
                trackPointsCount = 0,
                serverId = "",
                number = "",
                isRecordingTrack = true,
            )
        )
        assertFalse(
            shouldDiscardEmptyLocalDraft(
                observationsCount = 0,
                trackPointsCount = 0,
                serverId = "guid-123",
                number = "25982",
                isRecordingTrack = false,
            )
        )
    }
}
