package ru.rubirds.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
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
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * RC5 TDD regression tests reproducing BUG-24, BUG-25, BUG-26, BUG-27 against real SQLite/Room,
 * real JSON snapshots from RC1-RC3, real RuBirdsRepository, and real MockWebServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class Rc5BugRegressionTest {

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

        val sp = context.getSharedPreferences("rc5_test_session_${System.nanoTime()}", Context.MODE_PRIVATE)
        sessionStore = SessionStore(sp)
        sessionStore.saveAuthenticatedSession(
            login = "tester",
            password = "secret",
            observerCode = "OBS1",
            observerName = "Тестер",
            isOrnithologist = false,
            isAdmin = false,
            canWrite = true,
        )
        prefsStore = PrefsStore(context)
        prefsStore.update {
            it.copy(
                regionalStatusLoaded = true,
                hybridFlagsLoaded = true,
                lastCatalogsSyncAt = System.currentTimeMillis(),
            )
        }
        repo = RuBirdsRepository(context, db, api, sessionStore, prefsStore)
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    // -------------------------------------------------------------------------
    // BUG-24 (T43): Old RC3 card_edit_sessions.cardSnapshotJson without origin
    // must NOT turn existing server rows into LOCAL_NEW after upgrade + commitEdit!
    // -------------------------------------------------------------------------
    @Test
    fun `BUG-24 old RC3 cardSnapshotJson without origin must keep server rows SERVER_UNRESOLVED and block unsafe POST`() = runBlocking {
        // Real RC3 JSON snapshot: NO "origin" and NO "rowIndexVersion" fields!
        // Contains edited existing server row obs-1 (count changed 1->5) + untouched obs-2 + genuinely new obs-new
        val rc3SnapshotJson = """
            {
              "regionCode": "R1",
              "biotopeCode": "",
              "weatherCode": "",
              "route": "Парк",
              "comment": "Правка в RC3",
              "temperature": 0.0,
              "fullList": false,
              "hideGps": false,
              "noGbif": false,
              "useTrack": true,
              "feeder": false,
              "observersCsv": "Тестер",
              "observations": [
                {
                  "localObsId": "obs-1",
                  "sortOrder": 0,
                  "taxonCode": "100",
                  "ruName": "Рябинник",
                  "latName": "Turdus pilaris",
                  "count": 5,
                  "note": "",
                  "gps": "55.75, 37.61",
                  "latitude": 55.75,
                  "longitude": 37.61,
                  "timeStr": "08:15",
                  "criterionCode": "",
                  "biotopeCode": "",
                  "notWild": false,
                  "serverRowIndex": 1
                },
                {
                  "localObsId": "obs-2",
                  "sortOrder": 1,
                  "taxonCode": "200",
                  "ruName": "Зяблик",
                  "latName": "Fringilla coelebs",
                  "count": 2,
                  "note": "",
                  "gps": "55.75, 37.61",
                  "latitude": 55.75,
                  "longitude": 37.61,
                  "timeStr": "08:20",
                  "criterionCode": "",
                  "biotopeCode": "",
                  "notWild": false,
                  "serverRowIndex": 2
                },
                {
                  "localObsId": "obs-new",
                  "sortOrder": 2,
                  "taxonCode": "300",
                  "ruName": "Поползень",
                  "latName": "Sitta europaea",
                  "count": 1,
                  "note": "",
                  "gps": "55.75, 37.61",
                  "latitude": 55.75,
                  "longitude": 37.61,
                  "timeStr": "",
                  "criterionCode": "",
                  "biotopeCode": "",
                  "notWild": false,
                  "serverRowIndex": null
                }
              ]
            }
        """.trimIndent()

        val card = CardEntity(
            localId = "card-24",
            serverId = "srv-24",
            number = "24001",
            externalId = "ext24",
            dateIso = "2026-12-20T08:00:00",
            serverVersion = "v1",
            regionCode = "R1",
            route = "Парк",
            gpsInHeader = false,
            posted = true,
            syncState = CardSyncState.SYNCED.name,
            lifecycle = CardLifecycle.COMPLETED.name,
            updatedLocallyAt = 1000L,
        )
        db.cardDao().upsertCard(card)
        // After MIGRATION_6_7, base observations in Room are SERVER_UNRESOLVED with serverRowIndex=null
        db.cardDao().upsertObservations(
            listOf(
                ObservationEntity(
                    localObsId = "obs-1",
                    cardLocalId = "card-24",
                    sortOrder = 0,
                    taxonCode = "100",
                    ruName = "Рябинник",
                    latName = "Turdus pilaris",
                    count = 1,
                    gps = "55.75, 37.61",
                    latitude = 55.75,
                    longitude = 37.61,
                    timeStr = "08:15",
                    serverRowIndex = null,
                    origin = ObservationOrigin.SERVER_UNRESOLVED.name,
                    rowIndexVersion = "",
                ),
                ObservationEntity(
                    localObsId = "obs-2",
                    cardLocalId = "card-24",
                    sortOrder = 1,
                    taxonCode = "200",
                    ruName = "Зяблик",
                    latName = "Fringilla coelebs",
                    count = 2,
                    gps = "55.75, 37.61",
                    latitude = 55.75,
                    longitude = 37.61,
                    timeStr = "08:20",
                    serverRowIndex = null,
                    origin = ObservationOrigin.SERVER_UNRESOLVED.name,
                    rowIndexVersion = "",
                ),
            )
        )
        db.editSessionDao().upsert(
            CardEditSessionEntity(
                ownerLogin = "tester",
                cardLocalId = "card-24",
                baseUpdatedLocallyAt = 1000L,
                baseServerVersion = "v1",
                cardSnapshotJson = rc3SnapshotJson,
                hasChanges = true,
                draftObservationJson = """{"localObsId":"obs-1","taxonCode":"100","ruName":"Рябинник","latName":"Turdus pilaris","countText":"5","notWild":false,"criterionCode":"","biotopeCode":"","timeStr":"08:15","note":"черновик"}""",
                updatedAt = 2000L,
            )
        )

        val commitRes = repo.commitEdit("card-24").getOrThrow()
        assertEquals(CommitEditOutcome.COMMITTED_WITH_CHANGES, commitRes.outcome)

        val afterCommit = db.cardDao().getCardWithDetails("card-24")!!
        val obsById = afterCommit.observations.associateBy { it.localObsId }
        // User's edit (count=5) and new row (obs-new) must be preserved
        assertEquals(5, obsById["obs-1"]?.count)
        assertEquals(ObservationOrigin.LOCAL_NEW.name, obsById["obs-new"]?.origin)
        // CRITICAL BUG-24 assertion: existing server rows MUST NOT become LOCAL_NEW!
        assertEquals(ObservationOrigin.SERVER_UNRESOLVED.name, obsById["obs-1"]?.origin)
        assertEquals(ObservationOrigin.SERVER_UNRESOLVED.name, obsById["obs-2"]?.origin)
        assertNull(obsById["obs-1"]?.serverRowIndex)
        assertNull(obsById["obs-2"]?.serverRowIndex)
    }

    // -------------------------------------------------------------------------
    // BUG-25 (T45): Editing time of an unresolved synced observation must resolve
    // indices BEFORE edit (in beginEdit) so subsequent upload succeeds in 1 POST!
    // -------------------------------------------------------------------------
    @Test
    fun `BUG-25 beginEdit resolves serverRowIndex before user edits time so upload succeeds with 1 POST`() = runBlocking {
        val postCount = AtomicInteger(0)
        var lastPostBody = ""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"observerCode":"OBS1","observerName":"Тестер","cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true}"""
                    )
                    request.method == "GET" && path.contains("id=srv-25") -> MockResponse().setResponseCode(200).setBody(
                        """{
                          "ok":true,"targeted":true,"matchState":"FOUND","total":1,"offset":0,"limit":1,"serverTime":"2026-12-26T12:00:00",
                          "items":[{
                            "id":"srv-25","number":"25001","externalId":"ext25","date":"2026-12-20T08:00:00","version":"v1","modifiedAt":"2026-12-20T09:00:00",
                            "gpsInHeader":false,"posted":true,"deletionMark":false,"observers":["Тестер"],
                            "observations":[{"rowIndex":1,"taxonCode":"100","ru":"Рябинник","lat":"Turdus pilaris","count":1,"gps":"55.75, 37.61","time":"08:15"}],
                            "track":[]
                          }]
                        }"""
                    )
                    request.method == "POST" && path.contains("/observations") -> {
                        postCount.incrementAndGet()
                        lastPostBody = request.body.readUtf8()
                        MockResponse().setResponseCode(200).setBody(
                            """{"ok":true,"id":"srv-25","number":"25001","externalId":"ext25","posted":true,"deletionMark":false,"version":"v2","modifiedAt":"2026-12-26T12:01:00","gpsInHeader":false,"rowMapping":[{"clientRowId":"obs-25","rowIndex":1}]}"""
                        )
                    }
                    path.contains("/observations") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"total":0,"offset":0,"limit":200,"serverTime":"2026-12-26T12:02:00","items":[]}"""
                    )
                    path.contains("/stats") -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"data":{}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        db.cardDao().upsertCard(
            CardEntity(
                localId = "card-25",
                serverId = "srv-25",
                number = "25001",
                externalId = "ext25",
                dateIso = "2026-12-20T08:00:00",
                serverVersion = "v1",
                gpsInHeader = false,
                posted = true,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
                updatedLocallyAt = 1000L,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity(
                localObsId = "obs-25",
                cardLocalId = "card-25",
                sortOrder = 0,
                taxonCode = "100",
                ruName = "Рябинник",
                latName = "Turdus pilaris",
                count = 1,
                gps = "55.75, 37.61",
                latitude = 55.75,
                longitude = 37.61,
                timeStr = "08:15",
                serverRowIndex = null,
                origin = ObservationOrigin.SERVER_UNRESOLVED.name,
                rowIndexVersion = "",
            )
        )

        // 1. Open edit session (network available) -> must resolve rowIndex BEFORE user edits time
        val session = repo.beginEdit("card-25").getOrThrow()
        assertNotNull(session)

        // 2. User changes time 08:15 -> 08:16
        val mut = repo.mutateEdit("card-25", requiredObservationId = "obs-25") { _, snap ->
            snap.copy(observations = snap.observations.map { it.copy(timeStr = "08:16") })
        }
        assertTrue("Expected Saved, got $mut", mut is EditMutationResult.Saved)

        // 3. Commit, queue, and sync
        assertEquals(CommitEditOutcome.COMMITTED_WITH_CHANGES, repo.commitEdit("card-25").getOrThrow().outcome)
        assertTrue(repo.queueCardForUpload("card-25"))
        repo.syncAll()

        // CRITICAL BUG-25 assertions: must succeed in 1 POST with sourceRowIndex=1 & isNew=false
        assertEquals("Expected exactly 1 POST after editing time", 1, postCount.get())
        assertTrue("Expected sourceRowIndex=1 in POST body: $lastPostBody", lastPostBody.contains("\"sourceRowIndex\":1"))
        assertTrue("Expected isNew=false in POST body: $lastPostBody", lastPostBody.contains("\"isNew\":false"))
        val finalBundle = db.cardDao().getCardWithDetails("card-25")!!
        assertEquals(CardSyncState.SYNCED.name, finalBundle.card.syncState)
        assertEquals("v2", finalBundle.card.serverVersion)
        assertEquals(1, finalBundle.observations.single().serverRowIndex)
        assertEquals("v2", finalBundle.observations.single().rowIndexVersion)
    }

    // -------------------------------------------------------------------------
    // BUG-26 (T47): Old server with cardVersions=true, rowMappingV1=false
    // must FORBID uploading an existing server card with unresolved rows (0 POST)!
    // -------------------------------------------------------------------------
    @Test
    fun `BUG-26 old server without rowMappingV1 must forbid POST for existing card with unresolved rows`() = runBlocking {
        val postCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"observerCode":"OBS1","observerName":"Тестер","cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":false}"""
                    )
                    request.method == "POST" && path.contains("/observations") -> {
                        postCount.incrementAndGet()
                        MockResponse().setResponseCode(200).setBody("""{"ok":true,"id":"srv-26","version":"v2"}""")
                    }
                    path.contains("/observations") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"total":0,"offset":0,"limit":200,"serverTime":"2026-12-26T12:02:00","items":[]}"""
                    )
                    path.contains("/stats") -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"data":{}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        db.cardDao().upsertCard(
            CardEntity(
                localId = "card-26",
                serverId = "srv-26",
                number = "26001",
                externalId = "ext26",
                dateIso = "2026-12-20T08:00:00",
                serverVersion = "v1",
                gpsInHeader = false,
                posted = true,
                syncState = CardSyncState.PENDING_UPLOAD.name,
                lifecycle = CardLifecycle.COMPLETED.name,
                pendingOperationId = "op-26",
                updatedLocallyAt = 1000L,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity(
                localObsId = "obs-26",
                cardLocalId = "card-26",
                sortOrder = 0,
                taxonCode = "100",
                ruName = "Рябинник",
                latName = "Turdus pilaris",
                count = 3,
                gps = "55.75, 37.61",
                timeStr = "08:15",
                serverRowIndex = null,
                origin = ObservationOrigin.SERVER_UNRESOLVED.name,
                rowIndexVersion = "",
            )
        )

        repo.syncAll()

        // CRITICAL BUG-26 assertion: ZERO POST to legacy server for existing card with unresolved rows!
        assertEquals("Old server without rowMappingV1 must NOT receive POST for existing card", 0, postCount.get())
        val after = db.cardDao().getCardWithDetails("card-26")!!.card
        assertEquals(CardSyncState.ERROR.name, after.syncState)
        assertTrue(after.lastError.isNotBlank())
    }

    // -------------------------------------------------------------------------
    // BUG-27 (T48): When server confirms POST (v1->v2) but local card version changed
    // concurrently so DAO cannot apply exact mapping, card must move to NEEDS_RECONCILIATION
    // (NOT stay in PENDING_UPLOAD causing a duplicate POST!).
    // -------------------------------------------------------------------------
    @Test
    fun fieldDraftIsScopedToCurrentAccountCardAndRow() {
        val owner = sessionStore.currentLogin()
        sessionStore.writeFieldDraft(owner, "a", "1", "текст")
        assertEquals("текст", sessionStore.readFieldDraft(owner, "a", "1"))
        assertEquals("", sessionStore.readFieldDraft(owner, "b", "1"))
        assertEquals("", sessionStore.readFieldDraft(owner, "a", "2"))
        assertEquals("", sessionStore.readFieldDraft("other", "a", "1"))
        sessionStore.writeFieldDraft("other", "a", "1", "wrong")
        assertEquals("текст", sessionStore.readFieldDraft(owner, "a", "1"))
        sessionStore.writeFieldDraft(owner, "a", "1", "")
        assertEquals("", sessionStore.readFieldDraft(owner, "a", "1"))
    }

    @Test
    fun auditRollbackAfterAck() = ackScenario(true)

    @Test
    fun auditNormalAck() = ackScenario(false)

    private fun ackScenario(abort:Boolean) = runBlocking {
        val auditFile="audit-"+System.nanoTime()+".db"
        fun reopen(){
            db.close()
            db=Room.databaseBuilder(context,RuBirdsDatabase::class.java,auditFile).allowMainThreadQueries().build()
            repo = RuBirdsRepository(context, db, api, sessionStore, prefsStore)
        }
        reopen()
        val postCount = AtomicInteger(0)
        val gets = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if(request.method=="GET") gets.incrementAndGet()
                val path = request.path.orEmpty()
                return when {
                    path.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"observerCode":"OBS1","observerName":"Тестер","cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true}"""
                    )
                    request.method == "POST" && path.contains("/observations") -> {
                        if(postCount.incrementAndGet()>1) return MockResponse().setResponseCode(409).setBody("""{"ok":false,"errorCode":"VERSION_CONFLICT"}""")
                        MockResponse().setResponseCode(200).setBody(
                            """{"ok":true,"id":"srv-27","number":"27001","externalId":"ext27","posted":true,"deletionMark":false,"version":"v2","modifiedAt":"2026-12-26T12:01:00","gpsInHeader":false,"rowMapping":[{"clientRowId":"obs-27","rowIndex":1}]}"""
                        )
                    }
                    path.contains("/observations") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"total":0,"offset":0,"limit":200,"serverTime":"2026-12-26T12:02:00","items":[]}"""
                    )
                    path.contains("/stats") -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"data":{}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        db.cardDao().upsertCard(
            CardEntity(
                localId = "card-27",
                serverId = "srv-27",
                number = "27001",
                externalId = "ext27",
                dateIso = "2026-12-20T08:00:00",
                serverVersion = "v1",
                gpsInHeader = false,
                posted = true,
                syncState = CardSyncState.PENDING_UPLOAD.name,
                lifecycle = CardLifecycle.COMPLETED.name,
                pendingOperationId = "op-27",
                updatedLocallyAt = 1000L,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity(
                localObsId = "obs-27",
                cardLocalId = "card-27",
                sortOrder = 0,
                taxonCode = "100",
                ruName = "Рябинник",
                latName = "Turdus pilaris",
                count = 2,
                gps = "55.75, 37.61",
                timeStr = "08:15",
                serverRowIndex = 1,
                origin = ObservationOrigin.SERVER_LINKED.name,
                rowIndexVersion = "v1",
            )
        )


        val sql = db.openHelper.writableDatabase
        if(abort) sql.execSQL("CREATE TRIGGER audit_fail BEFORE UPDATE OF rowIndexVersion ON observations WHEN NEW.rowIndexVersion='v2' BEGIN SELECT RAISE(ABORT,'audit-local-rollback'); END")
        val run1=runCatching { repo.syncAll().getOrThrow() }
        val state=db.cardDao().getCardWithDetails("card-27")!!.card
        val first=postCount.get()
        if(abort) sql.execSQL("DROP TRIGGER audit_fail")
        reopen()
        repeat(3) { repo.syncAll() }
        val details="gets="+gets.get()+" first=$first state="+state.syncState+" version="+state.serverVersion+" error="+run1.exceptionOrNull()?.message+" final="+db.cardDao().getCardWithDetails("card-27")!!.card.syncState+" total="+postCount.get()
        println(details)
        assertEquals(details,1,first)
        if(!abort) assertEquals(details,"v2",state.serverVersion)
        assertEquals(details,1,postCount.get())
    }

    @Test
    fun `BUG-27 DAO reject after confirmed POST moves card to NEEDS_RECONCILIATION instead of staying PENDING_UPLOAD`() = runBlocking {
        val postCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"observerCode":"OBS1","observerName":"Тестер","cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true}"""
                    )
                    request.method == "POST" && path.contains("/observations") -> {
                        postCount.incrementAndGet()
                        // Simulate concurrent DB change while POST is in flight: card version changed to v1-other
                        // while still in PENDING_UPLOAD with newer local edit
                        runBlocking {
                            val cur = db.cardDao().getCardWithDetails("card-27")!!.card
                            db.cardDao().upsertCard(cur.copy(serverVersion = "v1-other", comment = "Новая локальная правка"))
                        }
                        MockResponse().setResponseCode(200).setBody(
                            """{"ok":true,"id":"srv-27","number":"27001","externalId":"ext27","posted":true,"deletionMark":false,"version":"v2","modifiedAt":"2026-12-26T12:01:00","gpsInHeader":false,"rowMapping":[{"clientRowId":"obs-27","rowIndex":1}]}"""
                        )
                    }
                    path.contains("/observations") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"total":0,"offset":0,"limit":200,"serverTime":"2026-12-26T12:02:00","items":[]}"""
                    )
                    path.contains("/stats") -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"data":{}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        db.cardDao().upsertCard(
            CardEntity(
                localId = "card-27",
                serverId = "srv-27",
                number = "27001",
                externalId = "ext27",
                dateIso = "2026-12-20T08:00:00",
                serverVersion = "v1",
                gpsInHeader = false,
                posted = true,
                syncState = CardSyncState.PENDING_UPLOAD.name,
                lifecycle = CardLifecycle.COMPLETED.name,
                pendingOperationId = "op-27",
                updatedLocallyAt = 1000L,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity(
                localObsId = "obs-27",
                cardLocalId = "card-27",
                sortOrder = 0,
                taxonCode = "100",
                ruName = "Рябинник",
                latName = "Turdus pilaris",
                count = 2,
                gps = "55.75, 37.61",
                timeStr = "08:15",
                serverRowIndex = 1,
                origin = ObservationOrigin.SERVER_LINKED.name,
                rowIndexVersion = "v1",
            )
        )

        repo.syncAll()

        val afterFirst = db.cardDao().getCardWithDetails("card-27")!!.card
        // CRITICAL BUG-27 assertions:
        // 1. Newer local edit preserved
        assertEquals("Новая локальная правка", afterFirst.comment)
        // 2. Card is moved to NEEDS_RECONCILIATION, NOT left in PENDING_UPLOAD
        assertEquals(CardSyncState.NEEDS_RECONCILIATION.name, afterFirst.syncState)
        // 3. Running syncAll() again must NOT issue a second automatic POST!
        repo.syncAll()
        assertEquals("Must NOT repeat POST after NEEDS_RECONCILIATION", 1, postCount.get())
    }

    // -------------------------------------------------------------------------
    // T46 (BUG-25 offline): Offline beginEdit + time edit -> later online sync
    // matches via preserved baseMatchKey and succeeds in 1 POST!
    // -------------------------------------------------------------------------
    @Test
    fun `T46 BUG-25 offline time edit preserves baseMatchKey and uploads in 1 POST when network returns`() = runBlocking {
        // Phase 1: server returns 503 (offline) during beginEdit
        var online = false
        val postCount = AtomicInteger(0)
        var lastPostBody = ""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (!online) return MockResponse().setResponseCode(503)
                val path = request.path.orEmpty()
                return when {
                    path.contains("/me") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"observerCode":"OBS1","observerName":"Тестер","cardVersions":true,"targetedCardLookup":true,"gpsInHeaderV1":true,"rowMappingV1":true}"""
                    )
                    request.method == "GET" && path.contains("id=srv-46") -> MockResponse().setResponseCode(200).setBody(
                        """{
                          "ok":true,"targeted":true,"matchState":"FOUND","total":1,"offset":0,"limit":1,"serverTime":"2026-12-26T12:00:00",
                          "items":[{
                            "id":"srv-46","number":"46001","externalId":"ext46","date":"2026-12-20T08:00:00","version":"v1","modifiedAt":"2026-12-20T09:00:00",
                            "gpsInHeader":false,"posted":true,"deletionMark":false,"observers":["Тестер"],
                            "observations":[{"rowIndex":1,"taxonCode":"100","ru":"Рябинник","lat":"Turdus pilaris","count":1,"gps":"55.75, 37.61","time":"08:15"}],
                            "track":[]
                          }]
                        }"""
                    )
                    request.method == "POST" && path.contains("/observations") -> {
                        postCount.incrementAndGet()
                        lastPostBody = request.body.readUtf8()
                        MockResponse().setResponseCode(200).setBody(
                            """{"ok":true,"id":"srv-46","number":"46001","externalId":"ext46","posted":true,"deletionMark":false,"version":"v2","modifiedAt":"2026-12-26T12:01:00","gpsInHeader":false,"rowMapping":[{"clientRowId":"obs-46","rowIndex":1}]}"""
                        )
                    }
                    path.contains("/observations") -> MockResponse().setResponseCode(200).setBody(
                        """{"ok":true,"total":0,"offset":0,"limit":200,"serverTime":"2026-12-26T12:02:00","items":[]}"""
                    )
                    path.contains("/stats") -> MockResponse().setResponseCode(200).setBody("""{"ok":true,"data":{}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        db.cardDao().upsertCard(
            CardEntity(
                localId = "card-46",
                serverId = "srv-46",
                number = "46001",
                externalId = "ext46",
                dateIso = "2026-12-20T08:00:00",
                serverVersion = "v1",
                gpsInHeader = false,
                posted = true,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
                updatedLocallyAt = 1000L,
            )
        )
        db.cardDao().upsertObservation(
            ObservationEntity(
                localObsId = "obs-46",
                cardLocalId = "card-46",
                sortOrder = 0,
                taxonCode = "100",
                ruName = "Рябинник",
                latName = "Turdus pilaris",
                count = 1,
                gps = "55.75, 37.61",
                timeStr = "08:15",
                serverRowIndex = null,
                origin = ObservationOrigin.SERVER_UNRESOLVED.name,
                rowIndexVersion = "",
            )
        )

        // Open edit, modify time 08:15 -> 08:16, commit & queue ALL WHILE OFFLINE
        repo.beginEdit("card-46").getOrThrow()
        assertTrue(
            repo.mutateEdit("card-46", requiredObservationId = "obs-46") { _, snap ->
                snap.copy(observations = snap.observations.map { it.copy(timeStr = "08:16") })
            } is EditMutationResult.Saved
        )
        assertEquals(CommitEditOutcome.COMMITTED_WITH_CHANGES, repo.commitEdit("card-46").getOrThrow().outcome)
        assertTrue(repo.queueCardForUpload("card-46"))

        // Verify baseMatchKey was preserved in Room across commitEdit
        val preSyncObs = db.cardDao().getCardWithDetails("card-46")!!.observations.single()
        assertEquals("100|08:15|55.75, 37.61", preSyncObs.baseMatchKey)
        assertEquals("08:16", preSyncObs.timeStr)

        // Phase 2: Network returns -> syncAll() must backfill via baseMatchKey and upload in 1 POST
        online = true
        repo.syncAll()

        assertEquals(1, postCount.get())
        assertTrue("Expected sourceRowIndex=1: $lastPostBody", lastPostBody.contains("\"sourceRowIndex\":1"))
        assertTrue("Expected time=08:16: $lastPostBody", lastPostBody.contains("\"time\":\"08:16\""))
        val finalObs = db.cardDao().getCardWithDetails("card-46")!!.observations.single()
        assertEquals(ObservationOrigin.SERVER_LINKED.name, finalObs.origin)
        assertEquals(1, finalObs.serverRowIndex)
        assertEquals("v2", finalObs.rowIndexVersion)
        assertEquals("", finalObs.baseMatchKey)
    }

    // -------------------------------------------------------------------------
    // T41 (BUG-19): Batch with 1 valid card + 1 corrupt track point must NOT
    // advance lastObservationsSyncIso; retry after fix loads both with 0 duplicates!
    // -------------------------------------------------------------------------
    @Test
    fun `T41 BUG-19 pullServerObservations does not advance sync cursor when any card is rejected`() = runBlocking {
        var corruptSecondCard = true
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val secondTrack = if (corruptSecondCard) """[{"dt":"2026-12-26T08:00:00","gps":"INVALID_GPS"}]""" else "[]"
                return when {
                    path.contains("/observations") -> MockResponse().setResponseCode(200).setBody(
                        """{
                          "ok":true,"total":2,"offset":0,"limit":200,"serverTime":"2026-12-26T15:00:00",
                          "items":[
                            {"id":"srv-ok","number":"1","externalId":"e1","date":"2026-12-26T08:00:00","version":"v1","gpsInHeader":false,"posted":true,"deletionMark":false,"observers":["Тестер"],"observations":[{"rowIndex":1,"taxonCode":"100","ru":"Ворона","lat":"Corvus cornix","count":1,"gps":"55.75, 37.61","time":"08:00"}],"track":[]},
                            {"id":"srv-bad","number":"2","externalId":"e2","date":"2026-12-26T09:00:00","version":"v1","gpsInHeader":false,"posted":true,"deletionMark":false,"observers":["Тестер"],"observations":[{"rowIndex":1,"taxonCode":"200","ru":"Зяблик","lat":"Fringilla coelebs","count":1,"gps":"55.75, 37.61","time":"09:00"}],"track":$secondTrack}
                          ]
                        }"""
                    )
                    else -> MockResponse().setResponseCode(200).setBody("""{"ok":true}""")
                }
            }
        }

        val firstRes = repo.pullServerObservations(fullRefresh = false)
        assertTrue("Expected failure when 1 card was rejected", firstRes.isFailure)
        assertEquals("Cursor must NOT advance after rejected card", "", prefsStore.state.value.lastObservationsSyncIso)
        assertNotNull(db.cardDao().findByServerId("srv-ok"))
        assertNull(db.cardDao().findByServerId("srv-bad"))

        // Server fixes bad card -> retry loads missed card and advances cursor without duplicates
        corruptSecondCard = false
        val secondRes = repo.pullServerObservations(fullRefresh = false)
        assertTrue("Expected success on retry: $secondRes", secondRes.isSuccess)
        assertEquals("2026-12-26T15:00:00", prefsStore.state.value.lastObservationsSyncIso)
        assertNotNull(db.cardDao().findByServerId("srv-ok"))
        assertNotNull(db.cardDao().findByServerId("srv-bad"))
    }

    // -------------------------------------------------------------------------
    // T42 (BUG-23): Corrupted cardSnapshotJson returns SnapshotCorrupted without
    // replacing raw snapshot or touching main tables
    // -------------------------------------------------------------------------
    @Test
    fun `T42 BUG-23 mutateEdit on corrupted snapshot returns SnapshotCorrupted and preserves raw session`() = runBlocking {
        db.cardDao().upsertCard(
            CardEntity(
                localId = "card-42",
                serverId = "srv-42",
                dateIso = "2026-12-20T08:00:00",
                serverVersion = "v1",
                gpsInHeader = false,
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
                updatedLocallyAt = 1000L,
            )
        )
        val rawCorrupt = "{not-valid-json!!!"
        val rawDraft = """{"localObsId":"o1","note":"user-text"}"""
        db.editSessionDao().upsert(
            CardEditSessionEntity(
                ownerLogin = "tester",
                cardLocalId = "card-42",
                baseUpdatedLocallyAt = 1000L,
                baseServerVersion = "v1",
                cardSnapshotJson = rawCorrupt,
                hasChanges = true,
                draftObservationJson = rawDraft,
                updatedAt = 2000L,
            )
        )

        val res = repo.mutateEdit("card-42", clearDraftObservation = true) { _, snap -> snap }
        assertTrue("Expected SnapshotCorrupted, got $res", res is EditMutationResult.SnapshotCorrupted)
        val sessionAfter = db.editSessionDao().get("tester", "card-42")!!
        assertEquals(rawCorrupt, sessionAfter.cardSnapshotJson)
        assertEquals(rawDraft, sessionAfter.draftObservationJson)
    }

    // -------------------------------------------------------------------------
    // T44 (SQLite/Room actual SQL execution): MIGRATION_4_5 -> 5_6 -> 6_7 -> 7_8
    // on real Android SupportSQLiteDatabase comparing data before & after
    // -------------------------------------------------------------------------
    @Test
    fun `T44 real SQLite MIGRATION_4_5 through 7_8 preserves local cards and marks server rows SERVER_UNRESOLVED`() {
        val dbDir = File(System.getProperty("user.dir"), "build/tmp/rc5-test-dbs").apply { mkdirs() }
        val dbFile = File(dbDir, "migration_test_${System.nanoTime()}.db")
        val factory = FrameworkSQLiteOpenHelperFactory()
        val cfg = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("""CREATE TABLE cards (
                        localId TEXT PRIMARY KEY NOT NULL,
                        serverId TEXT NOT NULL DEFAULT '',
                        number TEXT NOT NULL DEFAULT '',
                        externalId TEXT NOT NULL DEFAULT '',
                        dateIso TEXT NOT NULL,
                        serverVersion TEXT NOT NULL DEFAULT '',
                        conflictJson TEXT NOT NULL DEFAULT '',
                        syncState TEXT NOT NULL DEFAULT 'DRAFT',
                        lifecycle TEXT NOT NULL DEFAULT 'ACTIVE',
                        completedAt INTEGER NOT NULL DEFAULT 0,
                        pendingOperationId TEXT NOT NULL DEFAULT ''
                    )""")
                    db.execSQL("""CREATE TABLE observations (
                        localObsId TEXT PRIMARY KEY NOT NULL,
                        cardLocalId TEXT NOT NULL,
                        sortOrder INTEGER NOT NULL,
                        taxonCode TEXT NOT NULL,
                        ruName TEXT NOT NULL,
                        latName TEXT NOT NULL,
                        count INTEGER NOT NULL DEFAULT 1,
                        gps TEXT NOT NULL DEFAULT ''
                    )""")
                    db.execSQL("INSERT INTO cards VALUES ('c_local','','','e1','2026-12-26T08:00:00','','','DRAFT','ACTIVE',0,'')")
                    db.execSQL("INSERT INTO cards VALUES ('c_srv','srv-1','10','e2','2026-12-25T08:00:00','v1','','SYNCED','COMPLETED',0,'')")
                    db.execSQL("INSERT INTO observations VALUES ('o_local','c_local',0,'100','Ворона','Corvus cornix',2,'55.75, 37.61')")
                    db.execSQL("INSERT INTO observations VALUES ('o_srv','c_srv',0,'200','Зяблик','Fringilla coelebs',3,'55.75, 37.61')")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()
        val helper = factory.create(cfg)
        val sqlite = helper.writableDatabase
        try {
            RuBirdsDatabase.MIGRATION_4_5.migrate(sqlite)
            RuBirdsDatabase.MIGRATION_5_6.migrate(sqlite)
            RuBirdsDatabase.MIGRATION_6_7.migrate(sqlite)
            RuBirdsDatabase.MIGRATION_7_8.migrate(sqlite)

            sqlite.query("SELECT localObsId, origin, serverRowIndex, rowIndexVersion, baseMatchKey FROM observations ORDER BY localObsId").use { c ->
                val map = LinkedHashMap<String, List<Any?>>()
                while (c.moveToNext()) {
                    map[c.getString(0)] = listOf(
                        c.getString(1),
                        if (c.isNull(2)) null else c.getInt(2),
                        c.getString(3),
                        c.getString(4),
                    )
                }
                assertEquals(listOf("LOCAL_NEW", null, "", ""), map["o_local"])
                assertEquals(listOf("SERVER_UNRESOLVED", null, "", ""), map["o_srv"])
            }
        } finally {
            sqlite.close()
            helper.close()
            dbFile.delete()
        }
    }
}
