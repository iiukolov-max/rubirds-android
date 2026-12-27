package ru.rubirds.app.data.repository

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.local.*
import ru.rubirds.app.data.remote.NetworkModule
import ru.rubirds.app.data.remote.dto.ServerCardDto
import ru.rubirds.app.data.remote.dto.ServerObservationDto
import ru.rubirds.app.data.remote.dto.ServerTrackPointDto
import ru.rubirds.app.util.GpsParseResult

class CardEditSessionTest {

    private fun sampleCard(
        syncState: CardSyncState = CardSyncState.SYNCED,
        lifecycle: CardLifecycle = CardLifecycle.COMPLETED,
        serverId: String = "srv-1",
        gpsInHeader: Boolean? = false,
        conflictJson: String = "",
        deletionMark: Boolean = false,
    ) = CardEntity(
        localId = "loc-1",
        serverId = serverId,
        dateIso = "2026-12-20T09:00:00",
        serverVersion = "v1",
        conflictJson = conflictJson,
        route = "Парк",
        gpsInHeader = gpsInHeader,
        deletionMark = deletionMark,
        syncState = syncState.name,
        lifecycle = lifecycle.name,
        completedAt = 1_700_000_000_000L,
    )

    private fun sampleObs(
        id: String = "o1",
        gps: String = "55.755800, 37.617300",
        count: Int = 2,
        serverRowIndex: Int? = 1,
    ) = ObservationEntity(
        localObsId = id,
        cardLocalId = "loc-1",
        sortOrder = 0,
        taxonCode = "T1",
        ruName = "Синица большая",
        latName = "Parus major",
        count = count,
        gps = gps,
        latitude = 55.7558,
        longitude = 37.6173,
        serverRowIndex = serverRowIndex,
    )

    @Test
    fun editAndRevertProducesNoMeaningfulChanges() {
        val base = CardWithObservations(sampleCard(), listOf(sampleObs()), emptyList()).toEditableSnapshot()
        val edited = base.copy(observations = base.observations.map { it.copy(count = 5) })
        assertTrue(edited.hasMeaningfulChangesComparedTo(base))
        val reverted = edited.copy(observations = edited.observations.map { it.copy(count = 2) })
        assertFalse(reverted.hasMeaningfulChangesComparedTo(base))
        // BUG-01: serverRowIndex preserved through snapshot round-trip
        assertEquals(1, reverted.observations.first().serverRowIndex)
    }

    @Test
    fun analyzeCommonGpsCoversValidUnrecognizedInconsistentAndUnknown() {
        val o1 = sampleObs("o1", "56,123456; 38,654321")
        val o2 = sampleObs("o2", "56,123456; 38,654321")
        val oBad1 = sampleObs("b1", "лес у моста").copy(latitude = null, longitude = null)
        val oBad2 = sampleObs("b2", "лес у моста").copy(latitude = null, longitude = null)
        val oDiff = sampleObs("o3", "55.000000, 37.000000")
        val oEmpty = sampleObs("o4", "")

        assertEquals(CommonGpsState.Individual, analyzeCommonGps(false, listOf(o1, o2)))
        assertEquals(CommonGpsState.UnknownMode, analyzeCommonGps(null, listOf(o1, o2)))

        val consistent = analyzeCommonGps(true, listOf(o1, o2))
        assertTrue(consistent is CommonGpsState.CommonConsistent)
        assertEquals("56,123456; 38,654321", (consistent as CommonGpsState.CommonConsistent).sharedRawGps)

        // Section 4: identical but unparseable GPS -> CommonUnrecognized (blocks adding new species!)
        val unrec = analyzeCommonGps(true, listOf(oBad1, oBad2))
        assertTrue(unrec is CommonGpsState.CommonUnrecognized)
        assertEquals("лес у моста", (unrec as CommonGpsState.CommonUnrecognized).sharedRawGps)

        assertEquals(CommonGpsState.CommonInconsistent, analyzeCommonGps(true, listOf(o1, oDiff)))
        assertEquals(CommonGpsState.CommonInconsistent, analyzeCommonGps(true, listOf(o1, oEmpty)))
        assertEquals(CommonGpsState.CommonInconsistent, analyzeCommonGps(true, emptyList()))
    }

    @Test
    fun beginEditSessionAndDequeuePolicyGuardsAllStates() {
        assertTrue(canBeginEditSession(sampleCard(), isUploadInFlight = false).isAllowed)
        assertFalse(canBeginEditSession(sampleCard(), isUploadInFlight = true).isAllowed)
        assertFalse(canBeginEditSession(sampleCard(lifecycle = CardLifecycle.ACTIVE, syncState = CardSyncState.DRAFT), false).isAllowed)
        assertFalse(canBeginEditSession(sampleCard(syncState = CardSyncState.PENDING_DELETE), false).isAllowed)
        assertFalse(canBeginEditSession(sampleCard(syncState = CardSyncState.NEEDS_RECONCILIATION), false).isAllowed)
        assertFalse(canBeginEditSession(sampleCard(conflictJson = "{\"ok\":false}"), false).isAllowed)

        // BUG-08: PENDING_UPLOAD cannot be silently edited; requires explicit dequeue confirmation
        val pendingCard = sampleCard(syncState = CardSyncState.PENDING_UPLOAD)
        assertTrue(requiresDequeueBeforeEdit(pendingCard))
        assertFalse(canBeginEditSession(pendingCard, isUploadInFlight = false).isAllowed)
    }

    @Test
    fun restoreFromServerPolicyGuardsLocalSessionAndQueue() {
        assertTrue(canRestoreFromServer(sampleCard(syncState = CardSyncState.FINISHED), hasActiveSession = false, isUploadInFlight = false).isAllowed)
        assertFalse(canRestoreFromServer(sampleCard(serverId = ""), hasActiveSession = false, isUploadInFlight = false).isAllowed)
        assertFalse(canRestoreFromServer(sampleCard(), hasActiveSession = true, isUploadInFlight = false).isAllowed)
        assertFalse(canRestoreFromServer(sampleCard(), hasActiveSession = false, isUploadInFlight = true).isAllowed)
        assertFalse(canRestoreFromServer(sampleCard(syncState = CardSyncState.PENDING_UPLOAD), false, false).isAllowed)
        assertFalse(canRestoreFromServer(sampleCard(syncState = CardSyncState.PENDING_DELETE), false, false).isAllowed)
        assertFalse(canRestoreFromServer(sampleCard(syncState = CardSyncState.NEEDS_RECONCILIATION), false, false).isAllowed)
    }

    @Test
    fun validateServerCardForRestoreRejectsIncompleteTrackOrObservations() {
        val validObs = listOf(ServerObservationDto(rowIndex = 1, taxonCode = "T1", ru = "Синица", count = 2, gps = "55.75, 37.61"))
        val validTrack = listOf(ServerTrackPointDto(dt = "2026-12-20T09:05:00", gps = "55.75, 37.61"))

        // Missing track (null) must FAIL (distinguished from explicitly empty [])
        val missingTrack = ServerCardDto(id = "srv-1", date = "2026-12-20T09:00:00", version = "v2", observations = validObs, track = null)
        assertTrue(validateServerCardForRestore(missingTrack, "srv-1").isFailure)

        // Missing observations (null) must FAIL
        val missingObs = ServerCardDto(id = "srv-1", date = "2026-12-20T09:00:00", version = "v2", observations = null, track = emptyList())
        assertTrue(validateServerCardForRestore(missingObs, "srv-1").isFailure)

        // Explicitly empty track ([]) is VALID
        val explicitEmptyTrack = ServerCardDto(id = "srv-1", date = "2026-12-20T09:00:00", version = "v2", observations = validObs, track = emptyList())
        assertTrue(validateServerCardForRestore(explicitEmptyTrack, "srv-1").isSuccess)

        // Unparseable track point must FAIL (no silent mapNotNull drop)
        val badTrack = ServerCardDto(
            id = "srv-1",
            date = "2026-12-20T09:00:00",
            version = "v2",
            observations = validObs,
            track = validTrack + ServerTrackPointDto(dt = "2026-12-20T09:06:00", gps = "некорректно"),
        )
        assertTrue(validateServerCardForRestore(badTrack, "srv-1").isFailure)

        // Valid full card passes
        val okCard = ServerCardDto(id = "srv-1", date = "2026-12-20T09:00:00", version = "v2", observations = validObs, track = validTrack)
        val res = validateServerCardForRestore(okCard, "srv-1")
        assertTrue(res.isSuccess)
        assertEquals(1, res.getOrThrow().trackPoints.size)
    }

    @Test
    fun validateServerCardForRestoreNormalizesLegacyZeroCountTo1() {
        val zeroObs = listOf(ServerObservationDto(rowIndex = 1, taxonCode = "T1", ru = "Синица", count = 0, gps = "55.75, 37.61"))
        val card = ServerCardDto(id = "srv-1", date = "2026-12-20T09:00:00", version = "v2", observations = zeroObs, track = emptyList())
        val res = validateServerCardForRestore(card, "srv-1")
        assertTrue(res.isSuccess)
        assertEquals(1, res.getOrThrow().observations.single().count)
        assertEquals(1, res.getOrThrow().card.observations!!.single().count)

        val negativeCard = card.copy(observations = listOf(zeroObs.single().copy(count = -1)))
        assertTrue(validateServerCardForRestore(negativeCard, "srv-1").isFailure)
    }

    @Test
    fun bug06TenConcurrentIncrementsNeverLoseUpdatesUnderMutex() = runBlocking {
        val mutex = Mutex()
        var snap = CardWithObservations(sampleCard(), listOf(sampleObs(count = 3)), emptyList()).toEditableSnapshot()
        val jobs = (1..10).map {
            async {
                mutex.withLock {
                    snap = snap.copy(observations = snap.observations.map { it.copy(count = it.count + 1) })
                }
            }
        }
        jobs.awaitAll()
        assertEquals(13, snap.observations.first().count)
    }

    @Test
    fun bug07DraftObservationEditorStateRoundTrip() {
        val state = DraftObservationEditorState(
            localObsId = "o1",
            taxonCode = "T1",
            ruName = "Рябинник",
            latName = "Turdus pilaris",
            countText = "12",
            notWild = false,
            criterionCode = "A1",
            biotopeCode = "B2",
            timeStr = "08:16",
            note = "Несохранённый комментарий",
            lat = 55.75,
            lon = 37.61,
        )
        val json = NetworkModule.json.encodeToString(state)
        val restored = NetworkModule.json.decodeFromString<DraftObservationEditorState>(json)
        assertEquals(state, restored)
    }

    @Test
    fun resolveObservationGpsHandlesStaleCacheAndUnrecognizedRaw() {
        val staleCache = sampleObs(gps = "56,123456; 38,654321").copy(latitude = null, longitude = null)
        val res = resolveObservationGps(staleCache)
        assertTrue(res is GpsParseResult.Valid)
        assertEquals(56.123456, (res as GpsParseResult.Valid).lat, 1e-6)

        val badRaw = sampleObs(gps = "у моста").copy(latitude = null, longitude = null)
        val resBad = resolveObservationGps(badRaw)
        assertTrue(resBad is GpsParseResult.Unrecognized)
        assertEquals("у моста", (resBad as GpsParseResult.Unrecognized).raw)
    }

    @Test
    fun bug04Migration4To5CoversLocalFinishedAndServerRowIndex() {
        val stmts = RuBirdsDatabase.MIGRATION_4_5_STATEMENTS
        assertTrue(stmts.any { it.contains("ADD COLUMN gpsInHeader INTEGER DEFAULT NULL") })
        assertTrue(stmts.any { it.contains("ADD COLUMN serverRowIndex INTEGER DEFAULT NULL") })
        assertTrue(stmts.any { it.contains("syncState IN ('DRAFT', 'FINISHED')") && it.contains("serverVersion = ''") })
        assertTrue(stmts.any { it.contains("CREATE TABLE IF NOT EXISTS `card_edit_sessions`") })
        assertTrue(stmts.any { it.contains("PRIMARY KEY(`ownerLogin`, `cardLocalId`)") })
    }

    @Test
    fun bug09AndT34ValidateRowMappingAcceptsCompleteAndRejectsIncompleteOrDuplicates() {
        val expected = listOf("u1", "u2", "u3")
        val okMapping = listOf(
            ru.rubirds.app.data.remote.dto.RowMappingEntryDto("u1", 1),
            ru.rubirds.app.data.remote.dto.RowMappingEntryDto("u2", 2),
            ru.rubirds.app.data.remote.dto.RowMappingEntryDto("u3", 3),
        )
        val okRes = validateRowMapping(expected, okMapping)
        assertTrue(okRes.isSuccess)
        assertEquals(mapOf("u1" to 1, "u2" to 2, "u3" to 3), okRes.getOrThrow())

        // Missing rowMapping -> fail (triggers NEEDS_RECONCILIATION without blind retry POST)
        assertTrue(validateRowMapping(expected, null).isFailure)
        // Partial rowMapping -> fail
        assertTrue(validateRowMapping(expected, okMapping.take(2)).isFailure)
        // Duplicate rowIndex -> fail
        val dupIdx = listOf(
            ru.rubirds.app.data.remote.dto.RowMappingEntryDto("u1", 1),
            ru.rubirds.app.data.remote.dto.RowMappingEntryDto("u2", 1),
            ru.rubirds.app.data.remote.dto.RowMappingEntryDto("u3", 3),
        )
        assertTrue(validateRowMapping(expected, dupIdx).isFailure)
        // Unknown clientRowId -> fail
        val unknownCid = listOf(
            ru.rubirds.app.data.remote.dto.RowMappingEntryDto("u1", 1),
            ru.rubirds.app.data.remote.dto.RowMappingEntryDto("u2", 2),
            ru.rubirds.app.data.remote.dto.RowMappingEntryDto("u999", 3),
        )
        assertTrue(validateRowMapping(expected, unknownCid).isFailure)
    }

    @Test
    fun bug10AndBug13MatchObservationRowIndicesUniquelyRejectsAmbiguousDuplicates() {
        val l1 = sampleObs("loc1", "55.75, 37.61").copy(taxonCode = "T1", timeStr = "08:15", serverRowIndex = null)
        val l2 = sampleObs("loc2", "55.76, 37.62").copy(taxonCode = "T2", timeStr = "08:20", serverRowIndex = null)
        val r1 = ServerObservationDto(rowIndex = 1, taxonCode = "T1", time = "08:15", gps = "55.75, 37.61")
        val r2 = ServerObservationDto(rowIndex = 2, taxonCode = "T2", time = "08:20", gps = "55.76, 37.62")

        assertEquals(mapOf("loc1" to 1, "loc2" to 2), matchObservationRowIndicesUniquely(listOf(l1, l2), listOf(r1, r2)))

        // Duplicate remote key -> ambiguous -> must return null instead of guessing
        val rDup = ServerObservationDto(rowIndex = 3, taxonCode = "T1", time = "08:15", gps = "55.75, 37.61")
        assertEquals(null, matchObservationRowIndicesUniquely(listOf(l1, l2), listOf(r1, r2, rDup)))
    }
}
