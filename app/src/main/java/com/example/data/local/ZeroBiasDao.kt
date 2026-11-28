package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ZeroBiasDao {

    // --- Historical Games (Immutable STATUS_FINAL Cache) ---
    @Query("SELECT * FROM historical_games WHERE eventId = :eventId LIMIT 1")
    suspend fun getHistoricalGame(eventId: String): HistoricalGameEntity?

    @Query("SELECT * FROM historical_games WHERE eventId IN (:eventIds) AND isFinal = 1")
    suspend fun getFinalGamesByIds(eventIds: List<String>): List<HistoricalGameEntity>

    @Query("SELECT * FROM historical_games WHERE sport = :sport AND isFinal = 1 ORDER BY gameDateYmd DESC, recordedAtMs DESC LIMIT :limit")
    suspend fun getRecentFinalGamesBySport(sport: String, limit: Int = 400): List<HistoricalGameEntity>

    @Query("SELECT * FROM historical_games WHERE sport = :sport AND (homeAbbr = :abbr OR awayAbbr = :abbr) AND isFinal = 1 ORDER BY gameDateYmd DESC LIMIT :limit")
    suspend fun getTeamFinalGames(sport: String, abbr: String, limit: Int = 40): List<HistoricalGameEntity>

    @Query("SELECT * FROM historical_games WHERE sport = :sport AND ((homeAbbr = :abbrA AND awayAbbr = :abbrB) OR (homeAbbr = :abbrB AND awayAbbr = :abbrA)) AND isFinal = 1 ORDER BY gameDateYmd DESC LIMIT 4")
    suspend fun getHeadToHeadGames(sport: String, abbrA: String, abbrB: String): List<HistoricalGameEntity>

    @Query("SELECT * FROM historical_games WHERE sport IN ('NBA', 'NFL') AND isFinal = 1 AND recordedAtMs >= :sinceMs ORDER BY recordedAtMs DESC")
    suspend fun getFinalProGamesSince(sinceMs: Long): List<HistoricalGameEntity>

    @Query("SELECT COUNT(*) FROM historical_games WHERE isFinal = 1")
    fun observeCachedFinalGamesCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFinalGamesIgnoreExisting(games: List<HistoricalGameEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFinalGameIgnoreExisting(game: HistoricalGameEntity)

    // --- Team Season Profiles ---
    @Query("SELECT * FROM team_season_profiles WHERE profileKey = :profileKey LIMIT 1")
    suspend fun getTeamProfile(profileKey: String): TeamSeasonProfileEntity?

    @Query("SELECT * FROM team_season_profiles WHERE sport = :sport")
    suspend fun getProfilesBySport(sport: String): List<TeamSeasonProfileEntity>

    @Query("SELECT COUNT(*) FROM team_season_profiles")
    fun observeTeamProfileCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTeamProfiles(profiles: List<TeamSeasonProfileEntity>)

    // --- Gemini Grounding Cache (6-Hour Pre-Game TTL) ---
    @Query("SELECT * FROM grounding_cache WHERE eventId = :eventId LIMIT 1")
    suspend fun getGroundingCache(eventId: String): GroundingCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGroundingCache(entry: GroundingCacheEntity)

    @Query("DELETE FROM grounding_cache WHERE cachedAtMs < :olderThanMs")
    suspend fun pruneExpiredGroundingCache(olderThanMs: Long)

    // --- Sync Metadata & API Calls Saved Telemetry ---
    @Query("SELECT * FROM sync_metadata WHERE syncKey = :syncKey LIMIT 1")
    suspend fun getSyncMetadata(syncKey: String): SyncMetadataEntity?

    @Query("SELECT * FROM sync_metadata")
    fun observeAllSyncMetadata(): Flow<List<SyncMetadataEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSyncMetadata(metadata: SyncMetadataEntity)

    @Query("DELETE FROM historical_games WHERE recordedAtMs < :olderThanMs AND seasonYear < :keepSeasonFrom")
    suspend fun clearExpiredArchiveGames(olderThanMs: Long, keepSeasonFrom: Int)

    // --- Pre-Game Prediction Snapshots (Leak-Free Lock) ---
    @Query("SELECT * FROM prediction_snapshots WHERE eventId = :eventId LIMIT 1")
    suspend fun getPredictionSnapshot(eventId: String): PredictionSnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun lockPredictionSnapshotIfAbsent(snapshot: PredictionSnapshotEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun updateGradedSnapshot(snapshot: PredictionSnapshotEntity)

    @Query("SELECT * FROM prediction_snapshots WHERE gradingStatus = 'PENDING' AND gameStartEpochMs <= :cutoffEpochMs ORDER BY gameStartEpochMs ASC")
    suspend fun getPendingSnapshotsReadyToGrade(cutoffEpochMs: Long): List<PredictionSnapshotEntity>

    @Query("SELECT * FROM prediction_snapshots WHERE gradingStatus = 'PENDING' AND gameStartEpochMs > :nowEpochMs ORDER BY gameStartEpochMs ASC LIMIT :limit")
    suspend fun getUpcomingPendingSnapshots(nowEpochMs: Long, limit: Int = 30): List<PredictionSnapshotEntity>

    @Query("SELECT * FROM prediction_snapshots ORDER BY lockedAtEpochMs DESC LIMIT :limit")
    fun observeRecentSnapshots(limit: Int = 60): Flow<List<PredictionSnapshotEntity>>

    // --- Legacy Local Parlay Ledger ---
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLedgerSlipIfAbsent(slip: ParlayLedgerEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun updateLedgerSlip(slip: ParlayLedgerEntity)

    @Query("SELECT * FROM parlay_ledger WHERE slipStatus = 'PENDING'")
    suspend fun getPendingLedgerSlips(): List<ParlayLedgerEntity>

    @Query("SELECT * FROM parlay_ledger ORDER BY createdAtMs DESC LIMIT 50")
    fun observeLedgerSlips(): Flow<List<ParlayLedgerEntity>>

    // --- Auto-Calibrated Model Weights ---
    @Query("SELECT * FROM model_weights WHERE sport = :sport LIMIT 1")
    suspend fun getModelWeights(sport: String): ModelWeightsEntity?

    @Query("SELECT * FROM model_weights")
    fun observeAllModelWeights(): Flow<List<ModelWeightsEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModelWeights(weights: ModelWeightsEntity)

    // --- Token Governor & Monthly Search Grounding Ledger ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTokenLedgerEntry(entry: TokenLedgerEntity)

    @Query("SELECT * FROM token_ledger WHERE yearMonth = :yearMonth ORDER BY timestampMs DESC")
    fun observeMonthlyTokenLedger(yearMonth: String): Flow<List<TokenLedgerEntity>>

    @Query("SELECT COALESCE(SUM(estimatedCostUsd), 0.0) FROM token_ledger WHERE yearMonth = :yearMonth")
    suspend fun getMonthlySpendUsd(yearMonth: String): Double

    @Query("SELECT COALESCE(SUM(estimatedCostUsd), 0.0) FROM token_ledger WHERE epochDay = :epochDay")
    suspend fun getDailySpendUsd(epochDay: Long): Double

    @Query("SELECT COUNT(*) FROM token_ledger WHERE yearMonth = :yearMonth AND usedSearchGrounding = 1")
    suspend fun getMonthlyGroundingCallCount(yearMonth: String): Int

    // =========================================================================
    // V7 SHADOW LEDGER (Deduplicated by legHash / slipHash)
    // =========================================================================
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertShadowLegIfAbsent(leg: ShadowLegEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertShadowLegsIfAbsent(legs: List<ShadowLegEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun updateShadowLeg(leg: ShadowLegEntity)

    @Query("SELECT * FROM shadow_legs WHERE settlementStatus = 'PENDING' ORDER BY commenceTimeMs ASC")
    suspend fun getPendingShadowLegs(): List<ShadowLegEntity>

    @Query("SELECT * FROM shadow_legs WHERE settlementStatus = 'PENDING' AND commenceTimeMs > :nowMs")
    suspend fun getUpcomingPendingShadowLegs(nowMs: Long): List<ShadowLegEntity>

    @Query("SELECT * FROM shadow_legs ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeShadowLegs(limit: Int = 200): Flow<List<ShadowLegEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertShadowSlipIfAbsent(slip: ShadowSlipEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun updateShadowSlip(slip: ShadowSlipEntity)

    @Query("SELECT * FROM shadow_slips WHERE settlementStatus = 'PENDING' ORDER BY createdAtMs DESC")
    suspend fun getPendingShadowSlips(): List<ShadowSlipEntity>

    @Query("SELECT * FROM shadow_slips ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeShadowSlips(limit: Int = 150): Flow<List<ShadowSlipEntity>>

    // =========================================================================
    // V7 REAL BANKROLL LEDGER (Explicit [ Lock Bet ($ Stake) ] Placements)
    // =========================================================================
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBankrollSlip(slip: BankrollSlipEntity)

    @Query("SELECT * FROM bankroll_slips WHERE slipId = :slipId LIMIT 1")
    suspend fun getBankrollSlipById(slipId: String): BankrollSlipEntity?

    @Query("SELECT * FROM bankroll_slips WHERE settlementStatus = 'PENDING' AND isStatCorrectionOverride = 0 ORDER BY createdAtMs DESC")
    suspend fun getPendingBankrollSlips(): List<BankrollSlipEntity>

    @Query("SELECT * FROM bankroll_slips ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeBankrollSlips(limit: Int = 150): Flow<List<BankrollSlipEntity>>

    @Query("DELETE FROM bankroll_slips WHERE slipId = :slipId")
    suspend fun deleteBankrollSlip(slipId: String)

    // =========================================================================
    // V7 PLATT CALIBRATION, MODIFIER WEIGHTS & PERMANENT COMPLETED SCORES CACHE
    // =========================================================================
    @Query("SELECT * FROM model_calibration WHERE calibrationKey = :calibrationKey LIMIT 1")
    suspend fun getModelCalibration(calibrationKey: String): ModelCalibrationEntity?

    @Query("SELECT * FROM model_calibration")
    suspend fun getAllModelCalibrations(): List<ModelCalibrationEntity>

    @Query("SELECT * FROM model_calibration ORDER BY gradedCount DESC")
    fun observeAllModelCalibrations(): Flow<List<ModelCalibrationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModelCalibration(calibration: ModelCalibrationEntity)

    @Query("SELECT * FROM global_modifier_weights WHERE id = 'GLOBAL' LIMIT 1")
    suspend fun getGlobalModifierWeights(): GlobalModifierWeightsEntity?

    @Query("SELECT * FROM global_modifier_weights WHERE id = 'GLOBAL' LIMIT 1")
    fun observeGlobalModifierWeights(): Flow<GlobalModifierWeightsEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGlobalModifierWeights(weights: GlobalModifierWeightsEntity)

    @Query("SELECT * FROM completed_scores_cache WHERE eventId = :eventId LIMIT 1")
    suspend fun getCompletedScoreCache(eventId: String): CompletedScoreCacheEntity?

    @Query("SELECT * FROM completed_scores_cache WHERE eventId IN (:eventIds)")
    suspend fun getCompletedScoresByIds(eventIds: List<String>): List<CompletedScoreCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCompletedScores(scores: List<CompletedScoreCacheEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCompletedScore(score: CompletedScoreCacheEntity)
}
