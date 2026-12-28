import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.local.CardEntity
import ru.rubirds.app.data.local.CardLifecycle
import ru.rubirds.app.data.local.CardSyncState
import ru.rubirds.app.data.local.RuBirdsDatabase
import ru.rubirds.app.data.remote.WriteFailureKind
import ru.rubirds.app.data.remote.classifyWriteFailure
import ru.rubirds.app.data.repository.CardPolicy
import ru.rubirds.app.data.repository.CoordinateSource
import ru.rubirds.app.data.repository.PolicyResult
import ru.rubirds.app.data.repository.parseCardCalendarDay
import java.io.EOFException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.time.LocalDate

class PlanV2RegressionTest {

    private val today = LocalDate.of(2026, 12, 26)

    @Test
    fun t26_r02_r03_historicalCoordinatesRejectGpsUnknownNullAndInvalidPairs() {
        // Allowed historical sources with valid coordinates (including 0.0, 0.0)
        assertEquals(
            PolicyResult.Allowed,
            CardPolicy.validateHistoricalCoordinates(57.6261, 39.8845, CoordinateSource.MANUAL_MAP),
        )
        assertEquals(
            PolicyResult.Allowed,
            CardPolicy.validateHistoricalCoordinates(0.0, 0.0, CoordinateSource.MANUAL_MAP),
        )
        assertEquals(
            PolicyResult.Allowed,
            CardPolicy.validateHistoricalCoordinates(55.75, 37.61, CoordinateSource.COPIED_OBSERVATION, copiedFromObsId = "obs-1"),
        )
        // R15: COPIED_OBSERVATION without copiedFromObsId must be denied
        assertTrue(
            CardPolicy.validateHistoricalCoordinates(55.75, 37.61, CoordinateSource.COPIED_OBSERVATION, copiedFromObsId = null)
                is PolicyResult.Denied
        )
        assertTrue(
            CardPolicy.validateHistoricalCoordinates(55.75, 37.61, CoordinateSource.COPIED_OBSERVATION, copiedFromObsId = "")
                is PolicyResult.Denied
        )
        assertEquals(
            PolicyResult.Allowed,
            CardPolicy.validateHistoricalCoordinates(55.75, 37.61, CoordinateSource.REUSED_CARD_POINT),
        )

        // Forbidden sources: live GPS, cached GPS, unknown
        assertTrue(CardPolicy.validateHistoricalCoordinates(55.75, 37.61, CoordinateSource.LIVE_GPS) is PolicyResult.Denied)
        assertTrue(CardPolicy.validateHistoricalCoordinates(55.75, 37.61, CoordinateSource.CACHED_GPS) is PolicyResult.Denied)
        assertTrue(CardPolicy.validateHistoricalCoordinates(55.75, 37.61, CoordinateSource.UNKNOWN) is PolicyResult.Denied)

        // Missing, incomplete, NaN, Infinity, out-of-range pairs
        assertTrue(CardPolicy.validateHistoricalCoordinates(null, null, CoordinateSource.MANUAL_MAP) is PolicyResult.Denied)
        assertTrue(CardPolicy.validateHistoricalCoordinates(55.75, null, CoordinateSource.MANUAL_MAP) is PolicyResult.Denied)
        assertTrue(CardPolicy.validateHistoricalCoordinates(null, 37.61, CoordinateSource.MANUAL_MAP) is PolicyResult.Denied)
        assertTrue(CardPolicy.validateHistoricalCoordinates(Double.NaN, 37.61, CoordinateSource.MANUAL_MAP) is PolicyResult.Denied)
        assertTrue(CardPolicy.validateHistoricalCoordinates(55.75, Double.POSITIVE_INFINITY, CoordinateSource.MANUAL_MAP) is PolicyResult.Denied)
        assertTrue(CardPolicy.validateHistoricalCoordinates(91.0, 37.61, CoordinateSource.MANUAL_MAP) is PolicyResult.Denied)
        assertTrue(CardPolicy.validateHistoricalCoordinates(55.75, -181.0, CoordinateSource.MANUAL_MAP) is PolicyResult.Denied)
    }

    @Test
    fun t28_r04_unifiedWriteFailureClassificationSeparatesPreSendAndAmbiguous() {
        assertEquals(WriteFailureKind.AUTH_ERROR, classifyWriteFailure(RuntimeException(), 401))
        assertEquals(WriteFailureKind.AUTH_ERROR, classifyWriteFailure(RuntimeException(), 403))
        assertEquals(WriteFailureKind.CONFLICT_409, classifyWriteFailure(RuntimeException(), 409))
        assertEquals(WriteFailureKind.PRE_SEND_RETRY, classifyWriteFailure(RuntimeException(), 429))
        assertEquals(WriteFailureKind.AMBIGUOUS_RECONCILE, classifyWriteFailure(RuntimeException(), 502))
        assertEquals(WriteFailureKind.AMBIGUOUS_RECONCILE, classifyWriteFailure(RuntimeException(), 503))
        assertEquals(WriteFailureKind.AMBIGUOUS_RECONCILE, classifyWriteFailure(RuntimeException(), 504))
        assertEquals(WriteFailureKind.PERMANENT_ERROR, classifyWriteFailure(RuntimeException(), 400))
        assertEquals(WriteFailureKind.PRE_SEND_RETRY, classifyWriteFailure(ConnectException("Failed to connect"), null))
        assertEquals(WriteFailureKind.PRE_SEND_RETRY, classifyWriteFailure(SocketTimeoutException("connect timed out"), null))
        assertEquals(WriteFailureKind.AMBIGUOUS_RECONCILE, classifyWriteFailure(SocketTimeoutException("read timed out"), null))
        assertEquals(WriteFailureKind.AMBIGUOUS_RECONCILE, classifyWriteFailure(EOFException("unexpected end of stream"), null))
        assertEquals(WriteFailureKind.AMBIGUOUS_RECONCILE, classifyWriteFailure(java.io.IOException("Connection reset by peer"), null))

        // V11: POST must NOT failover on 502/503/504
        val interceptor = ru.rubirds.app.data.remote.ApiFailoverInterceptor(
            primaryBaseUrl = "https://www.ru-birds.ru/api/mobile/v1/",
            cdnGatewayBaseUrl = "https://database2.ru-birds.ru/api/mobile/v1/",
            cdnDirect1cBaseUrl = "https://database2.ru-birds.ru/hs/mobile/v1/",
        )
        listOf(502, 503, 504).forEach { code ->
            assertFalse(
                "POST must not failover on HTTP $code",
                interceptor.canFailoverOnHttpCode(ru.rubirds.app.data.remote.ApiOperationSafety.WRITE_STRICT, code, false),
            )
            assertTrue(
                "GET must still failover on HTTP $code",
                interceptor.canFailoverOnHttpCode(ru.rubirds.app.data.remote.ApiOperationSafety.READ_IDEMPOTENT, code, false),
            )
        }
    }

    @Test
    fun t14_r04_migration3To4IsNonDestructiveAndPreservesMigration2To3() {
        assertEquals(3, RuBirdsDatabase.MIGRATION_2_3_STATEMENTS.size)
        val m34 = RuBirdsDatabase.MIGRATION_3_4_STATEMENTS
        assertEquals(1, m34.size)
        assertTrue(m34[0].contains("ADD COLUMN pendingOperationId"))
        assertFalse(m34[0].contains("DROP TABLE", ignoreCase = true))
        assertFalse(m34[0].contains("DELETE FROM", ignoreCase = true))
    }

    @Test
    fun t30_r10_errorStateAloneDoesNotMarkActiveTodayDraftAsCompleted() {
        val activeWithError = CardEntity(
            localId = "c-err",
            dateIso = "2026-12-26T10:00:00",
            lifecycle = CardLifecycle.ACTIVE.name,
            syncState = CardSyncState.ERROR.name,
        )
        assertFalse(CardPolicy.isExplicitlyCompleted(activeWithError))
        assertTrue(CardPolicy.isActiveFieldCard(activeWithError, today))

        val yesterdayActive = activeWithError.copy(dateIso = "2026-12-25T10:00:00", syncState = CardSyncState.DRAFT.name)
        assertFalse(CardPolicy.isActiveFieldCard(yesterdayActive, today))
        assertTrue(CardPolicy.isCompletedCard(yesterdayActive, today))

        val reconciling = activeWithError.copy(syncState = CardSyncState.NEEDS_RECONCILIATION.name)
        assertTrue(CardPolicy.isExplicitlyCompleted(reconciling))
        assertTrue(CardPolicy.isCompletedCard(reconciling, today))
    }

    @Test
    fun t31_r11_cardYearParsingPreventsCurrentYearBannerForPastYearCard() {
        val oldCardYear = parseCardCalendarDay("2022-05-14T08:00:00")?.year
        assertEquals(2022, oldCardYear)
        assertFalse(oldCardYear == today.year)

        val todayCardYear = parseCardCalendarDay("2026-12-26T08:00:00")?.year
        assertEquals(2026, todayCardYear)
        assertTrue(todayCardYear == today.year)
    }
}
