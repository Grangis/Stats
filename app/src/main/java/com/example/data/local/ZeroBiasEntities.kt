package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.model.LegSettlementStatus
import kotlinx.serialization.Serializable

@Entity(tableName = "historical_games")
data class HistoricalGameEntity(
    @PrimaryKey val eventId: String,
    val sport: String,
    val seasonYear: Int,
    val gameDateYmd: String,
    val homeAbbr: String,
    val awayAbbr: String,
    val homePts: Int,
    val awayPts: Int,
    val closingSpread: Float? = null,
    val closingTotal: Float? = null,
    val isIndoor: Boolean = true,
    val restDaysHome: Int = 2,
    val restDaysAway: Int = 2,
    val isFinal: Boolean = true,
    val summaryJson: String? = null,
    val recordedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "team_season_profiles")
data class TeamSeasonProfileEntity(
    @PrimaryKey val profileKey: String, // "${sport}_${teamAbbr}"
    val sport: String,
    val teamId: String,
    val teamAbbr: String,
    val teamName: String,
    val ewmaL3Scored: Float,
    val ewmaL5Scored: Float,
    val ewmaL10Scored: Float,
    val seasonPtsScored: Float,
    val priorSeasonPtsScored: Float,
    val ewmaL3Allowed: Float,
    val ewmaL5Allowed: Float,
    val ewmaL10Allowed: Float,
    val seasonPtsAllowed: Float,
    val priorSeasonPtsAllowed: Float,
    val oppAdjOffEff: Float,
    val oppAdjDefEff: Float,
    val homeCourtDelta: Float,
    val altitudeBonus: Float,
    val restPenaltyCurve: Float,
    val scoringSigma: Float,
    val h2hSummaryJson: String = "{}",
    val injuriesHash: String = "",
    val starterOutPenaltyPts: Float = 0f,
    val gamesSampled: Int = 0,
    val isTopHalfEfficiency: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "grounding_cache")
data class GroundingCacheEntity(
    @PrimaryKey val eventId: String,
    val situationalSummary: String,
    val sourcesJson: String,
    val injuriesHash: String,
    val cachedAtMs: Long
)

@Entity(tableName = "sync_metadata")
data class SyncMetadataEntity(
    @PrimaryKey val syncKey: String,
    val etag: String? = null,
    val lastModified: String? = null,
    val lastSyncedMs: Long = 0L,
    val bytesSavedEstimate: Long = 0L,
    val apiCallsSavedCount: Int = 0
)

@Serializable
data class NormalizedFeatureVector(
    val ewmaRecentDiff: Float = 0f,
    val seasonAdjEffDiff: Float = 0f,
    val homeAltitudeEdge: Float = 0f,
    val restDensityDiff: Float = 0f,
    val injuryImpactDiff: Float = 0f,
    val weatherCompression: Float = 0f
)

@Entity(tableName = "prediction_snapshots")
data class PredictionSnapshotEntity(
    @PrimaryKey val eventId: String,
    val sport: String,
    val matchup: String,
    val homeAbbr: String,
    val awayAbbr: String,
    val gameStartEpochMs: Long,
    val lockedAtEpochMs: Long,
    val featureVectorJson: String,
    val predHomePts: Float,
    val predAwayPts: Float,
    val syntheticSpread: Float,
    val syntheticTotal: Float,
    val marketSpreadAtLock: Float?,
    val marketTotalAtLock: Float?,
    val simHomeCoverProb: Float,
    val simOverProb: Float,
    val simHomeWinProb: Float,
    val gradingStatus: String = "PENDING",
    val actualHomePts: Int? = null,
    val actualAwayPts: Int? = null,
    val spreadOutcome: String? = null,
    val totalOutcome: String? = null,
    val mlOutcome: String? = null,
    val clvSpreadDelta: Float? = null,
    val brierScore: Float? = null
)

@Serializable
data class LedgerLegEntry(
    val eventId: String,
    val sport: String,
    val marketCategory: String,
    val selectionLabel: String,
    val lineValue: Float? = null,
    val pickSide: String
)

@Entity(tableName = "parlay_ledger")
data class ParlayLedgerEntity(
    @PrimaryKey val slipId: String,
    val title: String,
    val createdAtMs: Long,
    val eventIdsCsv: String,
    val legsJson: String,
    val stakePreset: String,
    val allocatedUnits: Float,
    val combinedMultiplier: Float,
    val slipStatus: String = "PENDING",
    val netProfit: Float = 0f
)

@Entity(tableName = "model_weights")
data class ModelWeightsEntity(
    @PrimaryKey val sport: String,
    val wEwmaRecent: Float = 1.0f,
    val wSeasonEff: Float = 1.0f,
    val wHomeAltitude: Float = 1.0f,
    val wRestFatigue: Float = 1.0f,
    val wInjury: Float = 1.0f,
    val wWeather: Float = 1.0f,
    val biasHomePts: Float = 0.0f,
    val biasTotalPts: Float = 0.0f,
    val sigmaScale: Float = 1.0f,
    val gradedCount: Int = 0,
    val spreadWins: Int = 0,
    val spreadLosses: Int = 0,
    val totalWins: Int = 0,
    val totalLosses: Int = 0,
    val rollingSpreadMae: Float = 0.0f,
    val rollingMarketSpreadMae: Float = 0.0f,
    val rollingBrierScore: Float = 0.25f,
    val bucket52Count: Int = 0,
    val bucket52Hits: Int = 0,
    val bucket56Count: Int = 0,
    val bucket56Hits: Int = 0,
    val bucket60Count: Int = 0,
    val bucket60Hits: Int = 0,
    val rollingClvPts: Float = 0.0f,
    val lastAutopsyNote: String = "",
    val lastAutopsyEpochDay: Long = 0L,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "token_ledger")
data class TokenLedgerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestampMs: Long = System.currentTimeMillis(),
    val yearMonth: String,
    val epochDay: Long,
    val modelName: String,
    val operationType: String,
    val driveMode: String,
    val promptTokens: Int,
    val candidateTokens: Int,
    val thoughtTokens: Int,
    val cachedTokens: Int,
    val usedSearchGrounding: Boolean,
    val estimatedCostUsd: Double
)

// ============================================================================
// V7 ARCHITECTURAL ENTITIES: DUAL LEDGER, 3-TIER SETTLEMENT & PLATT CALIBRATION
// ============================================================================

@Serializable
data class GradedSlipLeg(
    val legHash: String,
    val eventId: String,
    val sportBadge: String,
    val sportKey: String,
    val espnLeaguePath: String,
    val espnEventId: String,
    val matchup: String,
    val homeTeamFull: String = "",
    val awayTeamFull: String = "",
    val commenceTimeIso: String,
    val commenceTimeMs: Long,
    val sportDurationBufferMs: Long = 12_600_000L,
    val marketGroup: String, // MATCH_WINNER | SPREAD | TOTAL | TEAM_TOTAL | PLAYER_PROP
    val selectionSide: String, // HOME | AWAY | OVER | UNDER
    val participantName: String = "",
    val selectionLabel: String,
    val numericLine: Double? = null,
    val americanOdds: Int,
    val decimalOdds: Double,
    val bookmakerKey: String = "fanduel",
    val rawProb: Double,
    val calibratedProb: Double,
    val sharpConsensusProb: Double,
    val opposingBestBookName: String? = null,
    val opposingBestAmericanOdds: Int? = null,
    val settlementStatus: LegSettlementStatus = LegSettlementStatus.PENDING,
    val resolvedScoreSummary: String? = null,
    val resolutionTier: String? = null // TIER1_ESPN | TIER2_ODDS_API | TIER3_GEMINI_GROUNDED | STAT_OVERRIDE
)

@Entity(tableName = "shadow_legs")
data class ShadowLegEntity(
    @PrimaryKey val legHash: String,
    val eventId: String,
    val sportBadge: String,
    val sportKey: String,
    val espnLeaguePath: String,
    val espnEventId: String,
    val matchup: String,
    val homeTeamFull: String,
    val awayTeamFull: String,
    val commenceTimeIso: String,
    val commenceTimeMs: Long,
    val sportDurationBufferMs: Long,
    val marketGroup: String,
    val selectionSide: String,
    val participantName: String,
    val selectionLabel: String,
    val numericLine: Double?,
    val americanOdds: Int,
    val decimalOdds: Double,
    val bookmakerKey: String,
    val isLiveAtEntry: Boolean,
    val rawProb: Double,
    val calibratedProb: Double,
    val sharpConsensusProb: Double,
    val closingSharpProb: Double? = null,
    val clvDelta: Double? = null,
    val hadWeatherSignal: Boolean = false,
    val hadSlumpSignal: Boolean = false,
    val hadRestSignal: Boolean = false,
    val settlementStatus: String = "PENDING", // PENDING, WON, LOST, PUSH, VOID
    val resolvedScoreSummary: String? = null,
    val resolutionTier: String? = null,
    val isCalibrated: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val settledAtMs: Long? = null
)

@Entity(tableName = "shadow_slips")
data class ShadowSlipEntity(
    @PrimaryKey val slipHash: String,
    val cardTitle: String,
    val strategyTag: String,
    val legCount: Int,
    val legsJson: String,
    val originalDecimalOdds: Double,
    val effectiveDecimalOdds: Double,
    val modelProjectedHitPct: Double,
    val evPercent: Double,
    val expectedLogGrowth: Double,
    val virtualStakeUsd: Double = 10.0,
    val settlementStatus: String = "PENDING", // PENDING, WON, LOST, PUSH, VOID
    val virtualNetProfitUsd: Double = 0.0,
    val createdAtMs: Long = System.currentTimeMillis(),
    val settledAtMs: Long? = null
)

@Entity(tableName = "bankroll_slips")
data class BankrollSlipEntity(
    @PrimaryKey val slipId: String,
    val slipHash: String,
    val cardTitle: String,
    val strategyTag: String,
    val legCount: Int,
    val legsJson: String,
    val stakeUsd: Double,
    val profitBoostPct: Int = 0,
    val originalDecimalOdds: Double,
    val effectiveDecimalOdds: Double,
    val grossPayoutUsd: Double,
    val netProfitUsd: Double = 0.0,
    val modelProjectedHitPct: Double,
    val evPercent: Double,
    val expectedLogGrowth: Double = 0.0,
    val bookmakerSummary: String = "FanDuel",
    val settlementStatus: String = "PENDING", // PENDING, WON, LOST, PUSH, VOID
    val isStatCorrectionOverride: Boolean = false,
    val firestoreMirrorId: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val settledAtMs: Long? = null
)

@Entity(tableName = "model_calibration")
data class ModelCalibrationEntity(
    @PrimaryKey val calibrationKey: String, // "${sportKey}_${marketGroup}_${PRE|LIVE}"
    val alpha: Double = 1.0,
    val beta: Double = 0.0,
    val gradedCount: Int = 0,
    val winsCount: Int = 0,
    val brierSum: Double = 0.0,
    val clvSum: Double = 0.0,
    val clvSampleCount: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val meanBrierScore: Double
        get() = if (gradedCount > 0) brierSum / gradedCount.toDouble() else 0.25

    val meanClvPct: Double
        get() = if (clvSampleCount > 0) (clvSum / clvSampleCount.toDouble()) * 100.0 else 0.0
}

@Entity(tableName = "global_modifier_weights")
data class GlobalModifierWeightsEntity(
    @PrimaryKey val id: String = "GLOBAL",
    val weatherWeight: Double = 1.0,
    val slumpWeight: Double = 1.0,
    val restWeight: Double = 1.0,
    val updatesCount: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(tableName = "completed_scores_cache")
data class CompletedScoreCacheEntity(
    @PrimaryKey val eventId: String,
    val sportKey: String,
    val homeTeam: String,
    val awayTeam: String,
    val homeScore: Double,
    val awayScore: Double,
    val totalGamesOrPoints: Double? = null,
    val isWalkoverOrVoid: Boolean = false,
    val sourceTier: String,
    val rawSummary: String,
    val cachedAtMs: Long = System.currentTimeMillis()
)
