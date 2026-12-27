package ru.rubirds.app.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

data class CardWithObservations(
    @Embedded val card: CardEntity,
    @Relation(
        parentColumn = "localId",
        entityColumn = "cardLocalId",
    )
    val observations: List<ObservationEntity>,
    @Relation(
        parentColumn = "localId",
        entityColumn = "cardLocalId",
    )
    val trackPoints: List<TrackPointEntity>,
)

@Dao
interface CatalogDao {
    @Query("SELECT * FROM taxons ORDER BY ru ASC")
    fun observeTaxons(): Flow<List<TaxonEntity>>

    @Query("SELECT * FROM taxons WHERE isFolder = 0 AND isSpecies = 1 ORDER BY ru ASC")
    fun observeSpecies(): Flow<List<TaxonEntity>>

    @Query("SELECT * FROM taxons WHERE isFolder = 0 AND isSpecies = 1 ORDER BY ru ASC")
    suspend fun getAllSpecies(): List<TaxonEntity>

    @Query("SELECT * FROM taxons WHERE code = :code LIMIT 1")
    suspend fun getTaxon(code: String): TaxonEntity?

    @Query("SELECT * FROM regions ORDER BY name ASC")
    fun observeRegions(): Flow<List<RegionEntity>>

    @Query("SELECT * FROM regions ORDER BY name ASC")
    suspend fun getRegions(): List<RegionEntity>

    @Query("SELECT * FROM biotopes WHERE isFolder = 0 ORDER BY name ASC")
    fun observeBiotopes(): Flow<List<BiotopeEntity>>

    @Query("SELECT * FROM weather ORDER BY name ASC")
    fun observeWeather(): Flow<List<WeatherEntity>>

    @Query("SELECT * FROM breeding_criteria WHERE isFolder = 0 ORDER BY code ASC")
    fun observeCriteria(): Flow<List<BreedingCriterionEntity>>

    @Query("SELECT * FROM regional_checklists WHERE regionCode = :regionCode ORDER BY frequency DESC")
    suspend fun getChecklistForRegion(regionCode: String): List<RegionalChecklistEntryEntity>

    @Query("SELECT COUNT(*) FROM taxons")
    suspend fun countTaxons(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTaxons(items: List<TaxonEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRegions(items: List<RegionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBiotopes(items: List<BiotopeEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWeather(items: List<WeatherEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCriteria(items: List<BreedingCriterionEntity>)

    @Query("DELETE FROM regional_checklists")
    suspend fun clearChecklists()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChecklists(items: List<RegionalChecklistEntryEntity>)

    @Transaction
    suspend fun replaceAllCatalogs(
        taxons: List<TaxonEntity>,
        regions: List<RegionEntity>,
        biotopes: List<BiotopeEntity>,
        weather: List<WeatherEntity>,
        criteria: List<BreedingCriterionEntity>,
        checklists: List<RegionalChecklistEntryEntity>,
    ) {
        insertTaxons(taxons)
        insertRegions(regions)
        insertBiotopes(biotopes)
        insertWeather(weather)
        insertCriteria(criteria)
        clearChecklists()
        if (checklists.isNotEmpty()) {
            insertChecklists(checklists)
        }
    }

    @Query("SELECT * FROM personal_species")
    fun observePersonalSpecies(): Flow<List<PersonalSpeciesEntity>>

    @Query("SELECT * FROM personal_species")
    suspend fun getPersonalSpecies(): List<PersonalSpeciesEntity>

    @Query("DELETE FROM personal_species")
    suspend fun clearPersonalSpecies()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPersonalSpecies(items: List<PersonalSpeciesEntity>)

    @Transaction
    suspend fun replacePersonalSpecies(items: List<PersonalSpeciesEntity>) {
        clearPersonalSpecies()
        if (items.isNotEmpty()) insertPersonalSpecies(items)
    }
}

enum class AcceptUploadOutcome {
    ACCEPTED_EXACT,
    ACCEPTED_IN_FLIGHT_MERGED,
    CARD_MISSING,
    VERSION_CHANGED,
    ROW_MISMATCH,
}

@Dao
interface CardDao {
    @Transaction
    @Query("SELECT * FROM cards ORDER BY dateIso DESC, updatedLocallyAt DESC")
    fun observeAllCardsWithDetails(): Flow<List<CardWithObservations>>

    @Transaction
    @Query("SELECT * FROM cards WHERE localId = :localId LIMIT 1")
    fun observeCardWithDetails(localId: String): Flow<CardWithObservations?>

    @Transaction
    @Query("SELECT * FROM cards WHERE localId = :localId LIMIT 1")
    suspend fun getCardWithDetails(localId: String): CardWithObservations?

    @Query("SELECT * FROM cards WHERE serverId = :serverId LIMIT 1")
    suspend fun findByServerId(serverId: String): CardEntity?

    @Query("SELECT * FROM cards WHERE externalId = :externalId AND externalId != '' LIMIT 1")
    suspend fun findByExternalId(externalId: String): CardEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM cards WHERE localId != :exceptId AND substr(externalId, 1, 10) = :key COLLATE NOCASE)")
    suspend fun externalIdTaken(key: String, exceptId: String): Boolean

    @Transaction
    @Query("SELECT * FROM cards WHERE syncState IN (:states)")
    suspend fun getCardsByStates(states: List<String>): List<CardWithObservations>

    // R13: fetch all active candidates ordered by recency so policy filtering never misses today's draft behind a recently edited yesterday draft
    @Query("SELECT * FROM cards WHERE lifecycle = 'ACTIVE' AND deletionMark = 0 ORDER BY updatedLocallyAt DESC")
    suspend fun getActiveDraftCandidates(): List<CardEntity>

    // REPLACE deletes the parent and cascades to observations and GPS points.
    @Upsert
    suspend fun upsertCard(card: CardEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertObservation(obs: ObservationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertObservations(items: List<ObservationEntity>)

    @Query("DELETE FROM observations WHERE localObsId = :localObsId")
    suspend fun deleteObservation(localObsId: String)

    @Query("DELETE FROM observations WHERE cardLocalId = :cardLocalId")
    suspend fun deleteObservationsForCard(cardLocalId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrackPoint(pt: TrackPointEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrackPoints(pts: List<TrackPointEntity>)

    @Query("SELECT * FROM track_points WHERE cardLocalId = :cardLocalId ORDER BY id ASC")
    suspend fun getTrackPoints(cardLocalId: String): List<TrackPointEntity>

    @Query("SELECT * FROM track_points WHERE cardLocalId = :cardLocalId ORDER BY id ASC")
    fun observeTrackPoints(cardLocalId: String): Flow<List<TrackPointEntity>>

    @Query("DELETE FROM track_points WHERE cardLocalId = :cardLocalId")
    suspend fun deleteTrackPoints(cardLocalId: String)

    @Transaction
    suspend fun saveServerCard(
        card: CardEntity,
        observations: List<ObservationEntity>,
        track: List<TrackPointEntity>,
    ) {
        upsertCard(card)
        deleteObservationsForCard(card.localId)
        if (observations.isNotEmpty()) upsertObservations(observations)
        deleteTrackPoints(card.localId)
        if (track.isNotEmpty()) {
            insertTrackPoints(track)
        }
    }

    @Transaction
    suspend fun acceptUpload(snapshot: CardEntity, result: CardEntity): Boolean {
        val current = getCardWithDetails(snapshot.localId)?.card ?: return false
        if (current == snapshot) {
            upsertCard(result)
            return true
        } else if (result.syncState == CardSyncState.NEEDS_RECONCILIATION.name) {
            // Task 03: response lost while user edited card -> keep newer local edits AND preserve NEEDS_RECONCILIATION
            upsertCard(
                current.copy(
                    syncState = CardSyncState.NEEDS_RECONCILIATION.name,
                    lastError = result.lastError,
                )
            )
            return true
        } else if (result.syncState == CardSyncState.SYNCED.name &&
            result.serverId.isNotBlank() &&
            current.serverId == snapshot.serverId &&
            current.serverVersion == snapshot.serverVersion
        ) {
            // Task 03/R07: user edited the card while upload was in flight -> bind confirmed serverId/version,
            // keep newer local edits intact and queue them for a fresh upload with a new operationId
            val nextState = when {
                current.deletionMark -> CardSyncState.PENDING_DELETE.name
                current.syncState == CardSyncState.FINISHED.name || current.syncState == CardSyncState.PENDING_UPLOAD.name ->
                    CardSyncState.PENDING_UPLOAD.name
                else -> current.syncState
            }
            upsertCard(
                current.copy(
                    serverVersion = result.serverVersion,
                    serverId = result.serverId,
                    number = result.number,
                    gpsInHeader = result.gpsInHeader ?: current.gpsInHeader,
                    syncState = nextState,
                    pendingOperationId = java.util.UUID.randomUUID().toString(),
                    lastError = "",
                )
            )
            return true
        }
        return false
    }

    @Query("UPDATE cards SET gpsInHeader = :gpsInHeader WHERE localId = :localId AND serverVersion = :expectedVersion")
    suspend fun updateGpsInHeaderIfVersionMatches(localId: String, expectedVersion: String, gpsInHeader: Boolean): Int

    @Query("UPDATE observations SET latitude = :lat, longitude = :lon WHERE localObsId = :localObsId")
    suspend fun repairObservationCachedLatLon(localObsId: String, lat: Double, lon: Double)

    @Query("UPDATE observations SET serverRowIndex = :rowIndex, origin = :origin, rowIndexVersion = :rowIndexVersion, baseMatchKey = '' WHERE cardLocalId = :cardLocalId AND localObsId = :localObsId")
    suspend fun updateObservationRowLink(
        cardLocalId: String,
        localObsId: String,
        rowIndex: Int?,
        origin: String,
        rowIndexVersion: String,
    ): Int

    @Query("UPDATE observations SET serverRowIndex = NULL, origin = 'SERVER_UNRESOLVED', rowIndexVersion = '' WHERE cardLocalId = :cardLocalId AND origin != 'LOCAL_NEW'")
    suspend fun markNonNewRowsUnresolved(cardLocalId: String)

    // BUG-09 + BUG-11 + BUG-27 + T39 + T48: atomically update card version/state AND observation row links.
    // Returns explicit AcceptUploadOutcome; on VERSION_CHANGED or ROW_MISMATCH after a confirmed server POST,
    // transitions the card to NEEDS_RECONCILIATION while preserving newer local edits (no duplicate automatic POST).
    @Transaction
    suspend fun acceptUploadWithRowMapping(
        snapshot: CardEntity,
        result: CardEntity,
        rowMapping: Map<String, Int>,
    ): AcceptUploadOutcome {
        val currentBundle = getCardWithDetails(snapshot.localId) ?: return AcceptUploadOutcome.CARD_MISSING
        val current = currentBundle.card
        val currentObsIds = currentBundle.observations.map { it.localObsId }.toSet()
        if (current == snapshot) {
            if (rowMapping.keys.any { it !in currentObsIds }) {
                upsertCard(
                    current.copy(
                        syncState = CardSyncState.NEEDS_RECONCILIATION.name,
                        lastError = "Сервер сохранил карточку, но состав строк на устройстве изменился. Выполните сверку.",
                    )
                )
                return AcceptUploadOutcome.ROW_MISMATCH
            }
            upsertCard(result)
            for ((localObsId, rowIndex) in rowMapping) {
                val updated = updateObservationRowLink(
                    cardLocalId = snapshot.localId,
                    localObsId = localObsId,
                    rowIndex = rowIndex,
                    origin = ObservationOrigin.SERVER_LINKED.name,
                    rowIndexVersion = result.serverVersion,
                )
                if (updated != 1) {
                    throw IllegalStateException("Failed to bind rowIndex=$rowIndex for obs=$localObsId in card=${snapshot.localId}")
                }
            }
            return AcceptUploadOutcome.ACCEPTED_EXACT
        }
        // T39: User edited/added/deleted observations while POST was in flight on the same base serverVersion
        if (result.syncState == CardSyncState.SYNCED.name &&
            result.serverId.isNotBlank() &&
            current.serverId == snapshot.serverId &&
            current.serverVersion == snapshot.serverVersion
        ) {
            val nextState = when {
                current.deletionMark -> CardSyncState.PENDING_DELETE.name
                current.syncState == CardSyncState.FINISHED.name || current.syncState == CardSyncState.PENDING_UPLOAD.name ->
                    CardSyncState.PENDING_UPLOAD.name
                else -> current.syncState
            }
            upsertCard(
                current.copy(
                    serverVersion = result.serverVersion,
                    serverId = result.serverId,
                    number = result.number,
                    gpsInHeader = result.gpsInHeader ?: current.gpsInHeader,
                    syncState = nextState,
                    pendingOperationId = java.util.UUID.randomUUID().toString(),
                    lastError = "",
                )
            )
            // Bind confirmed serverRowIndex ONLY to rows still present in currentBundle;
            // newly added rows stay LOCAL_NEW, deleted rows are NOT resurrected.
            for (obs in currentBundle.observations) {
                val mappedIndex = rowMapping[obs.localObsId]
                if (mappedIndex != null) {
                    val updated = updateObservationRowLink(
                        cardLocalId = snapshot.localId,
                        localObsId = obs.localObsId,
                        rowIndex = mappedIndex,
                        origin = ObservationOrigin.SERVER_LINKED.name,
                        rowIndexVersion = result.serverVersion,
                    )
                    if (updated != 1) {
                        throw IllegalStateException("Failed to bind in-flight rowIndex=$mappedIndex for obs=${obs.localObsId}")
                    }
                }
            }
            return AcceptUploadOutcome.ACCEPTED_IN_FLIGHT_MERGED
        }
        // BUG-27: Server already confirmed the write, but local card version/identity changed concurrently ->
        // preserve newer local edits and move to NEEDS_RECONCILIATION so sync will NOT issue a duplicate POST.
        upsertCard(
            current.copy(
                syncState = CardSyncState.NEEDS_RECONCILIATION.name,
                lastError = "Сервер сохранил карточку, но локальная версия изменилась во время отправки. Выполните сверку.",
            )
        )
        return AcceptUploadOutcome.VERSION_CHANGED
    }

    @Transaction
    suspend fun commitEditedCard(
        card: CardEntity,
        observations: List<ObservationEntity>,
    ) {
        upsertCard(card)
        deleteObservationsForCard(card.localId)
        if (observations.isNotEmpty()) upsertObservations(observations)
    }

    @Query("DELETE FROM cards WHERE localId = :localId")
    suspend fun deleteCardLocally(localId: String)

    @Query("SELECT COUNT(*) FROM cards WHERE syncState IN ('PENDING_UPLOAD', 'PENDING_DELETE', 'NEEDS_RECONCILIATION', 'ERROR')")
    fun observePendingCount(): Flow<Int>
}

@Dao
interface CardEditSessionDao {
    @Query("SELECT * FROM card_edit_sessions WHERE ownerLogin = :ownerLogin AND cardLocalId = :cardLocalId LIMIT 1")
    suspend fun get(ownerLogin: String, cardLocalId: String): CardEditSessionEntity?

    @Query("SELECT * FROM card_edit_sessions WHERE ownerLogin = :ownerLogin AND cardLocalId = :cardLocalId LIMIT 1")
    fun observe(ownerLogin: String, cardLocalId: String): Flow<CardEditSessionEntity?>

    @Query("SELECT cardLocalId FROM card_edit_sessions WHERE ownerLogin = :ownerLogin")
    fun observeActiveSessionCardIds(ownerLogin: String): Flow<List<String>>

    @Query("SELECT cardLocalId FROM card_edit_sessions WHERE ownerLogin = :ownerLogin")
    suspend fun getActiveSessionCardIds(ownerLogin: String): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM card_edit_sessions WHERE cardLocalId = :cardLocalId)")
    suspend fun hasAnySessionForCard(cardLocalId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: CardEditSessionEntity)

    @Query("DELETE FROM card_edit_sessions WHERE ownerLogin = :ownerLogin AND cardLocalId = :cardLocalId")
    suspend fun delete(ownerLogin: String, cardLocalId: String)

    @Query("DELETE FROM card_edit_sessions WHERE ownerLogin = :ownerLogin")
    suspend fun deleteAllForOwner(ownerLogin: String)
}

@Dao
interface OfflineMapDao {
    @Query("SELECT * FROM offline_map_regions ORDER BY groupName ASC, name ASC")
    fun observeRegions(): Flow<List<OfflineMapRegionEntity>>

    @Query("SELECT * FROM offline_map_regions ORDER BY groupName ASC, name ASC")
    suspend fun getAll(): List<OfflineMapRegionEntity>

    @Query("SELECT * FROM offline_map_regions WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): OfflineMapRegionEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDefaults(items: List<OfflineMapRegionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: OfflineMapRegionEntity)
}
