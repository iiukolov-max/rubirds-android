import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.local.CardEntity
import ru.rubirds.app.data.local.CardLifecycle
import ru.rubirds.app.data.local.CardSyncState
import ru.rubirds.app.data.remote.NetworkModule
import ru.rubirds.app.data.remote.dto.ApiErrorDto
import ru.rubirds.app.data.remote.dto.MeResponseDto
import ru.rubirds.app.data.remote.dto.ObservationsPageResponseDto
import ru.rubirds.app.data.repository.CardOperation
import ru.rubirds.app.data.repository.CardPolicy
import ru.rubirds.app.data.repository.PolicyResult
import ru.rubirds.app.data.repository.sanitizeUserCardUpdate
import ru.rubirds.app.util.GeoUtils
import java.time.LocalDate

class PlanV4RegressionTest {

    private val today = LocalDate.of(2026, 12, 26)

    @Test
    fun task01_observersAreProtectedOnExistingCompletedCard() {
        val existing = CardEntity(
            localId = "c1",
            serverId = "srv-1",
            dateIso = "2026-12-20T09:00:00",
            observersCsv = "Иванов И.И., Петров П.П.",
            lifecycle = CardLifecycle.COMPLETED.name,
            syncState = CardSyncState.SYNCED.name,
        )
        val tampered = existing.copy(observersCsv = "Чужой Наблюдатель")
        val sanitized = sanitizeUserCardUpdate(existing, tampered, today)
        assertEquals("Иванов И.И., Петров П.П.", sanitized.observersCsv)
    }

    @Test
    fun task03_uploadCardBlockedWhileNeedsReconciliationOrPendingUpload() {
        val reconciling = CardEntity(
            localId = "c2",
            dateIso = "2026-12-26T09:00:00",
            lifecycle = CardLifecycle.COMPLETED.name,
            syncState = CardSyncState.NEEDS_RECONCILIATION.name,
        )
        assertTrue(CardPolicy.check(reconciling, CardOperation.UPLOAD_CARD, today, observationsCount = 5) is PolicyResult.Denied)

        val alreadyQueued = reconciling.copy(syncState = CardSyncState.PENDING_UPLOAD.name)
        assertTrue(CardPolicy.check(alreadyQueued, CardOperation.UPLOAD_CARD, today, observationsCount = 5) is PolicyResult.Denied)

        val finished = reconciling.copy(syncState = CardSyncState.FINISHED.name)
        assertEquals(PolicyResult.Allowed, CardPolicy.check(finished, CardOperation.UPLOAD_CARD, today, observationsCount = 5))
    }

    @Test
    fun task06_task09_dtosDeserializeTargetedLookupAndRowFieldWithBackwardCompat() {
        val meNew = NetworkModule.json.decodeFromString(MeResponseDto.serializer(), """{"ok":true,"cardVersions":true,"targetedCardLookup":true}""")
        assertTrue(meNew.targetedCardLookup)
        val meOld = NetworkModule.json.decodeFromString(MeResponseDto.serializer(), """{"ok":true,"cardVersions":true}""")
        assertEquals(false, meOld.targetedCardLookup)

        val pageTargeted = NetworkModule.json.decodeFromString(
            ObservationsPageResponseDto.serializer(),
            """{"ok":true,"targeted":true,"matchState":"FOUND","total":1,"items":[]}""",
        )
        assertTrue(pageTargeted.targeted)
        assertEquals("FOUND", pageTargeted.matchState)

        val errWithRow = NetworkModule.json.decodeFromString(
            ApiErrorDto.serializer(),
            """{"ok":false,"errorCode":"INVALID_COUNT","error":"Строка 2: Некорректное количество","row":2,"field":"count"}""",
        )
        assertEquals(2, errWithRow.row)
        assertEquals("count", errWithRow.field)

        val errOld = NetworkModule.json.decodeFromString(
            ApiErrorDto.serializer(),
            """{"ok":false,"errorCode":"DELETED_CARD","error":"Удалена"}""",
        )
        assertNull(errOld.row)
        assertNull(errOld.field)
    }

    @Test
    fun task08_unifiedGeoUtilsParsesDecimalAndStrictDmsAndRejectsInvalid() {
        // Canonical 6-decimal format
        assertEquals("55.755800, 37.617300", GeoUtils.formatGps(55.7558, 37.6173))

        // Decimal with comma, semicolon, space, negative (S/W)
        val dec1 = GeoUtils.parseGps("55.755800, 37.617300")
        assertNotNull(dec1)
        assertEquals(55.7558, dec1!!.lat, 1e-6)
        assertEquals(37.6173, dec1.lon, 1e-6)

        val decSemi = GeoUtils.parseGps("-33.8688; -151.2093")
        assertNotNull(decSemi)
        assertEquals(-33.8688, decSemi!!.lat, 1e-6)
        assertEquals(-151.2093, decSemi.lon, 1e-6)

        // Strict DMS (north/east and south/west)
        val dmsNE = GeoUtils.parseGps("""56°35'9.15"N 104°7'0.04"E""")
        assertNotNull(dmsNE)
        assertEquals(56.0 + 35.0 / 60.0 + 9.15 / 3600.0, dmsNE!!.lat, 1e-6)
        assertEquals(104.0 + 7.0 / 60.0 + 0.04 / 3600.0, dmsNE.lon, 1e-6)

        val dmsSW = GeoUtils.parseGps("""12°30'0"S 77°0'36"W""")
        assertNotNull(dmsSW)
        assertEquals(-12.5, dmsSW!!.lat, 1e-6)
        assertEquals(-77.01, dmsSW.lon, 1e-6)

        // Invalid values rejected
        assertNull(GeoUtils.parseGps("91.0, 37.0"))
        assertNull(GeoUtils.parseGps("55.0, 181.0"))
        assertNull(GeoUtils.parseGps("""56°65'0"N 37°0'0"E"""))
        assertNull(GeoUtils.parseGps("55.75"))
        assertNull(GeoUtils.parseGps(""))
    }

    @Test
    fun completedTodayCardAllowsExplicitGpsOnlyAndPastDayCardStillBlocksGps() {
        val completedToday = CardEntity(
            localId = "c-today",
            dateIso = "2026-12-26T09:00:00",
            lifecycle = CardLifecycle.COMPLETED.name,
            syncState = CardSyncState.SYNCED.name,
        )
        val completedYesterday = completedToday.copy(
            localId = "c-yesterday",
            dateIso = "2026-12-25T18:00:00",
        )
        val deletedToday = completedToday.copy(
            localId = "c-deleted",
            deletionMark = true,
            syncState = CardSyncState.PENDING_DELETE.name,
        )

        // Policy helper
        assertTrue(CardPolicy.canUseExplicitCurrentGps(completedToday, today))
        assertEquals(false, CardPolicy.canUseExplicitCurrentGps(completedYesterday, today))
        assertEquals(false, CardPolicy.canUseExplicitCurrentGps(deletedToday, today))

        // Auto / cached GPS remains denied even for today's completed card
        assertTrue(
            CardPolicy.validateHistoricalCoordinates(
                55.75, 37.61,
                ru.rubirds.app.data.repository.CoordinateSource.LIVE_GPS,
                allowExplicitTodayGps = true,
            ) is PolicyResult.Denied
        )
        assertTrue(
            CardPolicy.validateHistoricalCoordinates(
                55.75, 37.61,
                ru.rubirds.app.data.repository.CoordinateSource.CACHED_GPS,
                allowExplicitTodayGps = true,
            ) is PolicyResult.Denied
        )

        // Explicit user-initiated GPS allowed for today's completed card, denied for past day
        assertEquals(
            PolicyResult.Allowed,
            CardPolicy.validateHistoricalCoordinates(
                55.75, 37.61,
                ru.rubirds.app.data.repository.CoordinateSource.EXPLICIT_TODAY_GPS,
                allowExplicitTodayGps = true,
            ),
        )
        assertTrue(
            CardPolicy.validateHistoricalCoordinates(
                55.75, 37.61,
                ru.rubirds.app.data.repository.CoordinateSource.EXPLICIT_TODAY_GPS,
                allowExplicitTodayGps = false,
            ) is PolicyResult.Denied
        )
        assertTrue(
            CardPolicy.validateHistoricalCoordinates(
                null, null,
                ru.rubirds.app.data.repository.CoordinateSource.EXPLICIT_TODAY_GPS,
                allowExplicitTodayGps = true,
            ) is PolicyResult.Denied
        )
    }
}
