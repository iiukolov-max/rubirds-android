package ru.rubirds.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import ru.rubirds.app.data.local.*
import ru.rubirds.app.data.remote.NetworkModule
import ru.rubirds.app.data.remote.RuBirdsApi
import ru.rubirds.app.security.PrefsStore
import ru.rubirds.app.security.SessionStore
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

/**
 * RC8 regression tests for explicit manual coordinate editing across:
 * - gpsInHeader == false (uploaded historical cards & completed local unsent cards)
 * - gpsInHeader == true (individual row denied; atomic common point update across all rows + commonGpsUpdateV1)
 * - gpsInHeader == null (unknown mode denied)
 * - Non-standard DMS GPS preserved untouched when explicitCoordinateChange == false
 * - Observation timeStr strictly immutable during editing
 * - Discard edit restores original coordinates; offline edit + later sync; completed local card in queue
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class Rc8CoordinateEditTest {

    private lateinit var context: Context
    private lateinit var db: RuBirdsDatabase
    private lateinit var server: MockWebServer
    private lateinit var api: RuBirdsApi
    private lateinit var sessionStore: SessionStore
    private lateinit var prefsStore: PrefsStore
    private lateinit var repo: RuBirdsRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, RuBirdsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        server = MockWebServer()
        server.start()
        api = Retrofit.Builder()
            .baseUrl(server.url("/api/mobile/v1/"))
            .client(OkHttpClient.Builder().retryOnConnectionFailure(false).build())
            .addConverterFactory(NetworkModule.json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(RuBirdsApi::class.java)
        val sp = context.getSharedPreferences("rc8_coord_${System.nanoTime()}", Context.MODE_PRIVATE)
        sessionStore = SessionStore(sp)
        sessionStore.saveAuthenticatedSession("tester", "pw", "OBS1", "Тестер", false, false, true)
        prefsStore = PrefsStore(context)
        prefsStore.update {
            it.copy(regionalStatusLoaded = true, hybridFlagsLoaded = true, lastCatalogsSyncAt = System.currentTimeMillis())
        }
        repo = RuBirdsRepository(context, db, api, sessionStore, prefsStore)
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    @Test
    fun `RC8 gpsInHeader=false allows explicit coordinate change on completed uploaded card and preserves timeStr, dateIso, completedAt, track`() = runBlocking {
        val postCount = AtomicInteger(0)
        var lastBody = ""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true,"commonGpsUpdateV1":true}"""
                    )
                    request.method == "POST" && path.contains("/observations") -> {
                        postCount.incrementAndGet()
                        lastBody = request.body.readUtf8()
                        MockResponse().setResponseCode(200).setBody(
                            """{"ok":true,"id":"srv-81","number":"81","externalId":"e81","posted":true,"deletionMark":false,"version":"v2","gpsInHeader":false,"rowMapping":[{"clientRowId":"o1","rowIndex":1},{"clientRowId":"o2","rowIndex":2}]}"""
                        )
                    }
                    else -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"total":0,"items":[]}""")
                }
            }
        }

        db.cardDao().upsertCard(
            CardEntity(
                localId = "c81",
                serverId = "srv-81",
                number = "81",
                externalId = "e81",
                dateIso = "2026-11-10T08:00:00",
                serverVersion = "v1",
                gpsInHeader = false,
                completedAt = 99999L,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        db.cardDao().upsertObservations(
            listOf(
                ObservationEntity("o1", "c81", 0, "100", "Рябинник", "Turdus pilaris", 2, gps = "55.750000, 37.610000", latitude = 55.75, longitude = 37.61, timeStr = "08:15", serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1"),
                ObservationEntity("o2", "c81", 1, "200", "Зяблик", "Fringilla coelebs", 1, gps = "55.760000, 37.620000", latitude = 55.76, longitude = 37.62, timeStr = "08:20", serverRowIndex = 2, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1"),
            )
        )
        db.cardDao().insertTrackPoint(TrackPointEntity(cardLocalId = "c81", recordedAtIso = "2026-11-10T08:05:00", latitude = 55.75, longitude = 37.61))

        val obs1 = db.cardDao().getCardWithDetails("c81")!!.observations.first { it.localObsId == "o1" }
        // Attempt to change coordinates explicitly AND pass a different timeStr -> coords must update, timeStr must stay 08:15!
        val res = repo.updateObservation(
            obs1.copy(latitude = 55.80, longitude = 37.70, timeStr = "09:99"),
            today = LocalDate.of(2026, 12, 26),
            explicitCoordinateChange = true,
        )
        assertTrue(res.isAllowed)

        val updated = db.cardDao().getCardWithDetails("c81")!!
        val u1 = updated.observations.first { it.localObsId == "o1" }
        val u2 = updated.observations.first { it.localObsId == "o2" }
        assertEquals(55.80, u1.latitude!!, 1e-5)
        assertEquals(37.70, u1.longitude!!, 1e-5)
        assertEquals("08:15", u1.timeStr) // time immutable!
        // Only o1 changed; o2 untouched
        assertEquals(55.76, u2.latitude!!, 1e-5)
        assertEquals("2026-11-10T08:00:00", updated.card.dateIso)
        assertEquals(99999L, updated.card.completedAt)
        assertEquals(1, updated.trackPoints.size)

        assertTrue(repo.queueCardForUpload("c81"))
        repo.syncAll()
        assertEquals(1, postCount.get())
        assertTrue("Expected updated coords in POST: $lastBody", lastBody.contains("55.80"))
        assertEquals(CardSyncState.SYNCED.name, db.cardDao().getCardWithDetails("c81")!!.card.syncState)
    }

    @Test
    fun `RC8 non-standard DMS GPS is preserved untouched when explicitCoordinateChange is false`() = runBlocking {
        val rawDms = "55°45'12\"N 37°36'45\"E"
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c82",
                serverId = "srv-82",
                dateIso = "2024-05-01T07:00:00",
                serverVersion = "v1",
                gpsInHeader = false,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity("o82", "c82", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = rawDms, latitude = null, longitude = null, timeStr = "07:30", serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1")
        )
        val cur = db.cardDao().getCardWithDetails("c82")!!.observations.single()
        val res = repo.updateObservation(
            cur.copy(count = 5, note = "Исправлено количество", latitude = 59.93, longitude = 30.31),
            explicitCoordinateChange = false,
        )
        assertTrue(res.isAllowed)
        val after = db.cardDao().getCardWithDetails("c82")!!.observations.single()
        assertEquals(5, after.count)
        assertEquals("Исправлено количество", after.note)
        assertEquals(rawDms, after.gps)
        assertNull(after.latitude)
        assertNull(after.longitude)
    }

    @Test
    fun `RC8 gpsInHeader=true denies individual row edit but allows atomic common point update across all rows and sends updateCommonGps`() = runBlocking {
        val postCount = AtomicInteger(0)
        var lastBody = ""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true,"commonGpsUpdateV1":true}"""
                    )
                    request.method == "POST" && path.contains("/observations") -> {
                        postCount.incrementAndGet()
                        lastBody = request.body.readUtf8()
                        MockResponse().setResponseCode(200).setBody(
                            """{"ok":true,"id":"srv-83","number":"83","externalId":"e83","posted":true,"deletionMark":false,"version":"v2","gpsInHeader":true,"rowMapping":[{"clientRowId":"o83-1","rowIndex":1},{"clientRowId":"o83-2","rowIndex":2}]}"""
                        )
                    }
                    else -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"total":0,"items":[]}""")
                }
            }
        }

        db.cardDao().upsertCard(
            CardEntity(
                localId = "c83",
                serverId = "srv-83",
                number = "83",
                externalId = "e83",
                dateIso = "2026-10-01T08:00:00",
                serverVersion = "v1",
                gpsInHeader = true,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        db.cardDao().upsertObservations(
            listOf(
                ObservationEntity("o83-1", "c83", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.750000, 37.610000", latitude = 55.75, longitude = 37.61, serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1"),
                ObservationEntity("o83-2", "c83", 1, "200", "Зяблик", "Fringilla coelebs", 2, gps = "55.750000, 37.610000", latitude = 55.75, longitude = 37.61, serverRowIndex = 2, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1"),
            )
        )

        // Individual row coordinate change MUST be denied
        val o1 = db.cardDao().getCardWithDetails("c83")!!.observations.first()
        val indRes = repo.updateObservation(o1.copy(latitude = 56.0, longitude = 38.0), explicitCoordinateChange = true)
        assertTrue(indRes is PolicyResult.Denied)

        // Atomic common point update MUST update ALL rows and preserve gpsInHeader=true
        val commonRes = repo.updateCommonCardCoordinates("c83", 56.1234, 38.5678)
        assertTrue(commonRes.isAllowed)
        val after = db.cardDao().getCardWithDetails("c83")!!
        assertEquals(true, after.card.gpsInHeader)
        assertTrue(after.observations.all { it.latitude == 56.1234 && it.longitude == 38.5678 })
        assertTrue(analyzeCommonGps(true, after.observations) is CommonGpsState.CommonConsistent)

        assertTrue(repo.queueCardForUpload("c83"))
        repo.syncAll()
        assertEquals(1, postCount.get())
        assertTrue("Expected updateCommonGps=true in POST: $lastBody", lastBody.contains("\"updateCommonGps\":true"))
        assertTrue("Expected newCommonGps in POST: $lastBody", lastBody.contains("56.1234"))
    }

    @Test
    fun `RC8 gpsInHeader=null blocks manual coordinate edit`() = runBlocking {
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c84",
                serverId = "srv-84",
                dateIso = "2026-10-01T08:00:00",
                serverVersion = "v1",
                gpsInHeader = null,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity("o84", "c84", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "", origin = ObservationOrigin.SERVER_UNRESOLVED.name)
        )
        assertFalse(canManuallyEditObservationCoordinates(null))
        val o = db.cardDao().getCardWithDetails("c84")!!.observations.single()
        val res = repo.updateObservation(o.copy(latitude = 55.75, longitude = 37.61), explicitCoordinateChange = true)
        assertTrue(res is PolicyResult.Denied)
    }

    @Test
    fun `RC8 completed unsent local card allows manual coordinate edit and discardEdit restores original coords`() = runBlocking {
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c85",
                serverId = "",
                externalId = "e85",
                dateIso = "2026-12-20T09:00:00",
                gpsInHeader = false,
                completedAt = 77777L,
                syncState = CardSyncState.FINISHED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity("o85", "c85", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.700000, 37.600000", latitude = 55.70, longitude = 37.60, timeStr = "09:10", origin = ObservationOrigin.LOCAL_NEW.name)
        )

        // 1. Edit in isolated session and discard -> original coords restored
        repo.beginEdit("c85").getOrThrow()
        repo.mutateEdit("c85", requiredObservationId = "o85") { _, snap ->
            snap.copy(observations = snap.observations.map { it.copy(latitude = 56.0, longitude = 38.0, gps = "56.000000, 38.000000") })
        }
        repo.discardEdit("c85")
        assertEquals(55.70, db.cardDao().getCardWithDetails("c85")!!.observations.single().latitude!!, 1e-5)

        // 2. Direct update on completed local card -> succeeds, preserves completedAt & dateIso & timeStr
        val cur = db.cardDao().getCardWithDetails("c85")!!.observations.single()
        assertTrue(repo.updateObservation(cur.copy(latitude = 55.90, longitude = 37.80), explicitCoordinateChange = true).isAllowed)
        val finalBundle = db.cardDao().getCardWithDetails("c85")!!
        assertEquals(55.90, finalBundle.observations.single().latitude!!, 1e-5)
        assertEquals(77777L, finalBundle.card.completedAt)
        assertEquals("2026-12-20T09:00:00", finalBundle.card.dateIso)
        assertEquals("09:10", finalBundle.observations.single().timeStr)
    }

    @Test
    fun `RC8 old server without commonGpsUpdateV1 allows editing other fields but blocks common GPS change`() = runBlocking {
        val postCount = AtomicInteger(0)
        var lastBody = ""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                return when {
                    p.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true,"commonGpsUpdateV1":false}"""
                    )
                    p.contains("/observations") && request.method == "POST" -> {
                        postCount.incrementAndGet()
                        lastBody = request.body.readUtf8()
                        MockResponse().setResponseCode(200).setBody(
                            """{"ok":true,"id":"srv-86","number":"86","externalId":"e86","posted":true,"deletionMark":false,"version":"v2","modifiedAt":"2026-12-26T12:00:00","trackPoints":0,"gpsInHeader":true,"rowMapping":[{"clientRowId":"o86-1","rowIndex":1}]}"""
                        )
                    }
                    else -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"items":[]}""")
                }
            }
        }
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c86",
                serverId = "srv-86",
                externalId = "e86",
                dateIso = "2026-10-01T08:00:00",
                serverVersion = "v1",
                gpsInHeader = true,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity("o86-1", "c86", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.750000, 37.610000", latitude = 55.75, longitude = 37.61, serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1")
        )

        // 1. Edit only comment (NOT common GPS) -> MUST succeed on old server with updateCommonGps=false
        repo.beginEdit("c86").getOrThrow()
        repo.mutateEdit("c86") { _, snap -> snap.copy(comment = "Обычная правка") }
        assertEquals(CommitEditOutcome.COMMITTED_WITH_CHANGES, repo.commitEdit("c86").getOrThrow().outcome)
        assertFalse(db.cardDao().getCardWithDetails("c86")!!.card.commonGpsUpdatePending)
        assertTrue(repo.queueCardForUpload("c86"))
        repo.syncAll()
        assertEquals(1, postCount.get())
        assertTrue("Expected updateCommonGps=false: $lastBody", !lastBody.contains("\"updateCommonGps\":true"))
        assertEquals(CardSyncState.SYNCED.name, db.cardDao().getCardWithDetails("c86")!!.card.syncState)

        // 2. Now explicitly change common GPS on old server -> MUST block locally without POST and preserve local edits
        repo.beginEdit("c86").getOrThrow()
        repo.mutateEdit("c86") { bundle, snap -> applyCommonCoordinatesToSnapshot(snap, bundle, 56.1111, 38.2222) }
        assertEquals(CommitEditOutcome.COMMITTED_WITH_CHANGES, repo.commitEdit("c86").getOrThrow().outcome)
        assertTrue(db.cardDao().getCardWithDetails("c86")!!.card.commonGpsUpdatePending)
        assertTrue(repo.queueCardForUpload("c86"))
        repo.syncAll()
        assertEquals("Old server without commonGpsUpdateV1 must NOT receive POST for common GPS change", 1, postCount.get())
        val blocked = db.cardDao().getCardWithDetails("c86")!!
        assertEquals(CardSyncState.ERROR.name, blocked.card.syncState)
        assertTrue(blocked.card.lastError.contains("изменение общей точки"))
        assertEquals(56.1111, blocked.observations.single().latitude!!, 1e-5)
    }

    @Test
    fun `RC8 guaranteed local card (gpsInHeader=false) allows manual coordinate edit in DRAFT and COMPLETED states without commonGpsUpdateV1`() = runBlocking {
        val postCount = AtomicInteger(0)
        var lastBody = ""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                return when {
                    p.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true,"commonGpsUpdateV1":false}"""
                    )
                    p.contains("/observations") && request.method == "POST" -> {
                        postCount.incrementAndGet()
                        lastBody = request.body.readUtf8()
                        MockResponse().setResponseCode(200).setBody(
                            """{"ok":true,"id":"srv-87","number":"87","externalId":"e87","posted":true,"deletionMark":false,"version":"v1","modifiedAt":"2026-12-26T12:00:00","trackPoints":1,"gpsInHeader":false,"rowMapping":[{"clientRowId":"o87-1","rowIndex":1}]}"""
                        )
                    }
                    else -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"items":[]}""")
                }
            }
        }
        // Uncertain card (no serverId, but pendingOperationId present) is NOT guaranteed local-only
        val uncertain = CardEntity(
            localId = "c87-unc",
            serverId = "",
            pendingOperationId = "op-123",
            dateIso = "2026-12-20T09:00:00",
            gpsInHeader = true,
            syncState = CardSyncState.NEEDS_RECONCILIATION.name,
            lifecycle = CardLifecycle.COMPLETED.name,
        )
        assertFalse(isGuaranteedLocalOnlyCard(uncertain))

        // 1. Active (DRAFT) local card with gpsInHeader=false -> manual coordinate edit allowed
        val todayIso = LocalDate.now().toString() + "T09:00:00"
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c87-draft",
                serverId = "",
                externalId = "e87d",
                dateIso = todayIso,
                gpsInHeader = false,
                syncState = CardSyncState.DRAFT.name,
                lifecycle = CardLifecycle.ACTIVE.name,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity("o87-d", "c87-draft", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.700000, 37.600000", latitude = 55.70, longitude = 37.60, origin = ObservationOrigin.LOCAL_NEW.name)
        )
        val draftObs = db.cardDao().getCardWithDetails("c87-draft")!!.observations.single()
        assertTrue(repo.updateObservation(draftObs.copy(latitude = 55.81, longitude = 37.71), explicitCoordinateChange = true).isAllowed)
        assertEquals(55.81, db.cardDao().getCardWithDetails("c87-draft")!!.observations.single().latitude!!, 1e-5)

        // 2. Guaranteed local COMPLETED card (gpsInHeader=false, phone always creates individual-GPS cards)
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c87",
                serverId = "",
                externalId = "e87",
                dateIso = "2026-12-20T09:00:00",
                gpsInHeader = false,
                completedAt = 55555L,
                syncState = CardSyncState.FINISHED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity("o87-1", "c87", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.700000, 37.600000", latitude = 55.70, longitude = 37.60, origin = ObservationOrigin.LOCAL_NEW.name)
        )
        db.cardDao().insertTrackPoint(TrackPointEntity(cardLocalId = "c87", recordedAtIso = "2026-12-20T09:05:00", latitude = 55.701, longitude = 37.601))

        assertTrue(isGuaranteedLocalOnlyCard(db.cardDao().getCardWithDetails("c87")!!.card))
        // updateCommonCardCoordinates is DENIED on gpsInHeader=false
        assertTrue(repo.updateCommonCardCoordinates("c87", 56.25, 38.75) is PolicyResult.Denied)
        // Individual manual coordinate edit is ALLOWED
        val compObs = db.cardDao().getCardWithDetails("c87")!!.observations.single()
        assertTrue(repo.updateObservation(compObs.copy(latitude = 56.25, longitude = 38.75), explicitCoordinateChange = true).isAllowed)
        val afterLocalEdit = db.cardDao().getCardWithDetails("c87")!!
        assertFalse(afterLocalEdit.card.commonGpsUpdatePending)
        assertEquals(CardLifecycle.COMPLETED.name, afterLocalEdit.card.lifecycle)
        assertEquals(55555L, afterLocalEdit.card.completedAt)
        assertEquals(1, afterLocalEdit.trackPoints.size)

        assertTrue(repo.queueCardForUpload("c87"))
        repo.syncAll()
        assertEquals(1, postCount.get())
        assertTrue("Local card initial upload must send gpsInHeader=false and updateCommonGps=false: $lastBody", !lastBody.contains("\"updateCommonGps\":true") && !lastBody.contains("\"gpsInHeader\":true"))
        assertTrue(lastBody.contains("56.250000, 38.750000"))
        assertEquals(CardSyncState.SYNCED.name, db.cardDao().getCardWithDetails("c87")!!.card.syncState)
    }

    @Test
    fun `RC8 persisted edit session survives process restart and reverting to original coords clears intent`() = runBlocking {
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c88",
                serverId = "srv-88",
                externalId = "e88",
                dateIso = "2026-10-01T08:00:00",
                serverVersion = "v1",
                gpsInHeader = true,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity("o88-1", "c88", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.750000, 37.610000", latitude = 55.75, longitude = 37.61, serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1")
        )

        repo.beginEdit("c88").getOrThrow()
        repo.mutateEdit("c88") { bundle, snap -> applyCommonCoordinatesToSnapshot(snap, bundle, 56.5, 38.5) }

        // Simulate process restart by reading persisted CardEditSessionEntity directly from Room
        val persisted = db.editSessionDao().get("tester", "c88")!!
        val decoded = ru.rubirds.app.data.remote.NetworkModule.json.decodeFromString<EditableCardSnapshot>(persisted.cardSnapshotJson)
        assertTrue(decoded.commonGpsUpdateRequested)
        assertEquals("55.750000, 37.610000", decoded.commonGpsBaselineRaw)

        // Reverting back to original coordinates clears intent and detects no meaningful changes
        repo.mutateEdit("c88") { bundle, snap -> applyCommonCoordinatesToSnapshot(snap, bundle, 55.75, 37.61) }
        val commitReverted = repo.commitEdit("c88").getOrThrow()
        assertEquals(CommitEditOutcome.NO_CHANGES_DISCARDED, commitReverted.outcome)
        assertFalse(db.cardDao().getCardWithDetails("c88")!!.card.commonGpsUpdatePending)
    }

    @Test
    fun `RC8 network drop after POST moves to NEEDS_RECONCILIATION without duplicate POST`() = runBlocking {
        val postCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                return when {
                    p.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true,"commonGpsUpdateV1":true}"""
                    )
                    p.contains("/observations") && request.method == "POST" -> {
                        postCount.incrementAndGet()
                        MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
                    }
                    else -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"items":[]}""")
                }
            }
        }
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c89",
                serverId = "srv-89",
                externalId = "e89",
                dateIso = "2026-10-01T08:00:00",
                serverVersion = "v1",
                gpsInHeader = true,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity("o89-1", "c89", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.750000, 37.610000", latitude = 55.75, longitude = 37.61, serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1")
        )
        assertTrue(repo.updateCommonCardCoordinates("c89", 56.2, 38.2).isAllowed)
        assertTrue(repo.queueCardForUpload("c89"))
        repo.syncAll()
        assertEquals(1, postCount.get())
        assertEquals(CardSyncState.NEEDS_RECONCILIATION.name, db.cardDao().getCardWithDetails("c89")!!.card.syncState)
        // Second syncAll must NOT repeat POST automatically
        repo.syncAll()
        assertEquals(1, postCount.get())
    }

    @Test
    fun `RC8 HTTP 409 conflict, 500 rollback, and 403 co-observer preserve local data safely`() = runBlocking {
        var nextStatus = 409
        var nextBody = """{"ok":false,"errorCode":"VERSION_CONFLICT","error":"Сравните версии","current":{"id":"srv-90","number":"90","externalId":"e90","date":"2026-10-01T08:00:00","version":"v9","modifiedAt":"2026-12-26T12:00:00","posted":true,"deletionMark":false,"gpsInHeader":true,"observations":[{"rowIndex":1,"taxonCode":"100","ru":"Рябинник","lat":"Turdus pilaris","count":1,"gps":"55.750000, 37.610000"}]}}"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                return when {
                    p.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true,"commonGpsUpdateV1":true}"""
                    )
                    p.contains("/observations") && request.method == "POST" -> MockResponse().setResponseCode(nextStatus).setBody(nextBody)
                    else -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"items":[]}""")
                }
            }
        }
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c90",
                serverId = "srv-90",
                externalId = "e90",
                dateIso = "2026-10-01T08:00:00",
                serverVersion = "v1",
                gpsInHeader = true,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity("o90-1", "c90", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.750000, 37.610000", latitude = 55.75, longitude = 37.61, serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1")
        )
        assertTrue(repo.updateCommonCardCoordinates("c90", 56.3, 38.3).isAllowed)

        // 1. 409 VERSION_CONFLICT
        assertTrue(repo.queueCardForUpload("c90"))
        repo.syncAll()
        val c409 = db.cardDao().getCardWithDetails("c90")!!.card
        assertTrue("Expected conflictJson to be populated (state=${c409.syncState}, err=${c409.lastError}): ${c409.conflictJson}", c409.conflictJson.isNotBlank() && c409.conflictJson.contains("srv-90"))
        assertTrue(c409.commonGpsUpdatePending)

        // 2. 500 SAVE_ERROR (transaction rollback on 1C repost failure)
        db.cardDao().upsertCard(c409.copy(conflictJson = "", syncState = CardSyncState.PENDING_UPLOAD.name))
        nextStatus = 500
        nextBody = """{"ok":false,"errorCode":"SAVE_ERROR","error":"Ошибка проведения документа"}"""
        repo.syncAll()
        val c500 = db.cardDao().getCardWithDetails("c90")!!.card
        assertTrue(c500.commonGpsUpdatePending)
        assertEquals(56.3, db.cardDao().getCardWithDetails("c90")!!.observations.single().latitude!!, 1e-5)

        // 3. 403 FORBIDDEN_COOBSERVER
        db.cardDao().upsertCard(c500.copy(syncState = CardSyncState.PENDING_UPLOAD.name))
        nextStatus = 403
        nextBody = """{"ok":false,"errorCode":"FORBIDDEN_COOBSERVER","error":"Изменять и удалять карточку может только её автор (владелец)."}"""
        repo.syncAll()
        val c403 = db.cardDao().getCardWithDetails("c90")!!.card
        assertEquals(CardSyncState.ERROR.name, c403.syncState)
        assertTrue(c403.lastError.contains("автор"))
    }

    @Test
    fun `RC8 geoprivacy AccessRestricted coordinates are never disclosed or overwritten on non-coord edit`() = runBlocking {
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c91",
                serverId = "srv-91",
                dateIso = "2026-10-01T08:00:00",
                serverVersion = "v1",
                gpsInHeader = false,
                hideGps = true,
                temporarilyHidden = true,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity("o91", "c91", 0, "100", "Филин", "Bubo bubo", 1, gps = "Доступ ограничен", latitude = null, longitude = null, origin = ObservationOrigin.SERVER_LINKED.name, serverRowIndex = 1, rowIndexVersion = "v1")
        )
        val o = db.cardDao().getCardWithDetails("c91")!!.observations.single()
        assertEquals(ru.rubirds.app.util.GpsParseResult.AccessRestricted, ru.rubirds.app.util.GeoUtils.resolveGps(o.gps, accessRestricted = true))
        val res = repo.updateObservation(o.copy(note = "Уточнение биотопа"), explicitCoordinateChange = false)
        assertTrue(res.isAllowed)
        val after = db.cardDao().getCardWithDetails("c91")!!.observations.single()
        assertEquals("Доступ ограничен", after.gps)
        assertNull(after.latitude)
        assertNull(after.longitude)
    }

    @Test
    fun `RC8 MIGRATION_8_9 preserves full v8 schema with cards, observations, track_points, edit_sessions, and pending sync`() {
        val dbDir = java.io.File(context.cacheDir.parentFile, "rc8-mig-test").apply { mkdirs() }
        val dbFile = java.io.File(dbDir, "mig89_full_${System.nanoTime()}.db")
        val sqlite = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            // Full v8 core tables: cards, observations, track_points, card_edit_sessions
            sqlite.execSQL(
                """
                CREATE TABLE cards (
                    localId TEXT PRIMARY KEY NOT NULL,
                    serverId TEXT NOT NULL DEFAULT '',
                    number TEXT NOT NULL DEFAULT '',
                    externalId TEXT NOT NULL DEFAULT '',
                    dateIso TEXT NOT NULL,
                    serverVersion TEXT NOT NULL DEFAULT '',
                    conflictJson TEXT NOT NULL DEFAULT '',
                    modifiedAt TEXT NOT NULL DEFAULT '',
                    regionCode TEXT NOT NULL DEFAULT '',
                    biotopeCode TEXT NOT NULL DEFAULT '',
                    weatherCode TEXT NOT NULL DEFAULT '',
                    route TEXT NOT NULL DEFAULT '',
                    comment TEXT NOT NULL DEFAULT '',
                    routeLengthKm REAL NOT NULL DEFAULT 0.0,
                    temperature REAL NOT NULL DEFAULT 0.0,
                    fullList INTEGER NOT NULL DEFAULT 0,
                    hideGps INTEGER NOT NULL DEFAULT 0,
                    noGbif INTEGER NOT NULL DEFAULT 0,
                    useTrack INTEGER NOT NULL DEFAULT 1,
                    feeder INTEGER NOT NULL DEFAULT 0,
                    temporarilyHidden INTEGER NOT NULL DEFAULT 0,
                    gpsInHeader INTEGER DEFAULT NULL,
                    posted INTEGER NOT NULL DEFAULT 0,
                    deletionMark INTEGER NOT NULL DEFAULT 0,
                    observersCsv TEXT NOT NULL DEFAULT '',
                    syncState TEXT NOT NULL DEFAULT 'DRAFT',
                    lifecycle TEXT NOT NULL DEFAULT 'ACTIVE',
                    completedAt INTEGER NOT NULL DEFAULT 0,
                    pendingOperationId TEXT NOT NULL DEFAULT '',
                    lastError TEXT NOT NULL DEFAULT '',
                    updatedLocallyAt INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
            sqlite.execSQL(
                """
                CREATE TABLE observations (
                    localObsId TEXT PRIMARY KEY NOT NULL,
                    cardLocalId TEXT NOT NULL,
                    sortOrder INTEGER NOT NULL,
                    taxonCode TEXT NOT NULL,
                    ruName TEXT NOT NULL,
                    latName TEXT NOT NULL,
                    count INTEGER NOT NULL DEFAULT 1,
                    note TEXT NOT NULL DEFAULT '',
                    gps TEXT NOT NULL DEFAULT '',
                    latitude REAL DEFAULT NULL,
                    longitude REAL DEFAULT NULL,
                    timeStr TEXT NOT NULL DEFAULT '',
                    criterionCode TEXT NOT NULL DEFAULT '',
                    biotopeCode TEXT NOT NULL DEFAULT '',
                    notWild INTEGER NOT NULL DEFAULT 0,
                    serverRowIndex INTEGER DEFAULT NULL,
                    origin TEXT NOT NULL DEFAULT 'LOCAL_NEW',
                    rowIndexVersion TEXT NOT NULL DEFAULT '',
                    baseMatchKey TEXT NOT NULL DEFAULT '',
                    FOREIGN KEY(cardLocalId) REFERENCES cards(localId) ON DELETE CASCADE
                )
                """.trimIndent()
            )
            sqlite.execSQL(
                """
                CREATE TABLE track_points (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    cardLocalId TEXT NOT NULL,
                    recordedAtIso TEXT NOT NULL,
                    latitude REAL NOT NULL,
                    longitude REAL NOT NULL,
                    accuracyMeters REAL NOT NULL DEFAULT 0,
                    speedMps REAL NOT NULL DEFAULT 0,
                    FOREIGN KEY(cardLocalId) REFERENCES cards(localId) ON DELETE CASCADE
                )
                """.trimIndent()
            )
            sqlite.execSQL(
                """
                CREATE TABLE card_edit_sessions (
                    ownerLogin TEXT NOT NULL,
                    cardLocalId TEXT NOT NULL,
                    baseUpdatedLocallyAt INTEGER NOT NULL,
                    baseServerVersion TEXT NOT NULL,
                    cardSnapshotJson TEXT NOT NULL,
                    hasChanges INTEGER NOT NULL,
                    draftObservationJson TEXT NOT NULL,
                    updatedAt INTEGER NOT NULL,
                    PRIMARY KEY(ownerLogin, cardLocalId)
                )
                """.trimIndent()
            )
            // Seed: (1) synced common-GPS card, (2) local draft with track, (3) NEEDS_RECONCILIATION card with pendingOperationId
            sqlite.execSQL("INSERT INTO cards (localId, serverId, dateIso, serverVersion, gpsInHeader, syncState, lifecycle, completedAt, pendingOperationId) VALUES ('c-sync', 'srv-1', '2026-10-01T08:00:00', 'v3', 1, 'SYNCED', 'COMPLETED', 1000, '')")
            sqlite.execSQL("INSERT INTO cards (localId, serverId, dateIso, serverVersion, gpsInHeader, syncState, lifecycle, completedAt, pendingOperationId) VALUES ('c-draft', '', '2026-12-27T09:00:00', '', 0, 'DRAFT', 'ACTIVE', 0, '')")
            sqlite.execSQL("INSERT INTO cards (localId, serverId, dateIso, serverVersion, gpsInHeader, syncState, lifecycle, completedAt, pendingOperationId) VALUES ('c-pending', 'srv-2', '2026-12-25T10:00:00', 'v1', 0, 'NEEDS_RECONCILIATION', 'COMPLETED', 2000, 'op-999')")
            sqlite.execSQL("INSERT INTO observations (localObsId, cardLocalId, sortOrder, taxonCode, ruName, latName, count, gps, latitude, longitude, serverRowIndex, origin, rowIndexVersion) VALUES ('o-1', 'c-sync', 0, '100', 'Рябинник', 'Turdus pilaris', 3, '55.75, 37.61', 55.75, 37.61, 1, 'SERVER_LINKED', 'v3')")
            sqlite.execSQL("INSERT INTO observations (localObsId, cardLocalId, sortOrder, taxonCode, ruName, latName, count, gps, latitude, longitude, origin) VALUES ('o-2', 'c-draft', 0, '200', 'Зяблик', 'Fringilla coelebs', 1, '55.76, 37.62', 55.76, 37.62, 'LOCAL_NEW')")
            sqlite.execSQL("INSERT INTO track_points (cardLocalId, recordedAtIso, latitude, longitude) VALUES ('c-draft', '2026-12-27T09:01:00', 55.76, 37.62)")
            sqlite.execSQL("INSERT INTO card_edit_sessions (ownerLogin, cardLocalId, baseUpdatedLocallyAt, baseServerVersion, cardSnapshotJson, hasChanges, draftObservationJson, updatedAt) VALUES ('tester', 'c-sync', 1000, 'v3', '{\"comment\":\"edit\"}', 1, '', 1500)")

            val wrapper = object : androidx.sqlite.db.SupportSQLiteDatabase by androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory()
                .create(
                    androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                        .name(dbFile.absolutePath)
                        .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(8) {
                            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                            override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                        }).build()
                ).writableDatabase {}
            RuBirdsDatabase.MIGRATION_8_9.migrate(wrapper)

            // Verify all 3 cards + new columns + pendingOperationId preserved
            wrapper.query("SELECT localId, syncState, pendingOperationId, commonGpsUpdatePending, commonGpsBaselineRaw FROM cards ORDER BY localId").use { c ->
                val rows = mutableListOf<List<String>>()
                while (c.moveToNext()) {
                    rows += listOf(c.getString(0), c.getString(1), c.getString(2), c.getInt(3).toString(), c.getString(4))
                }
                assertEquals(3, rows.size)
                assertEquals(listOf("c-draft", "DRAFT", "", "0", ""), rows[0])
                assertEquals(listOf("c-pending", "NEEDS_RECONCILIATION", "op-999", "0", ""), rows[1])
                assertEquals(listOf("c-sync", "SYNCED", "", "0", ""), rows[2])
            }
            // Verify observations, track_points, and card_edit_sessions intact
            wrapper.query("SELECT COUNT(*) FROM observations").use { c -> assertTrue(c.moveToFirst()); assertEquals(2, c.getInt(0)) }
            wrapper.query("SELECT COUNT(*) FROM track_points WHERE cardLocalId = 'c-draft'").use { c -> assertTrue(c.moveToFirst()); assertEquals(1, c.getInt(0)) }
            wrapper.query("SELECT cardSnapshotJson, hasChanges FROM card_edit_sessions WHERE ownerLogin = 'tester' AND cardLocalId = 'c-sync'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("{\"comment\":\"edit\"}", c.getString(0))
                assertEquals(1, c.getInt(1))
            }
            wrapper.close()
        } finally {
            sqlite.close()
            dbFile.delete()
        }
    }

    @Test
    fun `RC8 DMS boundary validation rejects 90d30m N, 180d30m E, trailing garbage, and 0,0`() {
        assertTrue(ru.rubirds.app.util.GeoUtils.resolveGps("90°30'N 37°37'E") is ru.rubirds.app.util.GpsParseResult.Unrecognized)
        assertTrue(ru.rubirds.app.util.GeoUtils.resolveGps("55°45'N 180°30'E") is ru.rubirds.app.util.GpsParseResult.Unrecognized)
        assertTrue(ru.rubirds.app.util.GeoUtils.resolveGps("55°45'N 37°37'E extra") is ru.rubirds.app.util.GpsParseResult.Unrecognized)
        assertTrue(ru.rubirds.app.util.GeoUtils.resolveGps("0°0'0\"N 0°0'0\"E") is ru.rubirds.app.util.GpsParseResult.Unrecognized)
        assertTrue(ru.rubirds.app.util.GeoUtils.resolveGps("0°N 0°E") is ru.rubirds.app.util.GpsParseResult.Unrecognized)
        assertTrue(ru.rubirds.app.util.GeoUtils.resolveGps("90°0'0\"N 180°0'0\"E") is ru.rubirds.app.util.GpsParseResult.Valid)
        assertTrue(ru.rubirds.app.util.GeoUtils.resolveGps("55°45'20.88\"N 37°37'2.28\"E") is ru.rubirds.app.util.GpsParseResult.Valid)
    }

    @Test
    fun `BUG-28 blocks common point edit for inconsistent, missing, mixed filled+empty, and empty observations`() = runBlocking {
        fun makeCard(id: String) = CardEntity(
            localId = id,
            serverId = "srv-$id",
            dateIso = "2026-10-01T08:00:00",
            serverVersion = "v1",
            gpsInHeader = true,
            syncState = CardSyncState.SYNCED.name,
            lifecycle = CardLifecycle.COMPLETED.name,
        )

        // 1. Inconsistent GPS across rows
        db.cardDao().upsertCard(makeCard("c-bug28-inc"))
        db.cardDao().upsertObservations(
            listOf(
                ObservationEntity("o-b28-1", "c-bug28-inc", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.750000, 37.610000", latitude = 55.75, longitude = 37.61, serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1"),
                ObservationEntity("o-b28-2", "c-bug28-inc", 1, "200", "Зяблик", "Fringilla coelebs", 1, gps = "55.800000, 37.700000", latitude = 55.80, longitude = 37.70, serverRowIndex = 2, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1"),
            )
        )
        // 2. All GPS missing/empty
        db.cardDao().upsertCard(makeCard("c-bug28-emptygps"))
        db.cardDao().upsertObservation(
            ObservationEntity("o-b28-3", "c-bug28-emptygps", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "", latitude = null, longitude = null, serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1")
        )
        // 3. Empty observations list
        db.cardDao().upsertCard(makeCard("c-bug28-noobs"))
        // 4. Mixed filled + empty GPS
        db.cardDao().upsertCard(makeCard("c-bug28-mixed"))
        db.cardDao().upsertObservations(
            listOf(
                ObservationEntity("o-b28-4", "c-bug28-mixed", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.750000, 37.610000", latitude = 55.75, longitude = 37.61, serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1"),
                ObservationEntity("o-b28-5", "c-bug28-mixed", 1, "200", "Зяблик", "Fringilla coelebs", 1, gps = "", latitude = null, longitude = null, serverRowIndex = 2, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1"),
            )
        )

        for (cid in listOf("c-bug28-inc", "c-bug28-emptygps", "c-bug28-noobs", "c-bug28-mixed")) {
            val bundle = db.cardDao().getCardWithDetails(cid)!!
            assertFalse("Expected denied for $cid", canEditCommonCardCoordinatesWithRows(bundle.card.gpsInHeader, bundle.observations))
            assertNull("Expected null snapshot for $cid", applyCommonCoordinatesToSnapshot(bundle.toEditableSnapshot(), bundle, 56.0, 38.0))
            assertTrue("Expected PolicyResult.Denied for $cid", repo.updateCommonCardCoordinates(cid, 56.0, 38.0) is PolicyResult.Denied)
        }
    }

    @Test
    fun `BUG-29 applyCommonCoordinatesToSnapshot rejects invalid coordinates (0,0, NaN, out-of-range)`() = runBlocking {
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c-bug29",
                serverId = "srv-bug29",
                dateIso = "2026-10-01T08:00:00",
                serverVersion = "v1",
                gpsInHeader = true,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity("o-b29-1", "c-bug29", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.750000, 37.610000", latitude = 55.75, longitude = 37.61, serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1")
        )
        val bundle = db.cardDao().getCardWithDetails("c-bug29")!!
        val snap = bundle.toEditableSnapshot()
        assertNull(applyCommonCoordinatesToSnapshot(snap, bundle, 0.0, 0.0))
        assertNull(applyCommonCoordinatesToSnapshot(snap, bundle, Double.NaN, 37.6))
        assertNull(applyCommonCoordinatesToSnapshot(snap, bundle, 95.0, 37.6))
        assertNull(applyCommonCoordinatesToSnapshot(snap, bundle, 55.7, 185.0))
    }

    @Test
    fun `BUG-30 reverting to equivalent common point in different format restores original raw GPS and clears pending flag`() = runBlocking {
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c-bug30",
                serverId = "srv-bug30",
                dateIso = "2026-10-01T08:00:00",
                serverVersion = "v1",
                gpsInHeader = true,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        // Original server raw GPS uses short format ("55.75, 37.61"), not 6-decimal format
        db.cardDao().upsertObservation(
            ObservationEntity("o-b30-1", "c-bug30", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.75, 37.61", latitude = 55.75, longitude = 37.61, serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1")
        )
        assertTrue(areEquivalentCommonGps("55.75, 37.61", "55.750000, 37.610000"))
        assertTrue(areEquivalentCommonGps("55°45'0\"N 37°36'36\"E", "55.750000, 37.610000"))

        // 1. Snapshot path: move away -> then revert to equivalent (55.7500004, 37.6100004) -> restores exact "55.75, 37.61" AND exact lat/lon 55.75 / 37.61
        val bundle = db.cardDao().getCardWithDetails("c-bug30")!!
        val moved = applyCommonCoordinatesToSnapshot(bundle.toEditableSnapshot(), bundle, 56.2, 38.2)!!
        assertTrue(moved.commonGpsUpdateRequested)
        assertEquals("55.75, 37.61", moved.commonGpsBaselineRaw)
        val reverted = applyCommonCoordinatesToSnapshot(moved, bundle, 55.7500004, 37.6100004)!!
        assertFalse(reverted.commonGpsUpdateRequested)
        assertEquals("55.75, 37.61", reverted.observations.single().gps)
        assertEquals(55.75, reverted.observations.single().latitude!!, 1e-9)
        assertEquals(37.61, reverted.observations.single().longitude!!, 1e-9)

        // 2. Repository direct path: move away -> then revert to equivalent (55.7500004, 37.6100004) -> restores exact gps + lat + lon and clears pending
        assertTrue(repo.updateCommonCardCoordinates("c-bug30", 56.2, 38.2).isAllowed)
        assertTrue(db.cardDao().getCardWithDetails("c-bug30")!!.card.commonGpsUpdatePending)
        assertTrue(repo.updateCommonCardCoordinates("c-bug30", 55.7500004, 37.6100004).isAllowed)
        val finalBundle = db.cardDao().getCardWithDetails("c-bug30")!!
        assertFalse(finalBundle.card.commonGpsUpdatePending)
        assertEquals("55.75, 37.61", finalBundle.observations.single().gps)
        assertEquals(55.75, finalBundle.observations.single().latitude!!, 1e-9)
        assertEquals(37.61, finalBundle.observations.single().longitude!!, 1e-9)
    }

    @Test
    fun `BUG-31 integration adding observation via edit session enforces coordinate source policy and commits to Room`() = runBlocking {
        val pastCard = CardEntity(
            localId = "c-bug31-past",
            serverId = "srv-b31",
            dateIso = "2026-10-01T08:00:00",
            serverVersion = "v1",
            gpsInHeader = false,
            lifecycle = CardLifecycle.COMPLETED.name,
            syncState = CardSyncState.SYNCED.name,
        )
        db.cardDao().upsertCard(pastCard)
        db.cardDao().upsertObservation(
            ObservationEntity("o-b31-1", "c-bug31-past", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.750000, 37.610000", latitude = 55.75, longitude = 37.61, serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1")
        )
        val taxon = TaxonEntity("200", "0", false, true, "Зяблик", "Fringilla coelebs", "зяблик", "fringilla coelebs", "g200", "", 0L, null)
        val today = LocalDate.of(2026, 12, 27)

        repo.beginEdit("c-bug31-past").getOrThrow()

        // 1. LIVE_GPS MUST be denied in edit session working copy
        var deniedReason: String? = null
        repo.mutateEdit("c-bug31-past") { bundle, snap ->
            when (val r = addObservationToEditSnapshot(bundle, snap, taxon, 2, 55.8, 37.7, CoordinateSource.LIVE_GPS, null, today)) {
                is EditSessionAddResult.Added -> r.snapshot
                is EditSessionAddResult.Denied -> { deniedReason = r.reason; null }
            }
        }
        assertNotNull("Expected LIVE_GPS to be denied in edit session", deniedReason)

        // 2. EXPLICIT_TODAY_GPS on past day MUST be denied in edit session working copy
        deniedReason = null
        repo.mutateEdit("c-bug31-past") { bundle, snap ->
            when (val r = addObservationToEditSnapshot(bundle, snap, taxon, 2, 55.8, 37.7, CoordinateSource.EXPLICIT_TODAY_GPS, null, today)) {
                is EditSessionAddResult.Added -> r.snapshot
                is EditSessionAddResult.Denied -> { deniedReason = r.reason; null }
            }
        }
        assertNotNull("Expected EXPLICIT_TODAY_GPS on past card to be denied", deniedReason)

        // 3. MANUAL_MAP MUST succeed in edit session and persist through commitEdit to Room
        deniedReason = null
        repo.mutateEdit("c-bug31-past") { bundle, snap ->
            when (val r = addObservationToEditSnapshot(bundle, snap, taxon, 2, 55.85, 37.75, CoordinateSource.MANUAL_MAP, null, today)) {
                is EditSessionAddResult.Added -> r.snapshot
                is EditSessionAddResult.Denied -> { deniedReason = r.reason; null }
            }
        }
        assertNull(deniedReason)

        // 4. COPIED_OBSERVATION from existing row in edit session MUST copy its coordinates
        val taxon3 = TaxonEntity("300", "0", false, true, "Поползень", "Sitta europaea", "поползень", "sitta europaea", "g300", "", 0L, null)
        repo.mutateEdit("c-bug31-past") { bundle, snap ->
            when (val r = addObservationToEditSnapshot(bundle, snap, taxon3, 1, null, null, CoordinateSource.COPIED_OBSERVATION, "o-b31-1", today)) {
                is EditSessionAddResult.Added -> r.snapshot
                is EditSessionAddResult.Denied -> { deniedReason = r.reason; null }
            }
        }
        assertNull(deniedReason)

        assertEquals(CommitEditOutcome.COMMITTED_WITH_CHANGES, repo.commitEdit("c-bug31-past").getOrThrow().outcome)
        val committed = db.cardDao().getCardWithDetails("c-bug31-past")!!.observations.sortedBy { it.sortOrder }
        assertEquals(3, committed.size)
        assertEquals("200", committed[1].taxonCode)
        assertEquals(55.85, committed[1].latitude!!, 1e-6)
        assertEquals("300", committed[2].taxonCode)
        assertEquals(55.75, committed[2].latitude!!, 1e-6)
        assertEquals(37.61, committed[2].longitude!!, 1e-6)
    }

    @Test
    fun `BUG-33 common-GPS card with Unicode prime DMS is recognized as CommonConsistent and preserves raw string on non-coord edit`() = runBlocking {
        val unicodeDms = "56°54\u20322.17\u2033N\u00A039°16\u203221.4\u2033E"
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c-bug33",
                serverId = "srv-b33",
                dateIso = "2026-10-01T08:00:00",
                serverVersion = "v1",
                gpsInHeader = true,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
            )
        )
        db.cardDao().upsertObservations(
            (0 until 13).map { idx ->
                ObservationEntity(
                    localObsId = "o-b33-$idx",
                    cardLocalId = "c-bug33",
                    sortOrder = idx,
                    taxonCode = "${100 + idx}",
                    ruName = "Вид $idx",
                    latName = "Species $idx",
                    count = 1,
                    gps = unicodeDms,
                    latitude = null,
                    longitude = null,
                    serverRowIndex = idx + 1,
                    origin = ObservationOrigin.SERVER_LINKED.name,
                    rowIndexVersion = "v1",
                )
            }
        )
        val bundle = db.cardDao().getCardWithDetails("c-bug33")!!
        val commonState = analyzeCommonGps(bundle.card.gpsInHeader, bundle.observations)
        assertTrue("Expected CommonConsistent, got $commonState", commonState is CommonGpsState.CommonConsistent)
        val consistent = commonState as CommonGpsState.CommonConsistent
        assertEquals(56.90060278, consistent.latLon.lat, 1e-6)
        assertEquals(39.27261111, consistent.latLon.lon, 1e-6)
        assertEquals(unicodeDms, consistent.sharedRawGps)

        // Move common point and revert back -> original raw Unicode DMS string is restored untouched
        val moved = applyCommonCoordinatesToSnapshot(bundle.toEditableSnapshot(), bundle, 57.0, 40.0)!!
        assertTrue(moved.commonGpsUpdateRequested)
        val reverted = applyCommonCoordinatesToSnapshot(moved, bundle, 56.90060278, 39.27261111)!!
        assertFalse(reverted.commonGpsUpdateRequested)
        assertTrue(reverted.observations.all { it.gps == unicodeDms })
    }
}
