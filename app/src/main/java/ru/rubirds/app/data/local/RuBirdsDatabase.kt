package ru.rubirds.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        TaxonEntity::class,
        RegionEntity::class,
        BiotopeEntity::class,
        WeatherEntity::class,
        BreedingCriterionEntity::class,
        RegionalChecklistEntryEntity::class,
        PersonalSpeciesEntity::class,
        CardEntity::class,
        ObservationEntity::class,
        TrackPointEntity::class,
        CardEditSessionEntity::class,
        OfflineMapRegionEntity::class,
    ],
    version = 9,
    exportSchema = false,
)
abstract class RuBirdsDatabase : RoomDatabase() {
    abstract fun catalogDao(): CatalogDao
    abstract fun cardDao(): CardDao
    abstract fun editSessionDao(): CardEditSessionDao
    abstract fun offlineMapDao(): OfflineMapDao

    companion object {
        internal val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cards ADD COLUMN serverVersion TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE cards ADD COLUMN conflictJson TEXT NOT NULL DEFAULT ''")
            }
        }

        internal val MIGRATION_2_3_STATEMENTS = listOf(
            "ALTER TABLE cards ADD COLUMN lifecycle TEXT NOT NULL DEFAULT 'ACTIVE'",
            "ALTER TABLE cards ADD COLUMN completedAt INTEGER NOT NULL DEFAULT 0",
            """
            UPDATE cards
            SET lifecycle = 'COMPLETED'
            WHERE syncState IN ('FINISHED', 'PENDING_UPLOAD', 'SYNCED', 'PENDING_DELETE', 'ERROR')
               OR serverId != ''
               OR number != ''
               OR deletionMark != 0
               OR posted != 0
            """.trimIndent(),
        )

        internal val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                MIGRATION_2_3_STATEMENTS.forEach { db.execSQL(it) }
            }
        }

        internal val MIGRATION_3_4_STATEMENTS = listOf(
            "ALTER TABLE cards ADD COLUMN pendingOperationId TEXT NOT NULL DEFAULT ''",
        )

        internal val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                MIGRATION_3_4_STATEMENTS.forEach { db.execSQL(it) }
            }
        }

        internal val MIGRATION_4_5_STATEMENTS = listOf(
            "ALTER TABLE cards ADD COLUMN gpsInHeader INTEGER DEFAULT NULL",
            "ALTER TABLE observations ADD COLUMN serverRowIndex INTEGER DEFAULT NULL",
            """
            UPDATE cards
            SET gpsInHeader = 0
            WHERE serverId = ''
              AND number = ''
              AND serverVersion = ''
              AND pendingOperationId = ''
              AND conflictJson = ''
              AND syncState IN ('DRAFT', 'FINISHED')
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS `card_edit_sessions` (
                `ownerLogin` TEXT NOT NULL,
                `cardLocalId` TEXT NOT NULL,
                `baseUpdatedLocallyAt` INTEGER NOT NULL,
                `baseServerVersion` TEXT NOT NULL,
                `cardSnapshotJson` TEXT NOT NULL,
                `hasChanges` INTEGER NOT NULL,
                `draftObservationJson` TEXT NOT NULL,
                `updatedAt` INTEGER NOT NULL,
                PRIMARY KEY(`ownerLogin`, `cardLocalId`)
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS `index_card_edit_sessions_cardLocalId` ON `card_edit_sessions` (`cardLocalId`)",
        )

        internal val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                MIGRATION_4_5_STATEMENTS.forEach { db.execSQL(it) }
            }
        }

        // BUG-14: Safe upgrade from either RC1 (v5 without serverRowIndex) or RC2 (v5 with serverRowIndex) to v6
        internal val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                var hasServerRowIndex = false
                db.query("PRAGMA table_info(`observations`)").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        if (nameIdx >= 0 && cursor.getString(nameIdx) == "serverRowIndex") {
                            hasServerRowIndex = true
                            break
                        }
                    }
                }
                if (!hasServerRowIndex) {
                    db.execSQL("ALTER TABLE observations ADD COLUMN serverRowIndex INTEGER DEFAULT NULL")
                }
                // Idempotent BUG-04 fix for any RC1-migrated guaranteed-local FINISHED cards still having NULL
                db.execSQL(
                    """
                    UPDATE cards
                    SET gpsInHeader = 0
                    WHERE gpsInHeader IS NULL
                      AND serverId = ''
                      AND number = ''
                      AND serverVersion = ''
                      AND pendingOperationId = ''
                      AND conflictJson = ''
                      AND syncState IN ('DRAFT', 'FINISHED')
                    """.trimIndent()
                )
            }
        }

        // BUG-20 + BUG-10: Explicit observation origin (LOCAL_NEW / SERVER_LINKED / SERVER_UNRESOLVED)
        // and rowIndexVersion so unconfirmed legacy/RC3 rows are NEVER sent as isNew=true.
        internal val MIGRATION_6_7_STATEMENTS = listOf(
            "ALTER TABLE observations ADD COLUMN origin TEXT NOT NULL DEFAULT 'LOCAL_NEW'",
            "ALTER TABLE observations ADD COLUMN rowIndexVersion TEXT NOT NULL DEFAULT ''",
            """
            UPDATE observations
            SET origin = 'LOCAL_NEW',
                serverRowIndex = NULL,
                rowIndexVersion = ''
            WHERE cardLocalId IN (
                SELECT localId FROM cards
                WHERE serverId = ''
                  AND number = ''
                  AND serverVersion = ''
                  AND pendingOperationId = ''
                  AND conflictJson = ''
                  AND syncState IN ('DRAFT', 'FINISHED')
            )
            """.trimIndent(),
            """
            UPDATE observations
            SET origin = 'SERVER_UNRESOLVED',
                serverRowIndex = NULL,
                rowIndexVersion = ''
            WHERE cardLocalId NOT IN (
                SELECT localId FROM cards
                WHERE serverId = ''
                  AND number = ''
                  AND serverVersion = ''
                  AND pendingOperationId = ''
                  AND conflictJson = ''
                  AND syncState IN ('DRAFT', 'FINISHED')
            )
            """.trimIndent(),
        )

        internal val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                MIGRATION_6_7_STATEMENTS.forEach { db.execSQL(it) }
            }
        }

        // BUG-25 (offline pre-edit key): preserve original (taxonCode|timeStr|gps) across offline edit -> commit -> later online backfill
        internal val MIGRATION_7_8_STATEMENTS = listOf(
            "ALTER TABLE observations ADD COLUMN baseMatchKey TEXT NOT NULL DEFAULT ''",
        )

        internal val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                MIGRATION_7_8_STATEMENTS.forEach { db.execSQL(it) }
            }
        }

        // RC8: persist explicit user intent to change card common GPS point across process death / offline edits / retries
        internal val MIGRATION_8_9_STATEMENTS = listOf(
            "ALTER TABLE cards ADD COLUMN commonGpsUpdatePending INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE cards ADD COLUMN commonGpsBaselineRaw TEXT NOT NULL DEFAULT ''",
        )

        internal val MIGRATION_8_9 = object : androidx.room.migration.Migration(8, 9) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                MIGRATION_8_9_STATEMENTS.forEach { db.execSQL(it) }
            }
        }

        @Volatile
        private var instance: RuBirdsDatabase? = null

        fun getInstance(context: Context): RuBirdsDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    RuBirdsDatabase::class.java,
                    "rubirds_offline.db",
                ).addMigrations(
                    MIGRATION_1_2,
                    MIGRATION_2_3,
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                ).build().also { instance = it }
            }
    }
}
