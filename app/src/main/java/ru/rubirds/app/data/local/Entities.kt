package ru.rubirds.app.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "taxons",
    indices = [Index("ruNorm"), Index("latNorm"), Index("isSpecies")]
)
data class TaxonEntity(
    @PrimaryKey val code: String,
    val parentCode: String,
    val isFolder: Boolean,
    val isSpecies: Boolean,
    val ru: String,
    val lat: String,
    val ruNorm: String,
    val latNorm: String,
    val guid: String,
    val rarity: String,
    val gbifKey: Long,
    val thumb: String?,
)

@Entity(tableName = "regions", indices = [Index("name")])
data class RegionEntity(
    @PrimaryKey val code: String,
    val parentCode: String,
    val name: String,
    val regionCode: String,
    val osmId: String,
)

@Entity(tableName = "biotopes")
data class BiotopeEntity(
    @PrimaryKey val code: String,
    val parentCode: String,
    val isFolder: Boolean,
    val name: String,
)

@Entity(tableName = "weather")
data class WeatherEntity(
    @PrimaryKey val code: String,
    val name: String,
)

@Entity(tableName = "breeding_criteria")
data class BreedingCriterionEntity(
    @PrimaryKey val code: String,
    val parentCode: String,
    val isFolder: Boolean,
    val criterionCode: String,
    val name: String,
    val en: String,
)

@Entity(
    tableName = "regional_checklists",
    primaryKeys = ["regionCode", "taxonCode"],
    indices = [Index("regionCode"), Index("taxonCode")]
)
data class RegionalChecklistEntryEntity(
    val regionCode: String,
    val taxonCode: String,
    val frequency: Double,
)

@Entity(tableName = "personal_species")
data class PersonalSpeciesEntity(
    @PrimaryKey val taxonCode: String,
    val firstDate: String,
    val lastDate: String,
    val encounters: Int,
    val inLifeList: Boolean,
    val inCurrentYear: Boolean,
)

enum class CardLifecycle {
    ACTIVE,
    COMPLETED,
}

enum class CardSyncState {
    DRAFT,
    FINISHED,
    PENDING_UPLOAD,
    NEEDS_RECONCILIATION,
    SYNCED,
    PENDING_DELETE,
    ERROR,
}

@Entity(
    tableName = "cards",
    indices = [Index("serverId"), Index("dateIso"), Index("syncState")]
)
data class CardEntity(
    @PrimaryKey val localId: String,
    val serverId: String = "",
    val number: String = "",
    val externalId: String = "",
    val dateIso: String,
    @androidx.room.ColumnInfo(defaultValue = "''") val serverVersion: String = "",
    @androidx.room.ColumnInfo(defaultValue = "''") val conflictJson: String = "",
    val modifiedAt: String = "",
    val regionCode: String = "",
    val biotopeCode: String = "",
    val weatherCode: String = "",
    val route: String = "",
    val comment: String = "",
    val routeLengthKm: Double = 0.0,
    val temperature: Double = 0.0,
    val fullList: Boolean = false,
    val hideGps: Boolean = false,
    val noGbif: Boolean = false,
    val useTrack: Boolean = true,
    val feeder: Boolean = false,
    val temporarilyHidden: Boolean = false,
    val gpsInHeader: Boolean? = null,
    val posted: Boolean = false,
    val deletionMark: Boolean = false,
    val observersCsv: String = "",
    val syncState: String = CardSyncState.DRAFT.name,
    @androidx.room.ColumnInfo(defaultValue = "'ACTIVE'") val lifecycle: String = CardLifecycle.ACTIVE.name,
    @androidx.room.ColumnInfo(defaultValue = "0") val completedAt: Long = 0L,
    @androidx.room.ColumnInfo(defaultValue = "''") val pendingOperationId: String = "",
    @androidx.room.ColumnInfo(defaultValue = "0") val commonGpsUpdatePending: Boolean = false,
    @androidx.room.ColumnInfo(defaultValue = "''") val commonGpsBaselineRaw: String = "",
    val lastError: String = "",
    val updatedLocallyAt: Long = System.currentTimeMillis(),
)

enum class ObservationOrigin {
    LOCAL_NEW,
    SERVER_LINKED,
    SERVER_UNRESOLVED,
}

@Entity(
    tableName = "observations",
    foreignKeys = [
        ForeignKey(
            entity = CardEntity::class,
            parentColumns = ["localId"],
            childColumns = ["cardLocalId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("cardLocalId"), Index("taxonCode")]
)
data class ObservationEntity(
    @PrimaryKey val localObsId: String,
    val cardLocalId: String,
    val sortOrder: Int,
    val taxonCode: String,
    val ruName: String,
    val latName: String,
    val count: Int = 1,
    val note: String = "",
    val gps: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null,
    val timeStr: String = "",
    val criterionCode: String = "",
    val biotopeCode: String = "",
    val notWild: Boolean = false,
    val serverRowIndex: Int? = null,
    @androidx.room.ColumnInfo(defaultValue = "'LOCAL_NEW'") val origin: String = ObservationOrigin.LOCAL_NEW.name,
    @androidx.room.ColumnInfo(defaultValue = "''") val rowIndexVersion: String = "",
    @androidx.room.ColumnInfo(defaultValue = "''") val baseMatchKey: String = "",
)

@Entity(
    tableName = "track_points",
    foreignKeys = [
        ForeignKey(
            entity = CardEntity::class,
            parentColumns = ["localId"],
            childColumns = ["cardLocalId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("cardLocalId")]
)
data class TrackPointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val cardLocalId: String,
    val recordedAtIso: String,
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float = 0f,
    val speedMps: Float = 0f,
)

@Entity(
    tableName = "card_edit_sessions",
    primaryKeys = ["ownerLogin", "cardLocalId"],
    indices = [Index("cardLocalId")],
)
data class CardEditSessionEntity(
    val ownerLogin: String,
    val cardLocalId: String,
    val baseUpdatedLocallyAt: Long,
    val baseServerVersion: String,
    val cardSnapshotJson: String,
    val hasChanges: Boolean = false,
    val draftObservationJson: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
)

enum class OfflineMapStatus {
    IDLE,
    DOWNLOADING,
    READY,
    ERROR,
}

@Entity(tableName = "offline_map_regions")
data class OfflineMapRegionEntity(
    @PrimaryKey val id: String,
    val name: String,
    val groupName: String,
    val south: Double,
    val north: Double,
    val west: Double,
    val east: Double,
    val minZoom: Int,
    val maxZoom: Int,
    val estimatedTiles: Int,
    val downloadedTiles: Int = 0,
    val sizeBytes: Long = 0L,
    val status: String = OfflineMapStatus.IDLE.name,
    val updatedAt: Long = 0L,
)
