import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.local.CardEntity
import ru.rubirds.app.data.local.CardLifecycle
import ru.rubirds.app.data.local.CardSyncState
import ru.rubirds.app.data.local.RuBirdsDatabase
import ru.rubirds.app.data.local.ObservationEntity
import ru.rubirds.app.data.repository.CardOperation
import ru.rubirds.app.data.repository.CardPolicy
import ru.rubirds.app.data.repository.PolicyResult
import ru.rubirds.app.data.repository.hasObservationContentChanges
import ru.rubirds.app.data.repository.isValidCoordinatePair
import ru.rubirds.app.data.repository.sanitizeUserCardUpdate
import java.time.LocalDate

class StageBCardLifecycleAndPolicyTest {

    private val today = LocalDate.of(2026, 12, 26)
    private val yesterday = LocalDate.of(2026, 12, 25)

    private fun card(
        dateIso: String = "2026-12-26T09:15:00",
        lifecycle: CardLifecycle = CardLifecycle.ACTIVE,
        syncState: CardSyncState = CardSyncState.DRAFT,
        serverId: String = "",
        number: String = "",
        deletionMark: Boolean = false,
        posted: Boolean = false,
        regionCode: String = "RU-MOW",
        route: String = "Парк",
        routeLengthKm: Double = 2.5,
        comment: String = "Исходный комментарий",
        fullList: Boolean = true,
    ) = CardEntity(
        localId = "card-1",
        serverId = serverId,
        number = number,
        dateIso = dateIso,
        regionCode = regionCode,
        route = route,
        routeLengthKm = routeLengthKm,
        comment = comment,
        fullList = fullList,
        syncState = syncState.name,
        lifecycle = lifecycle.name,
        deletionMark = deletionMark,
        posted = posted,
    )

    private fun obs(
        id: String = "obs-1",
        taxonCode: String = "0001",
        ruName: String = "Зяблик",
        latName: String = "Fringilla coelebs",
        count: Int = 2,
        lat: Double? = 55.75,
        lon: Double? = 37.61,
    ) = ObservationEntity(
        localObsId = id,
        cardLocalId = "card-1",
        sortOrder = 0,
        taxonCode = taxonCode,
        ruName = ruName,
        latName = latName,
        count = count,
        latitude = lat,
        longitude = lon,
        gps = if (lat != null && lon != null) "55.75, 37.61" else "",
        timeStr = "09:20",
    )

    @Test
    fun t02_completedCardTodayNeverResumesFieldInput() {
        val completedToday = card(
            dateIso = "2026-12-26T09:15:00",
            lifecycle = CardLifecycle.COMPLETED,
            syncState = CardSyncState.FINISHED,
        )
        assertTrue(CardPolicy.isCompletedCard(completedToday, today))
        assertFalse(CardPolicy.isActiveFieldCard(completedToday, today))
        assertTrue(CardPolicy.check(completedToday, CardOperation.FIELD_ADD_SPECIES, today = today) is PolicyResult.Denied)
        assertTrue(CardPolicy.check(completedToday, CardOperation.VOICE_INPUT, today = today) is PolicyResult.Denied)
        assertTrue(CardPolicy.check(completedToday, CardOperation.RECORD_TRACK, today = today) is PolicyResult.Denied)
        assertTrue(CardPolicy.check(completedToday, CardOperation.USE_LIVE_GPS, today = today) is PolicyResult.Denied)
        assertEquals(
            PolicyResult.Allowed,
            CardPolicy.check(completedToday, CardOperation.RETROSPECTIVE_ADD_SPECIES, today = today),
        )
        assertEquals(
            PolicyResult.Allowed,
            CardPolicy.check(completedToday, CardOperation.EDIT_OBSERVATION, today = today),
        )
    }

    @Test
    fun t03_midnightBoundaryBlocksFieldInputOnYesterdayCard() {
        val yesterdayDraft = card(
            dateIso = "${yesterday}T23:50:00",
            lifecycle = CardLifecycle.ACTIVE,
            syncState = CardSyncState.DRAFT,
        )
        assertFalse(CardPolicy.isActiveFieldCard(yesterdayDraft, today))
        assertTrue(CardPolicy.isCompletedCard(yesterdayDraft, today))
        assertTrue(CardPolicy.check(yesterdayDraft, CardOperation.FIELD_ADD_SPECIES, today = today) is PolicyResult.Denied)
        assertTrue(CardPolicy.check(yesterdayDraft, CardOperation.USE_LIVE_GPS, today = today) is PolicyResult.Denied)
        assertTrue(CardPolicy.check(yesterdayDraft, CardOperation.VOICE_INPUT, today = today) is PolicyResult.Denied)
        assertTrue(CardPolicy.check(yesterdayDraft, CardOperation.RECORD_TRACK, today = today) is PolicyResult.Denied)
    }

    @Test
    fun t04_t24_sanitizeUserCardUpdateProtectsDateAndCompletedFields() {
        val completed = card(
            dateIso = "2026-12-20T08:00:00",
            lifecycle = CardLifecycle.COMPLETED,
            syncState = CardSyncState.SYNCED,
            serverId = "srv-123",
            number = "26001",
            regionCode = "RU-MOW",
            route = "Лосиный остров",
            routeLengthKm = 4.2,
            comment = "Старый",
            fullList = true,
        )
        val tampered = completed.copy(
            dateIso = "2026-12-26T12:00:00",
            regionCode = "RU-SPE",
            route = "Подмена маршрута",
            routeLengthKm = 99.0,
            comment = "Новый комментарий",
            fullList = false,
            lifecycle = CardLifecycle.ACTIVE.name,
            serverId = "hacked",
        )
        val sanitized = sanitizeUserCardUpdate(completed, tampered, today)
        assertEquals("2026-12-20T08:00:00", sanitized.dateIso)
        assertEquals("RU-MOW", sanitized.regionCode)
        assertEquals("Лосиный остров", sanitized.route)
        assertEquals(4.2, sanitized.routeLengthKm, 0.0001)
        assertEquals("Новый комментарий", sanitized.comment)
        assertFalse(sanitized.fullList)
        assertEquals(CardLifecycle.COMPLETED.name, sanitized.lifecycle)
        assertEquals("srv-123", sanitized.serverId)
    }

    @Test
    fun t05_b4_coordinatePairValidationHandlesZeroZeroAndRejectsNaN() {
        assertTrue(isValidCoordinatePair(55.7558, 37.6173))
        assertTrue(isValidCoordinatePair(0.0, 0.0))
        assertFalse(isValidCoordinatePair(Double.NaN, 37.61))
        assertFalse(isValidCoordinatePair(55.75, Double.POSITIVE_INFINITY))
        assertFalse(isValidCoordinatePair(95.0, 37.61))
        assertFalse(isValidCoordinatePair(55.75, -181.0))
        assertFalse(isValidCoordinatePair(null, 37.61))
        assertFalse(isValidCoordinatePair(55.75, null))
    }

    @Test
    fun t09_b6_taxonChangeOnlyIsDetectedAsContentChange() {
        val original = obs(taxonCode = "0001", ruName = "Зяблик", latName = "Fringilla coelebs")
        val same = original.copy()
        assertFalse(hasObservationContentChanges(original, same))

        val changedTaxon = original.copy(
            taxonCode = "0002",
            ruName = "Юрок",
            latName = "Fringilla montifringilla",
        )
        assertTrue(hasObservationContentChanges(original, changedTaxon))

        val changedCodeOnly = original.copy(taxonCode = "0002")
        assertTrue(hasObservationContentChanges(original, changedCodeOnly))
    }

    @Test
    fun t10_b7_deletingLastObservationBlockedOnCompletedCardAllowedOnActiveDraft() {
        val completed = card(lifecycle = CardLifecycle.COMPLETED, syncState = CardSyncState.SYNCED)
        assertTrue(
            CardPolicy.check(completed, CardOperation.DELETE_OBSERVATION, today = today, observationsCount = 1)
                is PolicyResult.Denied
        )
        assertEquals(
            PolicyResult.Allowed,
            CardPolicy.check(completed, CardOperation.DELETE_OBSERVATION, today = today, observationsCount = 2),
        )

        val activeDraft = card(lifecycle = CardLifecycle.ACTIVE, syncState = CardSyncState.DRAFT)
        assertEquals(
            PolicyResult.Allowed,
            CardPolicy.check(activeDraft, CardOperation.DELETE_OBSERVATION, today = today, observationsCount = 1),
        )
    }

    @Test
    fun t24_pendingDeleteCardBlocksAllUserMutations() {
        val deleting = card(
            lifecycle = CardLifecycle.COMPLETED,
            syncState = CardSyncState.PENDING_DELETE,
            deletionMark = true,
        )
        listOf(
            CardOperation.FIELD_ADD_SPECIES,
            CardOperation.RETROSPECTIVE_ADD_SPECIES,
            CardOperation.EDIT_OBSERVATION,
            CardOperation.DELETE_OBSERVATION,
            CardOperation.EDIT_CARD_METADATA,
            CardOperation.USE_LIVE_GPS,
            CardOperation.VOICE_INPUT,
            CardOperation.RECORD_TRACK,
            CardOperation.FINISH_CARD,
            CardOperation.UPLOAD_CARD,
        ).forEach { op ->
            assertTrue(
                "Expected $op to be denied for PENDING_DELETE card",
                CardPolicy.check(deleting, op, today = today, observationsCount = 3) is PolicyResult.Denied,
            )
        }
    }

    @Test
    fun t14_migration2To3IsNonDestructiveAndMarksHistoricalCardsCompleted() {
        val stmts = RuBirdsDatabase.MIGRATION_2_3_STATEMENTS
        assertEquals(3, stmts.size)
        assertTrue(stmts[0].contains("ADD COLUMN lifecycle"))
        assertTrue(stmts[1].contains("ADD COLUMN completedAt"))
        val backfill = stmts[2]
        assertTrue(backfill.contains("SET lifecycle = 'COMPLETED'"))
        assertTrue(backfill.contains("'FINISHED'"))
        assertTrue(backfill.contains("'PENDING_UPLOAD'"))
        assertTrue(backfill.contains("'SYNCED'"))
        assertTrue(backfill.contains("'PENDING_DELETE'"))
        assertTrue(backfill.contains("'ERROR'"))
        assertTrue(backfill.contains("serverId"))
        assertFalse(backfill.contains("DROP TABLE", ignoreCase = true))
        assertFalse(backfill.contains("DELETE FROM", ignoreCase = true))
    }

    @Test
    fun directBirdCountInputParsesLargeNumbersAndSanitizesInput() {
        assertEquals("800", ru.rubirds.app.ui.screens.sanitizeBirdCountDigits("800"))
        assertEquals("1250", ru.rubirds.app.ui.screens.sanitizeBirdCountDigits("12a 50"))
        assertEquals("123456", ru.rubirds.app.ui.screens.sanitizeBirdCountDigits("123456789"))
        assertEquals(800, ru.rubirds.app.ui.screens.parseBirdCountInput("800", fallback = 1))
        assertEquals(5, ru.rubirds.app.ui.screens.parseBirdCountInput("", fallback = 5))
        assertEquals(1, ru.rubirds.app.ui.screens.parseBirdCountInput("0", fallback = 5))
    }
}
