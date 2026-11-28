package com.example.data

import android.content.Context
import android.util.Log
import com.example.data.local.BankrollSlipEntity
import com.example.data.local.CompletedScoreCacheEntity
import com.example.data.local.GradedSlipLeg
import com.example.data.local.ShadowLegEntity
import com.example.data.local.ShadowSlipEntity
import com.example.data.local.ZeroBiasDao
import com.example.data.local.ZeroBiasDatabase
import com.example.domain.LiveHedgeCalculator
import com.example.domain.PlattCalibrationEngine
import com.example.model.AiDriveMode
import com.example.model.ComboLeg
import com.example.model.GameState
import com.example.model.LegSettlementStatus
import com.example.model.LiveGameEvent
import com.example.model.MarketGroup
import com.example.model.RecommendedComboCard
import com.example.model.SportLeague
import com.example.util.LenientJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

data class AutoSettlementSummary(
    val newlySettledShadowLegs: Int = 0,
    val newlySettledBankrollSlips: Int = 0,
    val newlySettledShadowSlips: Int = 0,
    val tier1ResolvedCount: Int = 0,
    val tier2ResolvedCount: Int = 0,
    val tier3ResolvedCount: Int = 0
)

/**
 * V7 Event-Driven 3-Tier Auto-Settlement & Dual Ledger Engine.
 *
 * Triggered automatically on:
 * (a) App initialization
 * (b) App foreground resume (`Lifecycle.Event.ON_RESUME`)
 * (c) Opening the Performance tab
 * (d) 10-minute background poll whenever `hasPendingLegsReadyForPoll(nowMs)` is true
 */
class AutoSettlementService(
    context: Context,
    private val dao: ZeroBiasDao = ZeroBiasDatabase.getInstance(context).zeroBiasDao(),
    private val settingsDataStore: SettingsDataStore = SettingsDataStore(context),
    private val fanDuelClient: FanDuelOddsClient = FanDuelOddsClient(context),
    private val aiEngine: ZeroBiasAiEngine = ZeroBiasAiEngine(dao = dao, fanDuelClient = fanDuelClient),
    private val comboHistoryRepository: ComboHistoryRepository? = runCatching { ComboHistoryRepository(context) }.getOrNull(),
    private val httpClient: OkHttpClient = HttpCacheFactory.getClient(context)
) {

    internal data class ParsedEspnEventOutcome(
        val espnEventId: String,
        val homeName: String,
        val awayName: String,
        val homeAbbr: String,
        val awayAbbr: String,
        val isCompleted: Boolean,
        val isWalkoverOrVoid: Boolean,
        val homeMainScore: Double,
        val awayMainScore: Double,
        val homeTennisGamesSum: Double?,
        val awayTennisGamesSum: Double?,
        val homeSetsWon: Int,
        val awaySetsWon: Int,
        val statusText: String
    )

    companion object {
        private const val TAG = "AutoSettlementService"
        private const val TIER2_ELIGIBLE_BUFFER_MS = 12_600_000L // 3.5 hours past commenceTime
        private const val TIER3_ELIGIBLE_BUFFER_MS = 14_400_000L // 4.0 hours past commenceTime
        private val YMD_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.US)
        private val DENVER_ZONE: ZoneId = ZoneId.of("America/Denver")

        fun decodeGradedLegsStatic(json: String): List<GradedSlipLeg> {
            if (json.isBlank()) return emptyList()
            return runCatching { LenientJson.decodeFromString<List<GradedSlipLeg>>(json) }
                .getOrDefault(emptyList())
        }

        fun cardSlipHash(card: RecommendedComboCard): String =
            card.legs.map { it.computedLegHash() }.sorted().joinToString("||")
    }

    private val settlementMutex = Mutex()

    /**
     * Checks whether at least one pending ShadowLeg or BankrollSlip leg has passed
     * `commenceTimeMs + sportDurationBufferMs` (`2.5h` Tennis/NCAAB/NHL; `3.5h` NBA/NFL/NCAAF/MLB).
     */
    suspend fun hasPendingLegsReadyForPoll(nowMs: Long = System.currentTimeMillis()): Boolean =
        withContext(Dispatchers.IO) {
            val pendingShadow = dao.getPendingShadowLegs()
            if (pendingShadow.any { nowMs > it.commenceTimeMs + it.sportDurationBufferMs }) {
                return@withContext true
            }
            val pendingBankroll = dao.getPendingBankrollSlips()
            for (slip in pendingBankroll) {
                val legs = decodeGradedLegs(slip.legsJson)
                if (legs.any { it.settlementStatus == LegSettlementStatus.PENDING && nowMs > it.commenceTimeMs + it.sportDurationBufferMs }) {
                    return@withContext true
                }
            }
            false
        }

    /**
     * Automatically logs every unique recommended leg (`legHash` primary key with `IGNORE`) and
     * recommended parlay (`slipHash` primary key with `IGNORE`) into `ShadowLedger` so repeated
     * slate refreshes never create duplicate calibration records, while also capturing pre-kickoff
     * Closing Line Value (`clvDelta = p_sharp_close - p_implied_at_bet`) on existing pending legs.
     */
    suspend fun recordRecommendationsToShadowLedger(
        cards: List<RecommendedComboCard>,
        eventsById: Map<String, LiveGameEvent>
    ) = withContext(Dispatchers.IO) {
        if (cards.isEmpty()) return@withContext
        val nowMs = System.currentTimeMillis()

        // 1. Insert unique ShadowLegs (deduplicated by legHash)
        val allShadowLegs = cards.flatMap { it.legs }
            .distinctBy { it.computedLegHash() }
            .map { leg -> toShadowLegEntity(leg, eventsById[leg.eventId], nowMs) }

        if (allShadowLegs.isNotEmpty()) {
            dao.insertShadowLegsIfAbsent(allShadowLegs)
        }

        // 2. Refresh pre-kickoff Closing Sharp Probability (CLV) on upcoming pending ShadowLegs
        val upcomingPending = dao.getUpcomingPendingShadowLegs(nowMs)
        for (pending in upcomingPending) {
            val liveEv = eventsById[pending.eventId] ?: continue
            if (liveEv.state != GameState.PRE) continue
            val mGroup = runCatching { MarketGroup.valueOf(pending.marketGroup) }.getOrNull() ?: continue
            val latestSharp = when (mGroup) {
                MarketGroup.MATCH_WINNER -> {
                    val hSharp = liveEv.sharpHomeWinProb ?: continue
                    if (pending.selectionSide == "HOME") hSharp else (1.0 - hSharp)
                }
                MarketGroup.SPREAD -> {
                    val hCover = liveEv.sharpHomeCoverProb ?: continue
                    if (pending.selectionSide == "HOME") hCover else (1.0 - hCover)
                }
                MarketGroup.TOTAL -> {
                    val overSharp = liveEv.sharpOverProb ?: continue
                    if (pending.selectionSide == "OVER") overSharp else (1.0 - overSharp)
                }
                else -> continue
            }
            val clv = PlattCalibrationEngine.computeClvDelta(
                sharpCloseProb = latestSharp,
                americanOddsAtBet = pending.americanOdds
            )
            dao.updateShadowLeg(
                pending.copy(
                    closingSharpProb = latestSharp,
                    clvDelta = clv
                )
            )
        }

        // 3. Insert unique ShadowSlips (deduplicated by sorted legHash signature)
        for (card in cards) {
            if (card.legs.isEmpty()) continue
            val gradedLegs = card.legs.map { toGradedSlipLeg(it, eventsById[it.eventId], nowMs) }
            val slipHash = buildCanonicalSlipHash(gradedLegs)
            dao.insertShadowSlipIfAbsent(
                ShadowSlipEntity(
                    slipHash = slipHash,
                    cardTitle = card.title,
                    strategyTag = card.strategyTag,
                    legCount = gradedLegs.size,
                    legsJson = LenientJson.encodeToString(gradedLegs),
                    originalDecimalOdds = card.combinedMultiplier,
                    effectiveDecimalOdds = card.combinedMultiplier,
                    modelProjectedHitPct = card.modelProjectedHitPct,
                    evPercent = card.evPercent,
                    expectedLogGrowth = card.expectedLogGrowth,
                    virtualStakeUsd = (card.recommendedStakeUsd ?: 10).toDouble(),
                    settlementStatus = LegSettlementStatus.PENDING.name,
                    virtualNetProfitUsd = 0.0,
                    createdAtMs = nowMs
                )
            )
        }
    }

    /**
     * One-tap `[ Lock Bet ($ Stake) ]` action: records an explicit real-money slip in `BankrollLedger`
     * (supporting optional `profitBoostPct`) and mirrors 2–4 leg slips to Firestore when signed in.
     */
    suspend fun lockBetToBankrollLedger(
        card: RecommendedComboCard,
        stakeUsd: Double,
        profitBoostPct: Int,
        eventsById: Map<String, LiveGameEvent>
    ): BankrollSlipEntity = withContext(Dispatchers.IO) {
        val nowMs = System.currentTimeMillis()
        val gradedLegs = card.legs.map { toGradedSlipLeg(it, eventsById[it.eventId], nowMs) }
        val slipHash = buildCanonicalSlipHash(gradedLegs)
        val repriced = LiveHedgeCalculator.repriceSlipWithPushVoid(
            legs = gradedLegs,
            stakeUsd = stakeUsd,
            profitBoostPct = profitBoostPct
        )
        val currentUid = runCatching {
            com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid
        }.getOrNull()
        val repo = comboHistoryRepository
        val firestoreId = if (card.legs.size in 2..4 && !currentUid.isNullOrBlank() && repo != null) {
            runCatching {
                val boostedCard = card.copy(
                    combinedMultiplier = repriced.effectiveDecimalMultiplier,
                    recommendedStakeUsd = stakeUsd.toInt().coerceAtLeast(1)
                )
                repo.saveRecommendation(
                    userId = currentUid,
                    card = boostedCard,
                    engineMode = com.example.model.EngineMode.MIXED_SGC_CROSS,
                    allocatedUnits = stakeUsd.toInt().coerceAtLeast(1)
                ).getOrNull()
            }.getOrNull()
        } else {
            null
        }

        val booksSummary = card.legs.mapNotNull { it.bestAltBookName ?: "FanDuel" }
            .distinct()
            .joinToString(" / ")
            .ifBlank { "FanDuel" }

        val entity = BankrollSlipEntity(
            slipId = "bet_${UUID.randomUUID().toString().take(8)}_$nowMs",
            slipHash = slipHash,
            cardTitle = card.title,
            strategyTag = card.strategyTag,
            legCount = gradedLegs.size,
            legsJson = LenientJson.encodeToString(gradedLegs),
            stakeUsd = stakeUsd,
            profitBoostPct = profitBoostPct,
            originalDecimalOdds = card.combinedMultiplier,
            effectiveDecimalOdds = repriced.effectiveDecimalMultiplier,
            grossPayoutUsd = repriced.grossPayoutUsd,
            netProfitUsd = 0.0,
            modelProjectedHitPct = card.modelProjectedHitPct,
            evPercent = card.evPercent,
            expectedLogGrowth = card.expectedLogGrowth,
            bookmakerSummary = booksSummary,
            settlementStatus = LegSettlementStatus.PENDING.name,
            isStatCorrectionOverride = false,
            firestoreMirrorId = firestoreId,
            createdAtMs = nowMs
        )
        dao.upsertBankrollSlip(entity)
        entity
    }

    /**
     * Tucked-away `⋯ Stat Correction Override` handler for manual dispute/stat-correction edge cases.
     */
    suspend fun applyStatCorrectionOverride(
        slipId: String,
        overrideStatus: LegSettlementStatus
    ) = withContext(Dispatchers.IO) {
        val existing = dao.getBankrollSlipById(slipId) ?: return@withContext
        val nowMs = System.currentTimeMillis()
        val legs = decodeGradedLegs(existing.legsJson).map { leg ->
            leg.copy(
                settlementStatus = overrideStatus,
                resolutionTier = "STAT_OVERRIDE"
            )
        }
        val netProfit = when (overrideStatus) {
            LegSettlementStatus.WON -> existing.grossPayoutUsd - existing.stakeUsd
            LegSettlementStatus.LOST -> -existing.stakeUsd
            LegSettlementStatus.PUSH, LegSettlementStatus.VOID -> 0.0
            LegSettlementStatus.PENDING -> 0.0
        }
        dao.upsertBankrollSlip(
            existing.copy(
                legsJson = LenientJson.encodeToString(legs),
                netProfitUsd = netProfit,
                settlementStatus = overrideStatus.name,
                isStatCorrectionOverride = overrideStatus != LegSettlementStatus.PENDING,
                settledAtMs = if (overrideStatus == LegSettlementStatus.PENDING) null else nowMs
            )
        )
    }

    /**
     * Executes the complete 3-Tier Event-Driven Settlement sweep across `ShadowLedger`,
     * `BankrollLedger`, and any pending Firestore `ComboHistoryRecord`s.
     */
    suspend fun runEventDrivenSettlement(
        triggerReason: String = "EVENT_TRIGGER"
    ): AutoSettlementSummary = withContext(Dispatchers.IO) {
        settlementMutex.withLock {
            try {
                executeSettlementInternal(triggerReason)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "AutoSettlement sweep ($triggerReason) encountered recoverable error: ${e.message}")
                AutoSettlementSummary()
            }
        }
    }

    private suspend fun executeSettlementInternal(triggerReason: String): AutoSettlementSummary {
        val nowMs = System.currentTimeMillis()
        val settings = runCatching { settingsDataStore.settingsFlow.first() }.getOrNull()
        val overrideOddsKey = settings?.oddsApiKeyOverride.orEmpty()
        val driveMode = settings?.aiDriveMode ?: AiDriveMode.AUTOPILOT

        val pendingShadowLegs = dao.getPendingShadowLegs()
        val pendingBankrollSlips = dao.getPendingBankrollSlips()
        val pendingShadowSlips = dao.getPendingShadowSlips()

        // Collect all unique GradedSlipLeg descriptors needing resolution
        val legsByHash = LinkedHashMap<String, GradedSlipLeg>()
        for (sLeg in pendingShadowLegs) {
            // Only query network for legs that could plausibly have started (>= commenceTime - 15m)
            if (nowMs >= sLeg.commenceTimeMs - 15L * 60_000L) {
                legsByHash[sLeg.legHash] = shadowEntityToGradedLeg(sLeg)
            }
        }
        for (bSlip in pendingBankrollSlips) {
            for (leg in decodeGradedLegs(bSlip.legsJson)) {
                if (leg.settlementStatus == LegSettlementStatus.PENDING &&
                    nowMs >= leg.commenceTimeMs - 15L * 60_000L
                ) {
                    legsByHash.putIfAbsent(leg.legHash, leg)
                }
            }
        }
        for (sSlip in pendingShadowSlips) {
            for (leg in decodeGradedLegs(sSlip.legsJson)) {
                if (leg.settlementStatus == LegSettlementStatus.PENDING &&
                    nowMs >= leg.commenceTimeMs - 15L * 60_000L
                ) {
                    legsByHash.putIfAbsent(leg.legHash, leg)
                }
            }
        }

        if (legsByHash.isEmpty()) {
            return AutoSettlementSummary()
        }

        val resolvedLegs = HashMap<String, GradedSlipLeg>()
        var tier1Count = 0
        var tier2Count = 0
        var tier3Count = 0

        // Check permanent Room CompletedScoreCacheEntity first (0 network calls!)
        val distinctEventIds = legsByHash.values.map { it.eventId }.distinct()
        val cachedCompletedByEvent = dao.getCompletedScoresByIds(distinctEventIds).associateBy { it.eventId }

        for ((hash, leg) in legsByHash) {
            val cached = cachedCompletedByEvent[leg.eventId] ?: continue
            if (leg.marketGroup == MarketGroup.PLAYER_PROP.name) continue
            gradeLegFromScoreRecord(
                leg = leg,
                homeScore = cached.homeScore,
                awayScore = cached.awayScore,
                totalOverride = cached.totalGamesOrPoints,
                isWalkoverOrVoid = cached.isWalkoverOrVoid,
                tierLabel = cached.sourceTier,
                summaryText = cached.rawSummary
            )?.let { graded ->
                resolvedLegs[hash] = graded
            }
        }

        // ====================================================================
        // TIER 1 (0 Credits — Primary): ESPN Exact-Date Scoreboard + Summary
        // ====================================================================
        val unresolvedAfterCache = legsByHash.filterKeys { it !in resolvedLegs }
        if (unresolvedAfterCache.isNotEmpty()) {
            val scoreboardQueries = LinkedHashSet<Pair<SportLeague, String>>()
            for (leg in unresolvedAfterCache.values) {
                val league = resolveSportLeague(leg) ?: continue
                for (ymd in candidateScoreboardDatesYmd(leg.commenceTimeIso, leg.commenceTimeMs)) {
                    scoreboardQueries += league to ymd
                }
            }

            val espnOutcomesByLeague = HashMap<SportLeague, MutableList<ParsedEspnEventOutcome>>()
            for ((league, ymd) in scoreboardQueries) {
                val url = league.scoreboardUrl(dateYmdOrRange = ymd)
                val body = runCatching { HttpCacheFactory.executeGzipGet(httpClient, url).bodyText }.getOrNull()
                if (!body.isNullOrBlank()) {
                    val parsed = parseEspnScoreboardForSettlement(body, league)
                    espnOutcomesByLeague.getOrPut(league) { mutableListOf() }.addAll(parsed)
                }
            }

            // Cache `/summary` JSON per espnEventId when PLAYER_PROP or TEAM_TOTAL needs boxscore
            val summaryJsonCache = HashMap<String, JSONObject>()

            for ((hash, leg) in unresolvedAfterCache) {
                val league = resolveSportLeague(leg) ?: continue
                val candidates = espnOutcomesByLeague[league].orEmpty()
                val matchedOutcome = candidates.firstOrNull { it.espnEventId == leg.espnEventId || it.espnEventId == leg.eventId }
                    ?: candidates.firstOrNull {
                        FanDuelOddsClient.teamsMatchStatic(leg.homeTeamFull, leg.awayTeamFull, it.homeName, it.awayName)
                    }

                if (matchedOutcome == null || !matchedOutcome.isCompleted) continue

                if (leg.marketGroup == MarketGroup.PLAYER_PROP.name) {
                    val summaryObj = summaryJsonCache.getOrPut(matchedOutcome.espnEventId) {
                        val sUrl = league.summaryUrl(matchedOutcome.espnEventId)
                        val sBody = runCatching { HttpCacheFactory.executeGzipGet(httpClient, sUrl).bodyText }.getOrNull()
                        if (!sBody.isNullOrBlank()) runCatching { JSONObject(sBody) }.getOrDefault(JSONObject()) else JSONObject()
                    }
                    gradePlayerPropFromEspnSummary(leg, summaryObj, matchedOutcome)?.let { graded ->
                        resolvedLegs[hash] = graded
                        tier1Count++
                    }
                } else {
                    val isTennis = league == SportLeague.TENNIS_ATP || league == SportLeague.TENNIS_WTA
                    val hVal = if (isTennis && leg.marketGroup != MarketGroup.MATCH_WINNER.name) {
                        matchedOutcome.homeTennisGamesSum
                    } else {
                        matchedOutcome.homeMainScore
                    }
                    val aVal = if (isTennis && leg.marketGroup != MarketGroup.MATCH_WINNER.name) {
                        matchedOutcome.awayTennisGamesSum
                    } else {
                        matchedOutcome.awayMainScore
                    }
                    if (hVal != null && aVal != null) {
                        val totalVal = hVal + aVal
                        // Permanently cache completed score
                        if (leg.marketGroup != MarketGroup.TEAM_TOTAL.name) {
                            dao.upsertCompletedScore(
                                CompletedScoreCacheEntity(
                                    eventId = leg.eventId,
                                    sportKey = leg.sportKey.ifBlank { league.defaultOddsSportKey },
                                    homeTeam = matchedOutcome.homeName,
                                    awayTeam = matchedOutcome.awayName,
                                    homeScore = if (isTennis) (matchedOutcome.homeTennisGamesSum ?: hVal) else hVal,
                                    awayScore = if (isTennis) (matchedOutcome.awayTennisGamesSum ?: aVal) else aVal,
                                    totalGamesOrPoints = if (isTennis) {
                                        val gH = matchedOutcome.homeTennisGamesSum
                                        val gA = matchedOutcome.awayTennisGamesSum
                                        if (gH != null && gA != null) gH + gA else null
                                    } else totalVal,
                                    isWalkoverOrVoid = matchedOutcome.isWalkoverOrVoid,
                                    sourceTier = "TIER1_ESPN",
                                    rawSummary = "${matchedOutcome.awayAbbr} ${aVal.toInt()} - ${matchedOutcome.homeAbbr} ${hVal.toInt()} (${matchedOutcome.statusText})"
                                )
                            )
                        }
                        gradeLegFromScoreRecord(
                            leg = leg,
                            homeScore = hVal,
                            awayScore = aVal,
                            totalOverride = totalVal,
                            isWalkoverOrVoid = matchedOutcome.isWalkoverOrVoid,
                            tierLabel = "TIER1_ESPN",
                            summaryText = "${matchedOutcome.awayName} ${aVal.toInt()} - ${matchedOutcome.homeName} ${hVal.toInt()}"
                        )?.let { graded ->
                            resolvedLegs[hash] = graded
                            tier1Count++
                        }
                    }
                }
            }
        }

        // ====================================================================
        // TIER 2 (2 Credits/Sport Batch — Quota-Safe Fallback): > 3.5h Unresolved
        // ====================================================================
        val tier2Candidates = legsByHash.filterKeys { it !in resolvedLegs }
            .values
            .filter { leg ->
                nowMs > leg.commenceTimeMs + TIER2_ELIGIBLE_BUFFER_MS &&
                    leg.marketGroup != MarketGroup.PLAYER_PROP.name &&
                    cachedCompletedByEvent[leg.eventId] == null
            }

        if (tier2Candidates.isNotEmpty() && FanDuelOddsClient.isConfigured(overrideOddsKey)) {
            val bySportKey = tier2Candidates.groupBy { leg ->
                leg.sportKey.ifBlank { resolveSportLeague(leg)?.defaultOddsSportKey.orEmpty() }
            }.filterKeys { it.isNotBlank() }

            for ((sportKey, groupLegs) in bySportKey) {
                val batchRes = fanDuelClient.fetchCompletedScoresBatch(
                    sportKey = sportKey,
                    oddsApiEventIds = groupLegs.map { it.eventId },
                    overrideApiKey = overrideOddsKey
                )
                if (batchRes.xRequestsRemaining != null || batchRes.xRequestsLastCost != null || batchRes.xRequestsUsed != null) {
                    settingsDataStore.recordOddsApiQuotaHeaders(
                        remaining = batchRes.xRequestsRemaining,
                        lastCost = batchRes.xRequestsLastCost,
                        used = batchRes.xRequestsUsed
                    )
                }

                for (leg in groupLegs) {
                    val scoreMatch = batchRes.scores.firstOrNull { s ->
                        s.oddsEventId == leg.eventId ||
                            FanDuelOddsClient.teamsMatchStatic(leg.homeTeamFull, leg.awayTeamFull, s.homeTeam, s.awayTeam)
                    } ?: continue

                    val swapped = !FanDuelOddsClient.teamsMatchStatic(
                        leg.homeTeamFull,
                        leg.awayTeamFull,
                        scoreMatch.homeTeam,
                        scoreMatch.awayTeam
                    )
                    val hScore = if (swapped) scoreMatch.awayScore else scoreMatch.homeScore
                    val aScore = if (swapped) scoreMatch.homeScore else scoreMatch.awayScore

                    // Permanently cache so this eventId is NEVER queried again
                    dao.upsertCompletedScore(
                        CompletedScoreCacheEntity(
                            eventId = leg.eventId,
                            sportKey = sportKey,
                            homeTeam = leg.homeTeamFull.ifBlank { scoreMatch.homeTeam },
                            awayTeam = leg.awayTeamFull.ifBlank { scoreMatch.awayTeam },
                            homeScore = hScore,
                            awayScore = aScore,
                            totalGamesOrPoints = hScore + aScore,
                            isWalkoverOrVoid = false,
                            sourceTier = "TIER2_ODDS_API",
                            rawSummary = "${scoreMatch.awayTeam} ${aScore.toInt()} - ${scoreMatch.homeTeam} ${hScore.toInt()}"
                        )
                    )

                    val isTennis = sportKey.startsWith("tennis_")
                    // Note: Odds API Tennis scores often report sets won (2-0) rather than game totals;
                    // only settle Tennis TOTAL/SPREAD in Tier 2 if totalGamesOrPoints >= 10, else let Tier 3 resolve exact set games!
                    val canGradeInTier2 = !isTennis ||
                        leg.marketGroup == MarketGroup.MATCH_WINNER.name ||
                        (hScore + aScore) >= 10.0
                    if (canGradeInTier2) {
                        gradeLegFromScoreRecord(
                            leg = leg,
                            homeScore = hScore,
                            awayScore = aScore,
                            totalOverride = hScore + aScore,
                            isWalkoverOrVoid = false,
                            tierLabel = "TIER2_ODDS_API",
                            summaryText = "${scoreMatch.awayTeam} ${aScore.toInt()} - ${scoreMatch.homeTeam} ${hScore.toInt()}"
                        )?.let { graded ->
                            resolvedLegs[leg.legHash] = graded
                            tier2Count++
                        }
                    }
                }
            }
        }

        // ====================================================================
        // TIER 3 (Grounded Flash JSON Resolver): > 4.0h Granular Set/Prop Fallback
        // ====================================================================
        val tier3Candidates = legsByHash.filterKeys { it !in resolvedLegs }
            .values
            .filter { leg -> nowMs > leg.commenceTimeMs + TIER3_ELIGIBLE_BUFFER_MS }

        if (tier3Candidates.isNotEmpty()) {
            val queries = tier3Candidates.map { leg ->
                UnsettledMatchQuery(
                    legHash = leg.legHash,
                    eventId = leg.eventId,
                    sportBadge = leg.sportBadge,
                    matchup = leg.matchup,
                    homeTeamFull = leg.homeTeamFull,
                    awayTeamFull = leg.awayTeamFull,
                    commenceTimeIso = leg.commenceTimeIso,
                    marketGroup = leg.marketGroup,
                    selectionLabel = leg.selectionLabel,
                    participantName = leg.participantName
                )
            }
            val groundedResults = aiEngine.resolveUnsettledMatchesGroundedJson(queries, driveMode)
            val byHash = groundedResults.associateBy { it.legHash }

            for (leg in tier3Candidates) {
                val res = byHash[leg.legHash] ?: continue
                if (!res.isCompleted) continue

                if (leg.marketGroup == MarketGroup.PLAYER_PROP.name) {
                    if (res.isWalkoverOrVoid) {
                        resolvedLegs[leg.legHash] = leg.copy(
                            settlementStatus = LegSettlementStatus.VOID,
                            resolvedScoreSummary = res.summaryNote,
                            resolutionTier = "TIER3_GEMINI_GROUNDED"
                        )
                        tier3Count++
                    } else if (res.playerStatValue != null && leg.numericLine != null) {
                        val st = gradeOverUnderValue(res.playerStatValue, leg.numericLine, leg.selectionSide)
                        resolvedLegs[leg.legHash] = leg.copy(
                            settlementStatus = st,
                            resolvedScoreSummary = res.summaryNote,
                            resolutionTier = "TIER3_GEMINI_GROUNDED"
                        )
                        tier3Count++
                    }
                } else if (res.homeScore != null && res.awayScore != null) {
                    dao.upsertCompletedScore(
                        CompletedScoreCacheEntity(
                            eventId = leg.eventId,
                            sportKey = leg.sportKey,
                            homeTeam = leg.homeTeamFull,
                            awayTeam = leg.awayTeamFull,
                            homeScore = res.homeScore,
                            awayScore = res.awayScore,
                            totalGamesOrPoints = res.totalGamesOrPoints ?: (res.homeScore + res.awayScore),
                            isWalkoverOrVoid = res.isWalkoverOrVoid,
                            sourceTier = "TIER3_GEMINI_GROUNDED",
                            rawSummary = res.summaryNote
                        )
                    )
                    gradeLegFromScoreRecord(
                        leg = leg,
                        homeScore = res.homeScore,
                        awayScore = res.awayScore,
                        totalOverride = res.totalGamesOrPoints ?: (res.homeScore + res.awayScore),
                        isWalkoverOrVoid = res.isWalkoverOrVoid,
                        tierLabel = "TIER3_GEMINI_GROUNDED",
                        summaryText = res.summaryNote
                    )?.let { graded ->
                        resolvedLegs[leg.legHash] = graded
                        tier3Count++
                    }
                }
            }
        }

        if (resolvedLegs.isEmpty()) {
            return AutoSettlementSummary()
        }

        // ====================================================================
        // PERSIST SETTLED SHADOW LEGS + IDEMPOTENT ONLINE PLATT / CLV LEARNING
        // ====================================================================
        var settledShadowLegCount = 0
        var globalMods = dao.getGlobalModifierWeights()

        for (sLeg in pendingShadowLegs) {
            val graded = resolvedLegs[sLeg.legHash] ?: continue
            val finalStatus = graded.settlementStatus
            if (finalStatus == LegSettlementStatus.PENDING) continue

            var calibratedFlag = sLeg.isCalibrated
            if (!calibratedFlag && (finalStatus == LegSettlementStatus.WON || finalStatus == LegSettlementStatus.LOST)) {
                val mGroup = runCatching { MarketGroup.valueOf(sLeg.marketGroup) }
                    .getOrDefault(MarketGroup.MATCH_WINNER)
                val calKey = PlattCalibrationEngine.buildCalibrationKey(
                    sportKey = sLeg.sportKey.ifBlank { sLeg.sportBadge.lowercase() },
                    marketGroup = mGroup,
                    isLive = sLeg.isLiveAtEntry
                )
                val y = if (finalStatus == LegSettlementStatus.WON) 1.0 else 0.0
                val existingCal = dao.getModelCalibration(calKey)
                val updatedCal = PlattCalibrationEngine.updateCalibrationOnline(
                    existing = existingCal,
                    calibrationKey = calKey,
                    rawProb = sLeg.rawProb,
                    outcomeBinary = y,
                    clvDelta = sLeg.clvDelta,
                    nowMs = nowMs
                )
                dao.upsertModelCalibration(updatedCal)

                val pCalAtSettle = PlattCalibrationEngine.calibrateProbability(sLeg.rawProb, existingCal)
                val outcomeErr = y - pCalAtSettle
                globalMods = PlattCalibrationEngine.updateGlobalModifierWeights(
                    existing = globalMods,
                    outcomeError = outcomeErr,
                    clvDelta = sLeg.clvDelta,
                    hadWeatherSignal = sLeg.hadWeatherSignal,
                    hadSlumpSignal = sLeg.hadSlumpSignal,
                    hadRestSignal = sLeg.hadRestSignal,
                    nowMs = nowMs
                )
                calibratedFlag = true
            }

            dao.updateShadowLeg(
                sLeg.copy(
                    settlementStatus = finalStatus.name,
                    resolvedScoreSummary = graded.resolvedScoreSummary,
                    resolutionTier = graded.resolutionTier,
                    isCalibrated = calibratedFlag,
                    settledAtMs = nowMs
                )
            )
            settledShadowLegCount++
        }
        if (globalMods != null) {
            dao.upsertGlobalModifierWeights(globalMods)
        }

        // ====================================================================
        // REPRICE & SETTLE SHADOW SLIPS AND REAL BANKROLL SLIPS (PUSH/VOID = 1.00x)
        // ====================================================================
        var settledShadowSlipsCount = 0
        for (sSlip in pendingShadowSlips) {
            val currentLegs = decodeGradedLegs(sSlip.legsJson)
            var anyLegChanged = false
            val updatedLegs = currentLegs.map { leg ->
                val resolved = resolvedLegs[leg.legHash]
                if (resolved != null && resolved.settlementStatus != leg.settlementStatus) {
                    anyLegChanged = true
                    leg.copy(
                        settlementStatus = resolved.settlementStatus,
                        resolvedScoreSummary = resolved.resolvedScoreSummary,
                        resolutionTier = resolved.resolutionTier
                    )
                } else {
                    leg
                }
            }
            if (anyLegChanged) {
                val repriced = LiveHedgeCalculator.repriceSlipWithPushVoid(
                    legs = updatedLegs,
                    stakeUsd = sSlip.virtualStakeUsd,
                    profitBoostPct = 0
                )
                val isFinal = repriced.overallStatus != LegSettlementStatus.PENDING
                dao.updateShadowSlip(
                    sSlip.copy(
                        legsJson = LenientJson.encodeToString(updatedLegs),
                        effectiveDecimalOdds = repriced.effectiveDecimalMultiplier,
                        settlementStatus = repriced.overallStatus.name,
                        virtualNetProfitUsd = if (isFinal) repriced.netProfitUsd else 0.0,
                        settledAtMs = if (isFinal) nowMs else null
                    )
                )
                if (isFinal) settledShadowSlipsCount++
            }
        }

        var settledBankrollSlipsCount = 0
        for (bSlip in pendingBankrollSlips) {
            val currentLegs = decodeGradedLegs(bSlip.legsJson)
            var anyLegChanged = false
            val updatedLegs = currentLegs.map { leg ->
                val resolved = resolvedLegs[leg.legHash]
                if (resolved != null && resolved.settlementStatus != leg.settlementStatus) {
                    anyLegChanged = true
                    leg.copy(
                        settlementStatus = resolved.settlementStatus,
                        resolvedScoreSummary = resolved.resolvedScoreSummary,
                        resolutionTier = resolved.resolutionTier
                    )
                } else {
                    leg
                }
            }
            if (anyLegChanged) {
                val repriced = LiveHedgeCalculator.repriceSlipWithPushVoid(
                    legs = updatedLegs,
                    stakeUsd = bSlip.stakeUsd,
                    profitBoostPct = bSlip.profitBoostPct
                )
                val isFinal = repriced.overallStatus != LegSettlementStatus.PENDING
                dao.upsertBankrollSlip(
                    bSlip.copy(
                        legsJson = LenientJson.encodeToString(updatedLegs),
                        effectiveDecimalOdds = repriced.effectiveDecimalMultiplier,
                        grossPayoutUsd = repriced.grossPayoutUsd,
                        netProfitUsd = if (isFinal) repriced.netProfitUsd else 0.0,
                        settlementStatus = repriced.overallStatus.name,
                        settledAtMs = if (isFinal) nowMs else null
                    )
                )
                if (isFinal) {
                    settledBankrollSlipsCount++
                    // Mirror WON/LOST settlement to Firestore ComboHistoryRepository if linked
                    val mirrorId = bSlip.firestoreMirrorId
                    val currentUid = runCatching {
                        com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid
                    }.getOrNull()
                    val repo = comboHistoryRepository
                    if (!mirrorId.isNullOrBlank() &&
                        !currentUid.isNullOrBlank() &&
                        repo != null &&
                        (repriced.overallStatus == LegSettlementStatus.WON || repriced.overallStatus == LegSettlementStatus.LOST)
                    ) {
                        val wonFlag = repriced.overallStatus == LegSettlementStatus.WON
                        runCatching {
                            val stubRecord = ComboHistoryRecord(
                                id = mirrorId,
                                userId = currentUid,
                                outcomeStatus = "PENDING",
                                allocatedUnits = bSlip.stakeUsd,
                                combinedMultiplier = repriced.effectiveDecimalMultiplier
                            )
                            repo.settleRecommendation(
                                userId = currentUid,
                                record = stubRecord,
                                won = wonFlag
                            )
                        }
                    }
                }
            }
        }

        Log.d(
            TAG,
            "AutoSettlement ($triggerReason): shadowLegs=$settledShadowLegCount, bankrollSlips=$settledBankrollSlipsCount, " +
                "T1=$tier1Count, T2=$tier2Count, T3=$tier3Count"
        )

        return AutoSettlementSummary(
            newlySettledShadowLegs = settledShadowLegCount,
            newlySettledBankrollSlips = settledBankrollSlipsCount,
            newlySettledShadowSlips = settledShadowSlipsCount,
            tier1ResolvedCount = tier1Count,
            tier2ResolvedCount = tier2Count,
            tier3ResolvedCount = tier3Count
        )
    }

    /**
     * Parses BOTH standard ESPN `events[].competitions[]` AND Tennis nested
     * `events[].groupings[].competitions[]`, summing `competitors[].linescores[].value`
     * for Tennis Total Games / Game Spreads and flagging walkovers/retirements (`VOID`).
     */
    internal fun parseEspnScoreboardForSettlement(
        rawJson: String,
        league: SportLeague
    ): List<ParsedEspnEventOutcome> {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val eventsArr = root.optJSONArray("events") ?: return emptyList()
        val out = mutableListOf<ParsedEspnEventOutcome>()

        for (i in 0 until eventsArr.length()) {
            val evObj = eventsArr.optJSONObject(i) ?: continue
            val parentId = evObj.optString("id")

            val compList = mutableListOf<JSONObject>()
            val directComps = evObj.optJSONArray("competitions")
            if (directComps != null) {
                for (c in 0 until directComps.length()) {
                    directComps.optJSONObject(c)?.let { compList += it }
                }
            }
            val groupings = evObj.optJSONArray("groupings")
            if (groupings != null) {
                for (g in 0 until groupings.length()) {
                    val gComps = groupings.optJSONObject(g)?.optJSONArray("competitions") ?: continue
                    for (c in 0 until gComps.length()) {
                        gComps.optJSONObject(c)?.let { compList += it }
                    }
                }
            }

            for (comp in compList) {
                val compId = comp.optString("id").ifBlank { parentId }
                val statusType = comp.optJSONObject("status")?.optJSONObject("type")
                    ?: evObj.optJSONObject("status")?.optJSONObject("type")
                val stateStr = statusType?.optString("state", "")?.lowercase(Locale.US).orEmpty()
                val completedFlag = statusType?.optBoolean("completed", false) == true || stateStr == "post"
                val detail = (
                    statusType?.optString("detail").orEmpty() + " " +
                        statusType?.optString("description").orEmpty() + " " +
                        statusType?.optString("name").orEmpty()
                    ).lowercase(Locale.US)

                val isWalkoverOrVoid = detail.contains("walkover") ||
                    detail.contains("retired") ||
                    detail.contains("retirement") ||
                    detail.contains("canceled") ||
                    detail.contains("cancelled") ||
                    detail.contains("postponed") ||
                    detail.contains("abandoned")

                if (!completedFlag && !isWalkoverOrVoid) continue

                val competitors = comp.optJSONArray("competitors") ?: continue
                if (competitors.length() < 2) continue

                var homeComp: JSONObject? = null
                var awayComp: JSONObject? = null
                for (k in 0 until competitors.length()) {
                    val cObj = competitors.optJSONObject(k) ?: continue
                    when (cObj.optString("homeAway").lowercase(Locale.US)) {
                        "home" -> homeComp = cObj
                        "away" -> awayComp = cObj
                    }
                }
                if (homeComp == null || awayComp == null) {
                    awayComp = competitors.optJSONObject(0)
                    homeComp = competitors.optJSONObject(1)
                }
                val hObj = homeComp ?: continue
                val aObj = awayComp ?: continue

                val hName = extractCompetitorName(hObj)
                val aName = extractCompetitorName(aObj)
                val hAbbr = extractCompetitorAbbr(hObj, hName)
                val aAbbr = extractCompetitorAbbr(aObj, aName)

                val isTennis = league == SportLeague.TENNIS_ATP || league == SportLeague.TENNIS_WTA
                var hGamesSum = 0.0
                var aGamesSum = 0.0
                var hSetsWon = 0
                var aSetsWon = 0
                var hasLinescores = false

                val hLines = hObj.optJSONArray("linescores")
                val aLines = aObj.optJSONArray("linescores")
                if (hLines != null && aLines != null && hLines.length() > 0 && aLines.length() > 0) {
                    val setCount = minOf(hLines.length(), aLines.length())
                    for (s in 0 until setCount) {
                        val hSetObj = hLines.optJSONObject(s)
                        val aSetObj = aLines.optJSONObject(s)
                        val hVal = hSetObj?.optDouble("value", Double.NaN) ?: Double.NaN
                        val aVal = aSetObj?.optDouble("value", Double.NaN) ?: Double.NaN
                        if (!hVal.isNaN() && !aVal.isNaN()) {
                            hasLinescores = true
                            hGamesSum += hVal
                            aGamesSum += aVal
                            if (hSetObj?.optBoolean("winner", false) == true || hVal > aVal) hSetsWon++
                            else if (aSetObj?.optBoolean("winner", false) == true || aVal > hVal) aSetsWon++
                        }
                    }
                }

                val hWinnerBool = hObj.optBoolean("winner", false)
                val aWinnerBool = aObj.optBoolean("winner", false)

                val hMainScore = if (isTennis) {
                    when {
                        hWinnerBool -> maxOf(hSetsWon, aSetsWon + 1, 2).toDouble()
                        aWinnerBool -> hSetsWon.toDouble()
                        hasLinescores -> hSetsWon.toDouble()
                        else -> hObj.optString("score").toDoubleOrNull() ?: 0.0
                    }
                } else {
                    hObj.optString("score").toDoubleOrNull()
                        ?: if (hasLinescores) hGamesSum else 0.0
                }

                val aMainScore = if (isTennis) {
                    when {
                        aWinnerBool -> maxOf(aSetsWon, hSetsWon + 1, 2).toDouble()
                        hWinnerBool -> aSetsWon.toDouble()
                        hasLinescores -> aSetsWon.toDouble()
                        else -> aObj.optString("score").toDoubleOrNull() ?: 0.0
                    }
                } else {
                    aObj.optString("score").toDoubleOrNull()
                        ?: if (hasLinescores) aGamesSum else 0.0
                }

                out += ParsedEspnEventOutcome(
                    espnEventId = compId,
                    homeName = hName,
                    awayName = aName,
                    homeAbbr = hAbbr,
                    awayAbbr = aAbbr,
                    isCompleted = completedFlag || isWalkoverOrVoid,
                    isWalkoverOrVoid = isWalkoverOrVoid,
                    homeMainScore = hMainScore,
                    awayMainScore = aMainScore,
                    homeTennisGamesSum = if (isTennis && hasLinescores) hGamesSum else null,
                    awayTennisGamesSum = if (isTennis && hasLinescores) aGamesSum else null,
                    homeSetsWon = hSetsWon,
                    awaySetsWon = aSetsWon,
                    statusText = statusType?.optString("shortDetail", "Final").orEmpty()
                )
            }
        }
        return out
    }

    internal fun gradePlayerPropFromEspnSummary(
        leg: GradedSlipLeg,
        summaryRoot: JSONObject,
        outcome: ParsedEspnEventOutcome
    ): GradedSlipLeg? {
        if (outcome.isWalkoverOrVoid) {
            return leg.copy(
                settlementStatus = LegSettlementStatus.VOID,
                resolvedScoreSummary = "Match voided (${outcome.statusText})",
                resolutionTier = "TIER1_ESPN"
            )
        }
        val targetLine = leg.numericLine ?: return null
        val targetPlayer = leg.participantName.ifBlank {
            leg.selectionLabel.substringBefore(" Over ").substringBefore(" Under ").trim()
        }
        if (targetPlayer.isBlank()) return null

        val playersArr = summaryRoot.optJSONObject("boxscore")?.optJSONArray("players") ?: return null
        val selLower = leg.selectionLabel.lowercase(Locale.US)

        for (p in 0 until playersArr.length()) {
            val teamBlock = playersArr.optJSONObject(p) ?: continue
            val statsGroups = teamBlock.optJSONArray("statistics") ?: continue
            for (g in 0 until statsGroups.length()) {
                val group = statsGroups.optJSONObject(g) ?: continue
                val groupName = group.optString("name", "").lowercase(Locale.US)
                val labels = group.optJSONArray("labels") ?: group.optJSONArray("names") ?: continue
                val athletes = group.optJSONArray("athletes") ?: continue

                for (a in 0 until athletes.length()) {
                    val athEntry = athletes.optJSONObject(a) ?: continue
                    val dispName = athEntry.optJSONObject("athlete")?.optString("displayName").orEmpty()
                    if (!playerNamesMatch(targetPlayer, dispName)) continue

                    if (athEntry.optBoolean("didNotPlay", false)) {
                        return leg.copy(
                            settlementStatus = LegSettlementStatus.VOID,
                            resolvedScoreSummary = "$dispName DNP (Void)",
                            resolutionTier = "TIER1_ESPN"
                        )
                    }

                    val statsVals = athEntry.optJSONArray("stats") ?: continue
                    val statVal = extractMatchedStatColumn(selLower, groupName, labels, statsVals)
                    if (statVal != null) {
                        val status = gradeOverUnderValue(statVal, targetLine, leg.selectionSide)
                        return leg.copy(
                            settlementStatus = status,
                            resolvedScoreSummary = "$dispName: ${formatCleanNum(statVal)} (${outcome.statusText})",
                            resolutionTier = "TIER1_ESPN"
                        )
                    }
                }
            }
        }
        return null
    }

    internal fun gradeLegFromScoreRecord(
        leg: GradedSlipLeg,
        homeScore: Double,
        awayScore: Double,
        totalOverride: Double?,
        isWalkoverOrVoid: Boolean,
        tierLabel: String,
        summaryText: String
    ): GradedSlipLeg? {
        if (isWalkoverOrVoid) {
            return leg.copy(
                settlementStatus = LegSettlementStatus.VOID,
                resolvedScoreSummary = "$summaryText (Void)",
                resolutionTier = tierLabel
            )
        }

        val status = when (leg.marketGroup.uppercase(Locale.US)) {
            MarketGroup.MATCH_WINNER.name -> {
                val diff = homeScore - awayScore
                when {
                    abs(diff) < 1e-6 -> LegSettlementStatus.PUSH
                    leg.selectionSide.equals("HOME", ignoreCase = true) ->
                        if (diff > 0) LegSettlementStatus.WON else LegSettlementStatus.LOST
                    else ->
                        if (diff < 0) LegSettlementStatus.WON else LegSettlementStatus.LOST
                }
            }
            MarketGroup.SPREAD.name -> {
                val line = leg.numericLine ?: return null
                val adjustedMargin = if (leg.selectionSide.equals("HOME", ignoreCase = true)) {
                    (homeScore - awayScore) + line
                } else {
                    (awayScore - homeScore) + line
                }
                when {
                    abs(adjustedMargin) < 1e-6 -> LegSettlementStatus.PUSH
                    adjustedMargin > 0.0 -> LegSettlementStatus.WON
                    else -> LegSettlementStatus.LOST
                }
            }
            MarketGroup.TOTAL.name -> {
                val line = leg.numericLine ?: return null
                val actualTotal = totalOverride ?: (homeScore + awayScore)
                gradeOverUnderValue(actualTotal, line, leg.selectionSide)
            }
            MarketGroup.TEAM_TOTAL.name -> {
                val line = leg.numericLine ?: return null
                val isHomeParticipant = leg.participantName.isNotBlank() &&
                    leg.homeTeamFull.contains(leg.participantName, ignoreCase = true)
                val teamPts = if (isHomeParticipant) homeScore else awayScore
                gradeOverUnderValue(teamPts, line, leg.selectionSide)
            }
            else -> return null
        }

        return leg.copy(
            settlementStatus = status,
            resolvedScoreSummary = summaryText,
            resolutionTier = tierLabel
        )
    }

    private fun gradeOverUnderValue(
        actual: Double,
        line: Double,
        selectionSide: String
    ): LegSettlementStatus {
        val diff = actual - line
        return when {
            abs(diff) < 1e-6 -> LegSettlementStatus.PUSH
            selectionSide.equals("OVER", ignoreCase = true) ->
                if (diff > 0.0) LegSettlementStatus.WON else LegSettlementStatus.LOST
            else ->
                if (diff < 0.0) LegSettlementStatus.WON else LegSettlementStatus.LOST
        }
    }

    private fun extractMatchedStatColumn(
        selectionLower: String,
        groupNameLower: String,
        labels: JSONArray,
        values: JSONArray
    ): Double? {
        val labelMap = HashMap<String, Double>()
        val len = minOf(labels.length(), values.length())
        for (i in 0 until len) {
            val key = labels.optString(i).uppercase(Locale.US)
            val rawVal = values.optString(i)
            val num = rawVal.toDoubleOrNull()
            if (num != null) {
                labelMap[key] = num
            }
        }

        return when {
            selectionLower.contains("pts + reb + ast") || selectionLower.contains("pra") -> {
                val p = labelMap["PTS"] ?: return null
                val r = labelMap["REB"] ?: return null
                val a = labelMap["AST"] ?: return null
                p + r + a
            }
            selectionLower.contains("point") || selectionLower.contains("pts") -> labelMap["PTS"]
            selectionLower.contains("rebound") || selectionLower.contains("reb") -> labelMap["REB"]
            selectionLower.contains("assist") || selectionLower.contains("ast") -> labelMap["AST"]
            selectionLower.contains("pass") && selectionLower.contains("yard") -> {
                if (groupNameLower.contains("passing") || groupNameLower.isEmpty()) labelMap["YDS"] else null
            }
            selectionLower.contains("rush") && selectionLower.contains("yard") -> {
                if (groupNameLower.contains("rushing")) labelMap["YDS"] else null
            }
            selectionLower.contains("rec") && selectionLower.contains("yard") -> {
                if (groupNameLower.contains("receiving")) labelMap["YDS"] else null
            }
            selectionLower.contains("reception") -> {
                if (groupNameLower.contains("receiving")) labelMap["REC"] else null
            }
            else -> null
        }
    }

    private fun candidateScoreboardDatesYmd(commenceIso: String, commenceMs: Long): List<String> {
        val instant = runCatching { Instant.parse(commenceIso) }.getOrNull()
            ?: Instant.ofEpochMilli(commenceMs.takeIf { it > 0L } ?: System.currentTimeMillis())
        val denverDate = instant.atZone(DENVER_ZONE).toLocalDate().format(YMD_FORMATTER)
        val utcDate = instant.atZone(ZoneOffset.UTC).toLocalDate().format(YMD_FORMATTER)
        return listOf(denverDate, utcDate).distinct()
    }

    private fun resolveSportLeague(leg: GradedSlipLeg): SportLeague? {
        return SportLeague.fromLeaguePathOrBadge(leg.espnLeaguePath)
            ?: SportLeague.fromLeaguePathOrBadge(leg.sportBadge)
            ?: SportLeague.fromLeaguePathOrBadge(leg.sportKey)
    }

    private fun extractCompetitorName(compObj: JSONObject): String {
        compObj.optJSONObject("team")?.let { t ->
            val dn = t.optString("displayName")
            if (dn.isNotBlank()) return dn
        }
        compObj.optJSONObject("athlete")?.let { a ->
            val dn = a.optString("displayName")
            if (dn.isNotBlank()) return dn
        }
        return compObj.optString("displayName", "Unknown")
    }

    private fun extractCompetitorAbbr(compObj: JSONObject, fallbackName: String): String {
        compObj.optJSONObject("team")?.optString("abbreviation")?.takeIf { it.isNotBlank() }?.let { return it }
        compObj.optJSONObject("athlete")?.optString("shortName")?.takeIf { it.isNotBlank() }?.let { return it }
        return fallbackName.take(3).uppercase(Locale.US)
    }

    private fun playerNamesMatch(a: String, b: String): Boolean {
        val na = a.lowercase(Locale.US).replace(".", "").trim()
        val nb = b.lowercase(Locale.US).replace(".", "").trim()
        if (na.isBlank() || nb.isBlank()) return false
        return na == nb || na.contains(nb) || nb.contains(na)
    }

    private fun toShadowLegEntity(
        leg: ComboLeg,
        ev: LiveGameEvent?,
        nowMs: Long
    ): ShadowLegEntity {
        val startIso = leg.commenceTimeIso.ifBlank { ev?.startTimeIso.orEmpty() }
        val startMs = leg.commenceTimeMs.takeIf { it > 0L }
            ?: runCatching { Instant.parse(startIso).toEpochMilli() }.getOrDefault(nowMs)
        val extLower = leg.externalWeatherRestFactor.lowercase(Locale.US)
        val histLower = leg.historicalEfficiencyFactor.lowercase(Locale.US)
        return ShadowLegEntity(
            legHash = leg.computedLegHash(),
            eventId = leg.eventId,
            sportBadge = leg.sport.shortBadge,
            sportKey = leg.sportKey.ifBlank { ev?.oddsSportKey?.ifBlank { null } ?: leg.sport.defaultOddsSportKey },
            espnLeaguePath = leg.espnLeaguePath.ifBlank { "${leg.sport.sportPath}/${leg.sport.leaguePath}" },
            espnEventId = leg.espnEventId.ifBlank { leg.eventId },
            matchup = leg.matchup,
            homeTeamFull = leg.homeTeamFull.ifBlank { ev?.homeName.orEmpty() },
            awayTeamFull = leg.awayTeamFull.ifBlank { ev?.awayName.orEmpty() },
            commenceTimeIso = startIso,
            commenceTimeMs = startMs,
            sportDurationBufferMs = leg.sport.sportDurationBufferMs,
            marketGroup = leg.marketGroup.name,
            selectionSide = leg.selectionSide.name,
            participantName = leg.participantName,
            selectionLabel = leg.selectionLabel,
            numericLine = leg.numericLine,
            americanOdds = leg.americanOdds,
            decimalOdds = leg.decimalOdds,
            bookmakerKey = leg.bookmakerKey,
            isLiveAtEntry = ev?.state == GameState.IN,
            rawProb = leg.rawProb,
            calibratedProb = leg.calibratedProb,
            sharpConsensusProb = leg.sharpConsensusProb,
            hadWeatherSignal = extLower.contains("wind") || extLower.contains("weather") || extLower.contains("°f") || extLower.contains("clay"),
            hadSlumpSignal = histLower.contains("slump") || histLower.contains("buy-low") || histLower.contains("bounce"),
            hadRestSignal = extLower.contains("rest") || extLower.contains("b2b") || extLower.contains("fatigue"),
            createdAtMs = nowMs
        )
    }

    private fun toGradedSlipLeg(
        leg: ComboLeg,
        ev: LiveGameEvent?,
        nowMs: Long
    ): GradedSlipLeg {
        val startIso = leg.commenceTimeIso.ifBlank { ev?.startTimeIso.orEmpty() }
        val startMs = leg.commenceTimeMs.takeIf { it > 0L }
            ?: runCatching { Instant.parse(startIso).toEpochMilli() }.getOrDefault(nowMs)
        return GradedSlipLeg(
            legHash = leg.computedLegHash(),
            eventId = leg.eventId,
            sportBadge = leg.sport.shortBadge,
            sportKey = leg.sportKey.ifBlank { ev?.oddsSportKey?.ifBlank { null } ?: leg.sport.defaultOddsSportKey },
            espnLeaguePath = leg.espnLeaguePath.ifBlank { "${leg.sport.sportPath}/${leg.sport.leaguePath}" },
            espnEventId = leg.espnEventId.ifBlank { leg.eventId },
            matchup = leg.matchup,
            homeTeamFull = leg.homeTeamFull.ifBlank { ev?.homeName.orEmpty() },
            awayTeamFull = leg.awayTeamFull.ifBlank { ev?.awayName.orEmpty() },
            commenceTimeIso = startIso,
            commenceTimeMs = startMs,
            sportDurationBufferMs = leg.sport.sportDurationBufferMs,
            marketGroup = leg.marketGroup.name,
            selectionSide = leg.selectionSide.name,
            participantName = leg.participantName,
            selectionLabel = leg.selectionLabel,
            numericLine = leg.numericLine,
            americanOdds = leg.americanOdds,
            decimalOdds = leg.decimalOdds,
            bookmakerKey = leg.bookmakerKey,
            rawProb = leg.rawProb,
            calibratedProb = leg.calibratedProb,
            sharpConsensusProb = leg.sharpConsensusProb,
            opposingBestBookName = leg.opposingBestBookName,
            opposingBestAmericanOdds = leg.opposingBestAmericanOdds
        )
    }

    private fun shadowEntityToGradedLeg(s: ShadowLegEntity): GradedSlipLeg {
        val status = runCatching { LegSettlementStatus.valueOf(s.settlementStatus) }
            .getOrDefault(LegSettlementStatus.PENDING)
        return GradedSlipLeg(
            legHash = s.legHash,
            eventId = s.eventId,
            sportBadge = s.sportBadge,
            sportKey = s.sportKey,
            espnLeaguePath = s.espnLeaguePath,
            espnEventId = s.espnEventId,
            matchup = s.matchup,
            homeTeamFull = s.homeTeamFull,
            awayTeamFull = s.awayTeamFull,
            commenceTimeIso = s.commenceTimeIso,
            commenceTimeMs = s.commenceTimeMs,
            sportDurationBufferMs = s.sportDurationBufferMs,
            marketGroup = s.marketGroup,
            selectionSide = s.selectionSide,
            participantName = s.participantName,
            selectionLabel = s.selectionLabel,
            numericLine = s.numericLine,
            americanOdds = s.americanOdds,
            decimalOdds = s.decimalOdds,
            bookmakerKey = s.bookmakerKey,
            rawProb = s.rawProb,
            calibratedProb = s.calibratedProb,
            sharpConsensusProb = s.sharpConsensusProb,
            settlementStatus = status,
            resolvedScoreSummary = s.resolvedScoreSummary,
            resolutionTier = s.resolutionTier
        )
    }

    private fun buildCanonicalSlipHash(legs: List<GradedSlipLeg>): String =
        legs.map { it.legHash }.sorted().joinToString("||")

    fun decodeGradedLegs(json: String): List<GradedSlipLeg> {
        if (json.isBlank()) return emptyList()
        return runCatching { LenientJson.decodeFromString<List<GradedSlipLeg>>(json) }
            .getOrDefault(emptyList())
    }

    private fun formatCleanNum(v: Double): String {
        return if (abs(v - v.toInt()) < 1e-6) v.toInt().toString()
        else String.format(Locale.US, "%.1f", v)
    }
}
