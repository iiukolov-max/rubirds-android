package ru.rubirds.app.data.repository

import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.local.CardEntity

class CardConflictTest {
    private val saved = CardEntity("l", serverId = "abc", externalId = "A123456789", dateIso = "2026-03-01")
    private val body = """{"errorCode":"VERSION_CONFLICT","current":{"id":"abc","version":"v2","externalId":"A123456789","date":"2026-02-28"}}"""

    @Test fun dateChangeDoesNotBreakIdentity() {
        assertEquals("v2", parseConflict(saved, body)?.version)
        assertEquals("abc", parseConflict(saved.copy(serverId = ""), body)?.id)
    }
    @Test fun rejectUnrelatedCards() {
        assertNull(parseConflict(saved.copy(serverId = "other"), body))
        assertNull(parseConflict(saved.copy(serverId = "", externalId = "other"), body))
        assertNull(parseConflict(saved, body.replace("v2", "")))
        assertNull(parseConflict(saved, body.replace("VERSION_CONFLICT", "CONFLICT")))
        assertNull(parseConflict(saved, "broken"))
    }
}
