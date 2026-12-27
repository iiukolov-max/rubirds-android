import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.local.CardEntity
import ru.rubirds.app.data.local.CardLifecycle
import ru.rubirds.app.data.local.CardSyncState
import ru.rubirds.app.data.local.RuBirdsDatabase
import ru.rubirds.app.data.repository.CardOperation
import ru.rubirds.app.data.repository.CardPolicy
import ru.rubirds.app.data.repository.CoordinateSource
import ru.rubirds.app.data.repository.PolicyResult
import ru.rubirds.app.data.repository.sanitizeUserCardUpdate
import ru.rubirds.app.ui.screens.normalizeManualTimeInput
import ru.rubirds.app.ui.screens.sanitizeManualTimeInput
import java.time.LocalDate

class Release4043RegressionTest {

    private val today = LocalDate.of(2026, 12, 26)
    private val yesterday = LocalDate.of(2026, 12, 25)

    private fun card(
        dateIso: String = "2026-12-26T09:00:00",
        lifecycle: CardLifecycle = CardLifecycle.ACTIVE,
        syncState: CardSyncState = CardSyncState.DRAFT,
        serverId: String = "",
        number: String = "",
        deletionMark: Boolean = false,
        posted: Boolean = false,
        conflictJson: String = "",
        completedAt: Long = 0L,
        routeLengthKm: Double = 3.2,
        useTrack: Boolean = true,
    ) = CardEntity(
        localId = "c-4043",
        serverId = serverId,
        number = number,
        dateIso = dateIso,
        lifecycle = lifecycle.name,
        syncState = syncState.name,
        deletionMark = deletionMark,
        posted = posted,
        conflictJson = conflictJson,
        completedAt = completedAt,
        routeLengthKm = routeLengthKm,
        useTrack = useTrack,
    )

    @Test
    fun p1_markDeleteDeniedWhenCardHasUnresolvedConflict() {
        val conflicted = card(
            lifecycle = CardLifecycle.COMPLETED,
            syncState = CardSyncState.ERROR,
            serverId = "srv-1",
            conflictJson = """{"id":"srv-1","version":"v2"}""",
        )
        val res = CardPolicy.check(conflicted, CardOperation.MARK_DELETE, today = today, observationsCount = 2)
        assertTrue(res is PolicyResult.Denied)
        assertEquals("Сначала разрешите конфликт версий", (res as PolicyResult.Denied).reason)
    }

    @Test
    fun p2_finishCardAllowedOnlyForUnfinishedDraftsAcrossAllEightStates() {
        val todayDraft = card(dateIso = "2026-12-26T09:00:00", lifecycle = CardLifecycle.ACTIVE, syncState = CardSyncState.DRAFT)
        val yesterdayDraft = card(dateIso = "${yesterday}T18:00:00", lifecycle = CardLifecycle.ACTIVE, syncState = CardSyncState.DRAFT)
        val completed = card(lifecycle = CardLifecycle.COMPLETED, syncState = CardSyncState.FINISHED)
        val synced = card(lifecycle = CardLifecycle.COMPLETED, syncState = CardSyncState.SYNCED, serverId = "srv-1", number = "26001", posted = true)
        val pendingUpload = card(lifecycle = CardLifecycle.COMPLETED, syncState = CardSyncState.PENDING_UPLOAD)
        val needsReconciliation = card(lifecycle = CardLifecycle.COMPLETED, syncState = CardSyncState.NEEDS_RECONCILIATION)
        val conflicted = card(lifecycle = CardLifecycle.ACTIVE, syncState = CardSyncState.DRAFT, conflictJson = """{"id":"srv-1"}""")
        val markedDelete = card(lifecycle = CardLifecycle.COMPLETED, syncState = CardSyncState.PENDING_DELETE, deletionMark = true)

        assertEquals(PolicyResult.Allowed, CardPolicy.check(todayDraft, CardOperation.FINISH_CARD, today, observationsCount = 1))
        assertEquals(PolicyResult.Allowed, CardPolicy.check(yesterdayDraft, CardOperation.FINISH_CARD, today, observationsCount = 1))

        listOf(completed, synced, pendingUpload, needsReconciliation, conflicted, markedDelete).forEach { c ->
            assertTrue(
                "FINISH_CARD must be denied for state=${c.syncState}, lifecycle=${c.lifecycle}, conflict=${c.conflictJson.isNotBlank()}, del=${c.deletionMark}",
                CardPolicy.check(c, CardOperation.FINISH_CARD, today, observationsCount = 2) is PolicyResult.Denied,
            )
        }
    }

    @Test
    fun p2_manualTimeInputSupportsEmptyAndValidHHmmAndRejectsInvalid() {
        assertEquals("", normalizeManualTimeInput(""))
        assertEquals("", normalizeManualTimeInput("   "))
        assertEquals("09:05", normalizeManualTimeInput("9:05"))
        assertEquals("00:00", normalizeManualTimeInput("00:00"))
        assertEquals("23:59", normalizeManualTimeInput("23:59"))
        assertNull(normalizeManualTimeInput("24:00"))
        assertNull(normalizeManualTimeInput("12:60"))
        assertNull(normalizeManualTimeInput("12"))
        assertNull(normalizeManualTimeInput("ab:cd"))

        assertEquals("09:30", sanitizeManualTimeInput("0930"))
        assertEquals("14:25", sanitizeManualTimeInput("14:259"))
        assertEquals("08", sanitizeManualTimeInput("08ab"))
    }

    @Test
    fun p3_userFacingPolicyMessagesAvoidInternalHistoricalTerminology() {
        val completedToday = card(lifecycle = CardLifecycle.COMPLETED, syncState = CardSyncState.FINISHED)
        val fieldRes = CardPolicy.check(completedToday, CardOperation.FIELD_ADD_SPECIES, today)
        assertTrue(fieldRes is PolicyResult.Denied)
        assertEquals("Карточка завершена. Укажите место наблюдения вручную", (fieldRes as PolicyResult.Denied).reason)

        val gpsAutoRes = CardPolicy.validateHistoricalCoordinates(55.75, 37.61, CoordinateSource.LIVE_GPS, allowExplicitTodayGps = true)
        assertTrue(gpsAutoRes is PolicyResult.Denied)
        assertFalse((gpsAutoRes as PolicyResult.Denied).reason.contains("Историческ", ignoreCase = true))

        val missingRes = CardPolicy.validateHistoricalCoordinates(null, null, CoordinateSource.MANUAL_MAP)
        assertTrue(missingRes is PolicyResult.Denied)
        assertEquals("Укажите место наблюдения", (missingRes as PolicyResult.Denied).reason)
    }

    @Test
    fun releaseChecklist_midnightBoundaryTrackPreservationAndNonDestructiveMigrations() {
        // Midnight crossing: track recording & live GPS blocked, finishing yesterday draft still allowed
        val yesterdayDraft = card(dateIso = "${yesterday}T23:55:00", lifecycle = CardLifecycle.ACTIVE, syncState = CardSyncState.DRAFT)
        assertTrue(CardPolicy.check(yesterdayDraft, CardOperation.RECORD_TRACK, today) is PolicyResult.Denied)
        assertTrue(CardPolicy.check(yesterdayDraft, CardOperation.USE_LIVE_GPS, today) is PolicyResult.Denied)
        assertEquals(PolicyResult.Allowed, CardPolicy.check(yesterdayDraft, CardOperation.FINISH_CARD, today, observationsCount = 1))

        // Completed card editing preserves completedAt, routeLengthKm, and useTrack
        val completed = card(
            dateIso = "2026-12-26T08:00:00",
            lifecycle = CardLifecycle.COMPLETED,
            syncState = CardSyncState.SYNCED,
            serverId = "srv-55",
            completedAt = 1798275600000L,
            routeLengthKm = 4.75,
            useTrack = true,
        )
        val edited = sanitizeUserCardUpdate(
            completed,
            completed.copy(completedAt = 999L, routeLengthKm = 0.0, useTrack = false),
            today,
        )
        assertEquals(1798275600000L, edited.completedAt)
        assertEquals(4.75, edited.routeLengthKm, 1e-4)
        assertTrue(edited.useTrack)

        // Room migrations 2->3 and 3->4 are strictly additive (no DROP/DELETE)
        val allStmts = RuBirdsDatabase.MIGRATION_2_3_STATEMENTS + RuBirdsDatabase.MIGRATION_3_4_STATEMENTS
        assertTrue(allStmts.isNotEmpty())
        allStmts.forEach { sql ->
            assertFalse("Migration must not DROP tables: $sql", sql.contains("DROP TABLE", ignoreCase = true))
            assertFalse("Migration must not DELETE rows: $sql", sql.contains("DELETE FROM", ignoreCase = true))
        }
    }

    @Test
    fun v4045_russianSpeciesTitleDeduplicatesLatinAndCardFallbackTitleFormatsRussianDate() {
        assertEquals(
            "Голубь сизый",
            ru.rubirds.app.util.russianSpeciesTitle("Голубь сизый (Columba livia)", "Columba livia Gmelin, 1789"),
        )
        assertEquals(
            "Голубь сизый (Columba livia)",
            ru.rubirds.app.util.russianSpeciesTitle("Голубь сизый (Columba livia)", ""),
        )
        assertEquals("Наблюдения 26 декабря", ru.rubirds.app.ui.screens.formatCardFallbackTitle("2026-12-26T09:00:00"))
        assertEquals("Наблюдения 5 мая", ru.rubirds.app.ui.screens.formatCardFallbackTitle("2026-05-05T08:00:00"))
        assertEquals("Наблюдения", ru.rubirds.app.ui.screens.formatCardFallbackTitle(""))
    }
}
