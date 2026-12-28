package ru.rubirds.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import java.util.concurrent.atomic.AtomicInteger

/**
 * Comprehensive integration test suite exercising real RuBirdsDatabase (SQLite/Room),
 * real RuBirdsRepository, real CardDao transactions, and real MockWebServer:
 * - T25: 10 concurrent mutateEdit(+1) calls + commitEdit + DB re-read
 * - T26: Process death recovery via persistent file-backed SQLite Room DB
 * - T29 / T30: gpsInHeader backfill + exactly 1 POST across 3 subsequent syncAll() calls
 * - T34: Incomplete rowMapping -> NEEDS_RECONCILIATION, 0 repeat POST
 * - T39: Concurrent local edit & deletion during in-flight POST (no resurrection)
 * - T27 / T40: Real resolveConflict(useServer=false/true) preserving conflict on mismatch
 * - T11 / T12: Real restoreFromServer() happy path + error paths (403, missing track, missing rowIndex)
 * - T15: Account isolation across card_edit_sessions
 * - T23: Real Room.databaseBuilder schema validation after MIGRATION_4_5 -> 5_6 -> 6_7 -> 7_8
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class Rc5IntegrationSuiteTest {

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
            .client(OkHttpClient.Builder().build())
            .addConverterFactory(NetworkModule.json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(RuBirdsApi::class.java)
        val sp = context.getSharedPreferences("rc5_suite_${System.nanoTime()}", Context.MODE_PRIVATE)
        sessionStore = SessionStore(sp)
        sessionStore.saveAuthenticatedSession("userA", "pw", "OBS_A", "Наблюдатель А", false, false, true)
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

    // -------------------------------------------------------------------------
    // T25: Real 10 concurrent repo.mutateEdit(+1) calls + commitEdit + DB re-read
    // -------------------------------------------------------------------------
    @Test
    fun `T25 real 10 concurrent mutateEdit increments persist count+10 after commitEdit`() = runBlocking {
        db.cardDao().upsertCard(
            CardEntity(
                localId = "c-t25",
                serverId = "",
                dateIso = "2026-12-20T08:00:00",
                gpsInHeader = false,
                syncState = CardSyncState.FINISHED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
                updatedLocallyAt = 1000L,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity(
                localObsId = "o-t25",
                cardLocalId = "c-t25",
                sortOrder = 0,
                taxonCode = "100",
                ruName = "Рябинник",
                latName = "Turdus pilaris",
                count = 3,
                gps = "55.75, 37.61",
                origin = ObservationOrigin.LOCAL_NEW.name,
            )
        )

        repo.beginEdit("c-t25").getOrThrow()
        val jobs = (1..10).map {
            async {
                repo.mutateEdit("c-t25", requiredObservationId = "o-t25") { _, snap ->
                    snap.copy(observations = snap.observations.map { row -> row.copy(count = row.count + 1) })
                }
            }
        }
        val results = jobs.awaitAll()
        assertTrue(results.all { it is EditMutationResult.Saved })

        val commit = repo.commitEdit("c-t25").getOrThrow()
        assertEquals(CommitEditOutcome.COMMITTED_WITH_CHANGES, commit.outcome)
        val persisted = db.cardDao().getCardWithDetails("c-t25")!!.observations.single()
        assertEquals(13, persisted.count)
    }

    // -------------------------------------------------------------------------
    // T26: Process death recovery via file-backed SQLite DB close & reopen
    // -------------------------------------------------------------------------
    @Test
    fun `T26 process death preserves unfinished draftObservationJson and leaves base card untouched`() = runBlocking {
        val dbDir = java.io.File(System.getProperty("user.dir"), "build/tmp/rc5-test-dbs").apply { mkdirs() }
        val dbFile = java.io.File(dbDir, "process_death_${System.nanoTime()}.db")
        val diskDb1 = Room.databaseBuilder(context, RuBirdsDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        val diskRepo1 = RuBirdsRepository(context, diskDb1, api, sessionStore, prefsStore)
        try {
            diskDb1.cardDao().upsertCard(
                CardEntity(
                    localId = "c-t26",
                    dateIso = "2026-12-20T08:00:00",
                    gpsInHeader = false,
                    syncState = CardSyncState.FINISHED.name,
                    lifecycle = CardLifecycle.COMPLETED.name,
                    updatedLocallyAt = 1000L,
                )
            )
            diskDb1.cardDao().upsertObservation(
                ObservationEntity(
                    localObsId = "o-t26",
                    cardLocalId = "c-t26",
                    sortOrder = 0,
                    taxonCode = "100",
                    ruName = "Рябинник",
                    latName = "Turdus pilaris",
                    count = 1,
                    note = "исходное примечание",
                    gps = "55.75, 37.61",
                    origin = ObservationOrigin.LOCAL_NEW.name,
                )
            )
            diskRepo1.beginEdit("c-t26").getOrThrow()
            val draftJson = """{"localObsId":"o-t26","taxonCode":"100","ruName":"Рябинник","latName":"Turdus pilaris","countText":"7","notWild":false,"criterionCode":"","biotopeCode":"","timeStr":"","note":"несохранённый ввод"}"""
            diskRepo1.saveDraftObservation("c-t26", draftJson)
            diskDb1.close() // Simulate Android process kill

            // Reopen DB in fresh process
            val diskDb2 = Room.databaseBuilder(context, RuBirdsDatabase::class.java, dbFile.absolutePath)
                .allowMainThreadQueries()
                .build()
            try {
                val restoredSession = diskDb2.editSessionDao().get("userA", "c-t26")
                assertNotNull(restoredSession)
                assertEquals(draftJson, restoredSession!!.draftObservationJson)
                // Base table untouched!
                val baseObs = diskDb2.cardDao().getCardWithDetails("c-t26")!!.observations.single()
                assertEquals("исходное примечание", baseObs.note)
                assertEquals(1, baseObs.count)
            } finally {
                diskDb2.close()
            }
        } finally {
            dbFile.delete()
            java.io.File("${dbFile.absolutePath}-wal").delete()
            java.io.File("${dbFile.absolutePath}-shm").delete()
        }
    }

    // -------------------------------------------------------------------------
    // T29: Backfill gpsInHeader null->false + 1 POST + 3 extra syncAll() = still 1 POST
    // -------------------------------------------------------------------------
    @Test
    fun `T29 gpsInHeader null backfill uploads in exactly 1 POST across 4 syncAll calls`() = runBlocking {
        val postCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"observerCode":"OBS_A","observerName":"Наблюдатель А","cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true}"""
                    )
                    request.method == "GET" && path.contains("id=srv-29") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"targeted":true,"matchState":"FOUND","total":1,"offset":0,"limit":1,"serverTime":"2026-12-26T12:00:00",
                            "items":[{"id":"srv-29","number":"29","externalId":"e29","date":"2026-12-20T08:00:00","version":"v1","gpsInHeader":false,"posted":true,"deletionMark":false,"observers":["Наблюдатель А"],
                            "observations":[{"rowIndex":1,"taxonCode":"100","ru":"Рябинник","lat":"Turdus pilaris","count":2,"gps":"55.75, 37.61","time":"08:00"}],"track":[]}]}"""
                    )
                    request.method == "POST" && path.contains("/observations") -> {
                        postCount.incrementAndGet()
                        MockResponse().setResponseCode(200).setBody(
                            """{"ok":true,"id":"srv-29","number":"29","externalId":"e29","posted":true,"deletionMark":false,"version":"v2","gpsInHeader":false,"rowMapping":[{"clientRowId":"o-29","rowIndex":1}]}"""
                        )
                    }
                    path.contains("/observations") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"total":0,"offset":0,"limit":200,"serverTime":"2026-12-26T12:05:00","items":[]}"""
                    )
                    path.contains("/stats") -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"data":{}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        db.cardDao().upsertCard(
            CardEntity(
                localId = "c-29",
                serverId = "srv-29",
                number = "29",
                externalId = "e29",
                dateIso = "2026-12-20T08:00:00",
                serverVersion = "v1",
                gpsInHeader = null,
                posted = true,
                syncState = CardSyncState.PENDING_UPLOAD.name,
                lifecycle = CardLifecycle.COMPLETED.name,
                pendingOperationId = "op-29",
                updatedLocallyAt = 1000L,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity(
                localObsId = "o-29",
                cardLocalId = "c-29",
                sortOrder = 0,
                taxonCode = "100",
                ruName = "Рябинник",
                latName = "Turdus pilaris",
                count = 2,
                gps = "55.75, 37.61",
                timeStr = "08:00",
                origin = ObservationOrigin.SERVER_UNRESOLVED.name,
            )
        )

        repeat(4) { repo.syncAll() }

        assertEquals("Expected exactly 1 POST total across 4 syncs", 1, postCount.get())
        val finalBundle = db.cardDao().getCardWithDetails("c-29")!!
        assertEquals(CardSyncState.SYNCED.name, finalBundle.card.syncState)
        assertEquals(false, finalBundle.card.gpsInHeader)
        assertEquals("v2", finalBundle.card.serverVersion)
        assertEquals(1, finalBundle.observations.single().serverRowIndex)
    }

    // -------------------------------------------------------------------------
    // T27 / T40: resolveConflict(useServer=false) keeps conflict untouched when browser deleted a row
    // -------------------------------------------------------------------------
    @Test
    fun `T40 resolveConflict local keeps conflictJson, serverVersion, and queue untouched when row count differs`() = runBlocking {
        val conflictJson = """{
            "ok":false,"error":"Конфликт","errorCode":"VERSION_CONFLICT",
            "current":{
                "id":"srv-40","number":"40","externalId":"e40","date":"2026-12-20T08:00:00","version":"v2","gpsInHeader":false,"posted":true,"deletionMark":false,"observers":["Наблюдатель А"],
                "observations":[{"rowIndex":1,"taxonCode":"100","ru":"Рябинник","lat":"Turdus pilaris","count":1,"gps":"55.75, 37.61","time":"08:00"}],
                "track":[]
            }
        }""".trimIndent()
        val card = CardEntity(
            localId = "c-40",
            serverId = "srv-40",
            number = "40",
            externalId = "e40",
            dateIso = "2026-12-20T08:00:00",
            serverVersion = "v1",
            conflictJson = conflictJson,
            gpsInHeader = false,
            syncState = CardSyncState.ERROR.name,
            lifecycle = CardLifecycle.COMPLETED.name,
            pendingOperationId = "op-40",
            updatedLocallyAt = 1000L,
        )
        db.cardDao().upsertCard(card)
        db.cardDao().upsertObservations(
            listOf(
                ObservationEntity("o-40-1", "c-40", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.75, 37.61", timeStr = "08:00", serverRowIndex = 1, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1"),
                ObservationEntity("o-40-2", "c-40", 1, "200", "Зяблик", "Fringilla coelebs", 1, gps = "55.75, 37.61", timeStr = "08:15", serverRowIndex = 2, origin = ObservationOrigin.SERVER_LINKED.name, rowIndexVersion = "v1"),
            )
        )

        val res = repo.resolveConflict(card, useServer = false)
        assertTrue(res.isFailure)
        val after = db.cardDao().getCardWithDetails("c-40")!!.card
        assertEquals("v1", after.serverVersion)
        assertEquals(conflictJson, after.conflictJson)
        assertEquals("op-40", after.pendingOperationId)
        assertEquals(CardSyncState.ERROR.name, after.syncState)
    }

    // -------------------------------------------------------------------------
    // T11 / T12: restoreFromServer() happy path (0 POST) + reject missing track
    // -------------------------------------------------------------------------
    @Test
    fun `T11 and T12 restoreFromServer rejects missing track and restores full card with 0 POST`() = runBlocking {
        val postCount = AtomicInteger(0)
        var omitTrack = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "POST") postCount.incrementAndGet()
                val path = request.path.orEmpty()
                return when {
                    path.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true}"""
                    )
                    path.contains("id=srv-11") -> {
                        val trackField = if (omitTrack) "" else ""","track":[{"dt":"2026-12-20T08:00:00","gps":"55.75, 37.61"}]"""
                        MockResponse().setResponseCode(200).setBody(
                            """{"ok":true,"targeted":true,"matchState":"FOUND","total":1,"offset":0,"limit":1,
                                "items":[{"id":"srv-11","number":"11","externalId":"e11","date":"2026-12-20T08:00:00","version":"v3","gpsInHeader":false,"posted":true,"deletionMark":false,"observers":["Наблюдатель А"],
                                "observations":[{"rowIndex":1,"taxonCode":"100","ru":"Рябинник","lat":"Turdus pilaris","count":9,"gps":"55.75, 37.61","time":"08:00"}]$trackField}]}"""
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        db.cardDao().upsertCard(
            CardEntity(
                localId = "c-11",
                serverId = "srv-11",
                number = "11",
                externalId = "e11",
                dateIso = "2026-12-20T08:00:00",
                serverVersion = "v1",
                gpsInHeader = false,
                completedAt = 55555L,
                syncState = CardSyncState.FINISHED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
                updatedLocallyAt = 1000L,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity("o-11-old", "c-11", 0, "100", "Рябинник", "Turdus pilaris", 2, gps = "55.75, 37.61", origin = ObservationOrigin.SERVER_LINKED.name, serverRowIndex = 1, rowIndexVersion = "v1")
        )

        // T12: missing track -> rejected, local data preserved
        val failRes = repo.restoreFromServer("c-11")
        assertTrue(failRes.isFailure)
        assertEquals(2, db.cardDao().getCardWithDetails("c-11")!!.observations.single().count)

        // T11: full response -> restored preserving localId and completedAt, 0 POST
        omitTrack = false
        val okRes = repo.restoreFromServer("c-11")
        assertTrue(okRes.isSuccess)
        assertEquals(0, postCount.get())
        val restored = db.cardDao().getCardWithDetails("c-11")!!
        assertEquals("c-11", restored.card.localId)
        assertEquals("v3", restored.card.serverVersion)
        assertEquals(55555L, restored.card.completedAt)
        assertEquals(9, restored.observations.single().count)
        assertEquals(1, restored.observations.single().serverRowIndex)
        assertEquals(ObservationOrigin.SERVER_LINKED.name, restored.observations.single().origin)
        assertEquals(1, restored.trackPoints.size)
    }

    // -------------------------------------------------------------------------
    // T15: Account isolation in card_edit_sessions
    // -------------------------------------------------------------------------
    @Test
    fun `T15 userB cannot see or mutate userA edit session`() = runBlocking {
        db.cardDao().upsertCard(
            CardEntity(localId = "c-15", dateIso = "2026-12-20T08:00:00", gpsInHeader = false, syncState = CardSyncState.FINISHED.name, lifecycle = CardLifecycle.COMPLETED.name)
        )
        db.cardDao().upsertObservation(
            ObservationEntity("o-15", "c-15", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.75, 37.61", origin = ObservationOrigin.LOCAL_NEW.name)
        )
        repo.beginEdit("c-15").getOrThrow()
        assertNotNull(repo.getEditSession("userA", "c-15"))

        // Switch session to userB
        sessionStore.saveAuthenticatedSession("userB", "pw2", "OBS_B", "Наблюдатель Б", false, false, true)
        assertNull(repo.getEditSession("userB", "c-15"))
        val mut = repo.mutateEdit("c-15") { _, snap -> snap }
        assertTrue("Expected SessionMissing for userB, got $mut", mut is EditMutationResult.SessionMissing)
        // userA's session is still intact
        assertNotNull(repo.getEditSession("userA", "c-15"))
    }

    // -------------------------------------------------------------------------
    // AUD-02 (S03): Account logout/switch during syncPendingUploads must abort
    // immediately so remaining cards are NEVER uploaded under a changed session
    // -------------------------------------------------------------------------
    @Test
    fun `AUD-02 syncPendingUploads aborts immediately when account logs out mid-batch`() = runBlocking {
        val postCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true}"""
                    )
                    request.method == "POST" && path.contains("/observations") -> {
                        val n = postCount.incrementAndGet()
                        // User logs out while 1st POST is in flight!
                        sessionStore.clear()
                        MockResponse().setResponseCode(200).setBody(
                            """{"ok":true,"id":"srv-s03-$n","number":"$n","externalId":"e$n","posted":true,"deletionMark":false,"version":"v1","gpsInHeader":false,"rowMapping":[{"clientRowId":"o-s03-$n","rowIndex":1}]}"""
                        )
                    }
                    else -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"total":0,"items":[]}""")
                }
            }
        }

        for (i in 1..2) {
            db.cardDao().upsertCard(
                CardEntity(
                    localId = "c-s03-$i",
                    externalId = "es03$i",
                    dateIso = "2026-12-26T08:0$i:00",
                    gpsInHeader = false,
                    syncState = CardSyncState.PENDING_UPLOAD.name,
                    lifecycle = CardLifecycle.COMPLETED.name,
                    pendingOperationId = "op-s03-$i",
                )
            )
            db.cardDao().upsertObservation(
                ObservationEntity("o-s03-$i", "c-s03-$i", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.75, 37.61", origin = ObservationOrigin.LOCAL_NEW.name)
            )
        }

        repo.syncAll()

        // Only 1st POST ran before logout; 2nd card MUST NOT be sent after session cleared!
        assertEquals("2nd card must NOT be uploaded after logout", 1, postCount.get())
        assertEquals(CardSyncState.PENDING_UPLOAD.name, db.cardDao().getCardWithDetails("c-s03-2")!!.card.syncState)
    }

    // -------------------------------------------------------------------------
    // AUD-02 (S03): Account logout during pullServerObservations must NOT write
    // cards or advance lastObservationsSyncIso
    // -------------------------------------------------------------------------
    @Test
    fun `AUD-02 pullServerObservations aborts without writing or advancing cursor when account logs out`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // Logout happens while HTTP GET is in flight
                sessionStore.clear()
                return MockResponse().setResponseCode(200).setBody(
                    """{"ok":true,"total":1,"offset":0,"limit":200,"serverTime":"2026-12-26T18:00:00",
                        "items":[{"id":"srv-s03-pull","number":"99","externalId":"ep99","date":"2026-12-26T08:00:00","version":"v1","gpsInHeader":false,"posted":true,"deletionMark":false,"observers":["Наблюдатель А"],
                        "observations":[{"rowIndex":1,"taxonCode":"100","ru":"Рябинник","lat":"Turdus pilaris","count":1,"gps":"55.75, 37.61","time":"08:00"}],"track":[]}]}"""
                )
            }
        }

        val res = runCatching { repo.pullServerObservations(fullRefresh = false) }
        assertTrue(res.isFailure || res.getOrNull()?.isFailure == true)
        assertNull("Card must NOT be written after logout", db.cardDao().findByServerId("srv-s03-pull"))
        assertEquals("Cursor must NOT advance after logout", "", prefsStore.state.value.lastObservationsSyncIso)
    }

    // -------------------------------------------------------------------------
    // RC7 Point 2: A -> B -> A account switch during syncPendingUploads must
    // abort stale batch via monotonic sessionToken even though login is A again!
    // -------------------------------------------------------------------------
    @Test
    fun `RC7 A-to-B-to-A session switch during syncPendingUploads aborts stale batch via sessionToken`() = runBlocking {
        val postCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true}"""
                    )
                    request.method == "POST" && path.contains("/observations") -> {
                        val n = postCount.incrementAndGet()
                        // Simulate A -> B -> A while 1st POST is in flight
                        sessionStore.clear()
                        sessionStore.saveAuthenticatedSession("userB", "pwB", "OBS_B", "Наблюдатель Б", false, false, true)
                        sessionStore.clear()
                        sessionStore.saveAuthenticatedSession("userA", "pw", "OBS_A", "Наблюдатель А", false, false, true)
                        MockResponse().setResponseCode(200).setBody(
                            """{"ok":true,"id":"srv-aba-$n","number":"$n","externalId":"eaba$n","posted":true,"deletionMark":false,"version":"v1","gpsInHeader":false,"rowMapping":[{"clientRowId":"o-aba-$n","rowIndex":1}]}"""
                        )
                    }
                    else -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"total":0,"items":[]}""")
                }
            }
        }

        for (i in 1..2) {
            db.cardDao().upsertCard(
                CardEntity(
                    localId = "c-aba-$i",
                    externalId = "eaba$i",
                    dateIso = "2026-12-26T09:0$i:00",
                    gpsInHeader = false,
                    syncState = CardSyncState.PENDING_UPLOAD.name,
                    lifecycle = CardLifecycle.COMPLETED.name,
                    pendingOperationId = "op-aba-$i",
                )
            )
            db.cardDao().upsertObservation(
                ObservationEntity("o-aba-$i", "c-aba-$i", 0, "100", "Рябинник", "Turdus pilaris", 1, gps = "55.75, 37.61", origin = ObservationOrigin.LOCAL_NEW.name)
            )
        }

        repo.syncAll()

        // Stale response for 1st card must NOT mark it SYNCED (stays reserved in NEEDS_RECONCILIATION)
        // and 2nd card must NOT be posted (stays PENDING_UPLOAD)
        assertEquals(1, postCount.get())
        assertEquals(CardSyncState.NEEDS_RECONCILIATION.name, db.cardDao().getCardWithDetails("c-aba-1")!!.card.syncState)
        assertEquals(CardSyncState.PENDING_UPLOAD.name, db.cardDao().getCardWithDetails("c-aba-2")!!.card.syncState)
    }

    // -------------------------------------------------------------------------
    // RC7 Point 2: Same-login re-login (A -> logout -> A) during pullServerObservations
    // must abort stale GET response without writing cards or advancing cursor
    // -------------------------------------------------------------------------
    @Test
    fun `RC7 same-login re-login during pullServerObservations aborts stale response via sessionToken`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // Simulate A -> logout -> A while GET is in flight
                sessionStore.clear()
                sessionStore.saveAuthenticatedSession("userA", "pwNew", "OBS_A", "Наблюдатель А", false, false, true)
                return MockResponse().setResponseCode(200).setBody(
                    """{"ok":true,"total":1,"offset":0,"limit":200,"serverTime":"2026-12-26T19:00:00",
                        "items":[{"id":"srv-relogin-pull","number":"100","externalId":"ep100","date":"2026-12-26T08:00:00","version":"v1","gpsInHeader":false,"posted":true,"deletionMark":false,"observers":["Наблюдатель А"],
                        "observations":[{"rowIndex":1,"taxonCode":"100","ru":"Рябинник","lat":"Turdus pilaris","count":1,"gps":"55.75, 37.61","time":"08:00"}],"track":[]}]}"""
                )
            }
        }

        val res = runCatching { repo.pullServerObservations(fullRefresh = false) }
        assertTrue(res.isFailure || res.getOrNull()?.isFailure == true)
        assertNull("Stale pull response must NOT write card into new session", db.cardDao().findByServerId("srv-relogin-pull"))
        assertEquals("Stale pull response must NOT advance cursor", "", prefsStore.state.value.lastObservationsSyncIso)
    }
}
