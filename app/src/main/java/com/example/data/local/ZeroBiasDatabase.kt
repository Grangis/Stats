package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        HistoricalGameEntity::class,
        TeamSeasonProfileEntity::class,
        GroundingCacheEntity::class,
        SyncMetadataEntity::class,
        PredictionSnapshotEntity::class,
        ParlayLedgerEntity::class,
        ModelWeightsEntity::class,
        TokenLedgerEntity::class,
        ShadowLegEntity::class,
        ShadowSlipEntity::class,
        BankrollSlipEntity::class,
        ModelCalibrationEntity::class,
        GlobalModifierWeightsEntity::class,
        CompletedScoreCacheEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class ZeroBiasDatabase : RoomDatabase() {

    abstract fun zeroBiasDao(): ZeroBiasDao

    companion object {
        @Volatile
        private var INSTANCE: ZeroBiasDatabase? = null

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE model_weights ADD COLUMN rollingClvPts REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE model_weights ADD COLUMN lastAutopsyNote TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE model_weights ADD COLUMN lastAutopsyEpochDay INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `token_ledger` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `timestampMs` INTEGER NOT NULL,
                        `yearMonth` TEXT NOT NULL,
                        `epochDay` INTEGER NOT NULL,
                        `modelName` TEXT NOT NULL,
                        `operationType` TEXT NOT NULL,
                        `driveMode` TEXT NOT NULL,
                        `promptTokens` INTEGER NOT NULL,
                        `candidateTokens` INTEGER NOT NULL,
                        `thoughtTokens` INTEGER NOT NULL,
                        `cachedTokens` INTEGER NOT NULL,
                        `usedSearchGrounding` INTEGER NOT NULL,
                        `estimatedCostUsd` REAL NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `shadow_legs` (
                        `legHash` TEXT NOT NULL PRIMARY KEY,
                        `eventId` TEXT NOT NULL,
                        `sportBadge` TEXT NOT NULL,
                        `sportKey` TEXT NOT NULL,
                        `espnLeaguePath` TEXT NOT NULL,
                        `espnEventId` TEXT NOT NULL,
                        `matchup` TEXT NOT NULL,
                        `homeTeamFull` TEXT NOT NULL,
                        `awayTeamFull` TEXT NOT NULL,
                        `commenceTimeIso` TEXT NOT NULL,
                        `commenceTimeMs` INTEGER NOT NULL,
                        `sportDurationBufferMs` INTEGER NOT NULL,
                        `marketGroup` TEXT NOT NULL,
                        `selectionSide` TEXT NOT NULL,
                        `participantName` TEXT NOT NULL,
                        `selectionLabel` TEXT NOT NULL,
                        `numericLine` REAL,
                        `americanOdds` INTEGER NOT NULL,
                        `decimalOdds` REAL NOT NULL,
                        `bookmakerKey` TEXT NOT NULL,
                        `isLiveAtEntry` INTEGER NOT NULL,
                        `rawProb` REAL NOT NULL,
                        `calibratedProb` REAL NOT NULL,
                        `sharpConsensusProb` REAL NOT NULL,
                        `closingSharpProb` REAL,
                        `clvDelta` REAL,
                        `hadWeatherSignal` INTEGER NOT NULL,
                        `hadSlumpSignal` INTEGER NOT NULL,
                        `hadRestSignal` INTEGER NOT NULL,
                        `settlementStatus` TEXT NOT NULL,
                        `resolvedScoreSummary` TEXT,
                        `resolutionTier` TEXT,
                        `isCalibrated` INTEGER NOT NULL,
                        `createdAtMs` INTEGER NOT NULL,
                        `settledAtMs` INTEGER
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `shadow_slips` (
                        `slipHash` TEXT NOT NULL PRIMARY KEY,
                        `cardTitle` TEXT NOT NULL,
                        `strategyTag` TEXT NOT NULL,
                        `legCount` INTEGER NOT NULL,
                        `legsJson` TEXT NOT NULL,
                        `originalDecimalOdds` REAL NOT NULL,
                        `effectiveDecimalOdds` REAL NOT NULL,
                        `modelProjectedHitPct` REAL NOT NULL,
                        `evPercent` REAL NOT NULL,
                        `expectedLogGrowth` REAL NOT NULL,
                        `virtualStakeUsd` REAL NOT NULL,
                        `settlementStatus` TEXT NOT NULL,
                        `virtualNetProfitUsd` REAL NOT NULL,
                        `createdAtMs` INTEGER NOT NULL,
                        `settledAtMs` INTEGER
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `bankroll_slips` (
                        `slipId` TEXT NOT NULL PRIMARY KEY,
                        `slipHash` TEXT NOT NULL,
                        `cardTitle` TEXT NOT NULL,
                        `strategyTag` TEXT NOT NULL,
                        `legCount` INTEGER NOT NULL,
                        `legsJson` TEXT NOT NULL,
                        `stakeUsd` REAL NOT NULL,
                        `profitBoostPct` INTEGER NOT NULL,
                        `originalDecimalOdds` REAL NOT NULL,
                        `effectiveDecimalOdds` REAL NOT NULL,
                        `grossPayoutUsd` REAL NOT NULL,
                        `netProfitUsd` REAL NOT NULL,
                        `modelProjectedHitPct` REAL NOT NULL,
                        `evPercent` REAL NOT NULL,
                        `expectedLogGrowth` REAL NOT NULL,
                        `bookmakerSummary` TEXT NOT NULL,
                        `settlementStatus` TEXT NOT NULL,
                        `isStatCorrectionOverride` INTEGER NOT NULL,
                        `firestoreMirrorId` TEXT,
                        `createdAtMs` INTEGER NOT NULL,
                        `settledAtMs` INTEGER
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `model_calibration` (
                        `calibrationKey` TEXT NOT NULL PRIMARY KEY,
                        `alpha` REAL NOT NULL,
                        `beta` REAL NOT NULL,
                        `gradedCount` INTEGER NOT NULL,
                        `winsCount` INTEGER NOT NULL,
                        `brierSum` REAL NOT NULL,
                        `clvSum` REAL NOT NULL,
                        `clvSampleCount` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `global_modifier_weights` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `weatherWeight` REAL NOT NULL,
                        `slumpWeight` REAL NOT NULL,
                        `restWeight` REAL NOT NULL,
                        `updatesCount` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `completed_scores_cache` (
                        `eventId` TEXT NOT NULL PRIMARY KEY,
                        `sportKey` TEXT NOT NULL,
                        `homeTeam` TEXT NOT NULL,
                        `awayTeam` TEXT NOT NULL,
                        `homeScore` REAL NOT NULL,
                        `awayScore` REAL NOT NULL,
                        `totalGamesOrPoints` REAL,
                        `isWalkoverOrVoid` INTEGER NOT NULL,
                        `sourceTier` TEXT NOT NULL,
                        `rawSummary` TEXT NOT NULL,
                        `cachedAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): ZeroBiasDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    ZeroBiasDatabase::class.java,
                    "zerobias_edge_cache.db"
                )
                    .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
