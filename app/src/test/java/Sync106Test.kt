import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.repository.*
import ru.rubirds.app.data.local.*
import ru.rubirds.app.data.remote.dto.*

class Sync106Test {
    private val remote = ServerCardDto(id="a",version="v1")
    private val saved = CardEntity(localId="1",dateIso="2026-01-01",serverId="a",serverVersion="v1",syncState="SYNCED")
    @Test fun preserveLocalChanges() {
        for (state in CardSyncState.values().filter { it.name != "SYNCED" })
            assertFalse(shouldImport(saved.copy(syncState=state.name),remote.copy(version="v2")))
        assertFalse(shouldImport(saved.copy(conflictJson="{}"),remote.copy(version="v2")))
    }
    @Test fun versions() {
        assertFalse(shouldImport(saved,remote))
        assertTrue(shouldImport(saved,remote.copy(version="v2")))
        assertTrue(shouldImport(saved,remote.copy(version="")))
        assertTrue(shouldImport(saved,remote.copy(deletionMark=true)))
    }
    @Test fun rejectPartialOrDuplicatePages() {
        val page = ObservationsPageResponseDto(total=2,items=listOf(remote))
        assertFalse(validJournalPage(page,0,2,2,hashSetOf()))
        val seen = hashSetOf<String>()
        assertTrue(validJournalPage(page,0,2,1,seen))
        assertFalse(validJournalPage(page.copy(offset=1),1,2,1,seen))
        assertTrue(validJournalPage(page.copy(offset=1,items=listOf(remote.copy(id="b"))),1,2,1,seen))
    }
}
