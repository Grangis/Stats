package com.example.model

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

@Serializable
enum class SportLeague(
    val displayName: String,
    val shortBadge: String,
    val sportPath: String,
    val leaguePath: String,
    val defaultOddsSportKey: String,
    val sportDurationBufferMs: Long,
    val scoreboardQuery: String = "",
    val isCollege: Boolean = false,
    val isExpansion: Boolean = false,
    val defaultOutdoor: Boolean = false,
    val isNestedGrouping: Boolean = false,
    val priorityTier: Int = 2
) {
    NFL(
        displayName = "NFL",
        shortBadge = "NFL",
        sportPath = "football",
        leaguePath = "nfl",
        defaultOddsSportKey = "americanfootball_nfl",
        sportDurationBufferMs = 12_600_000L, // 3.5h
        isCollege = false,
        isExpansion = false,
        defaultOutdoor = true,
        priorityTier = 1
    ),
    NBA(
        displayName = "NBA",
        shortBadge = "NBA",
        sportPath = "basketball",
        leaguePath = "nba",
        defaultOddsSportKey = "basketball_nba",
        sportDurationBufferMs = 12_600_000L, // 3.5h
        isCollege = false,
        isExpansion = false,
        defaultOutdoor = false,
        priorityTier = 1
    ),
    NCAAB(
        displayName = "NCAA Men's Basketball",
        shortBadge = "NCAAB",
        sportPath = "basketball",
        leaguePath = "mens-college-basketball",
        defaultOddsSportKey = "basketball_ncaab",
        sportDurationBufferMs = 9_000_000L, // 2.5h
        scoreboardQuery = "groups=50&limit=500",
        isCollege = true,
        isExpansion = false,
        defaultOutdoor = false,
        priorityTier = 2
    ),
    NCAAF(
        displayName = "NCAA Football (FBS)",
        shortBadge = "NCAAF",
        sportPath = "football",
        leaguePath = "college-football",
        defaultOddsSportKey = "americanfootball_ncaaf",
        sportDurationBufferMs = 12_600_000L, // 3.5h
        scoreboardQuery = "groups=80&limit=200",
        isCollege = true,
        isExpansion = false,
        defaultOutdoor = true,
        priorityTier = 2
    ),
    NHL(
        displayName = "NHL",
        shortBadge = "NHL",
        sportPath = "hockey",
        leaguePath = "nhl",
        defaultOddsSportKey = "icehockey_nhl",
        sportDurationBufferMs = 9_000_000L, // 2.5h
        isCollege = false,
        isExpansion = false,
        defaultOutdoor = false,
        priorityTier = 2
    ),
    MLB(
        displayName = "MLB",
        shortBadge = "MLB",
        sportPath = "baseball",
        leaguePath = "mlb",
        defaultOddsSportKey = "baseball_mlb",
        sportDurationBufferMs = 12_600_000L, // 3.5h
        isCollege = false,
        isExpansion = true,
        defaultOutdoor = true,
        priorityTier = 3
    ),
    TENNIS_ATP(
        displayName = "ATP Tennis",
        shortBadge = "ATP",
        sportPath = "tennis",
        leaguePath = "atp",
        defaultOddsSportKey = "tennis_atp",
        sportDurationBufferMs = 9_000_000L, // 2.5h
        isCollege = false,
        isExpansion = true,
        defaultOutdoor = true,
        isNestedGrouping = true,
        priorityTier = 3
    ),
    TENNIS_WTA(
        displayName = "WTA Tennis",
        shortBadge = "WTA",
        sportPath = "tennis",
        leaguePath = "wta",
        defaultOddsSportKey = "tennis_wta",
        sportDurationBufferMs = 9_000_000L, // 2.5h
        isCollege = false,
        isExpansion = true,
        defaultOutdoor = true,
        isNestedGrouping = true,
        priorityTier = 3
    );

    fun scoreboardUrl(dateYmdOrRange: String? = null): String {
        val base = "https://site.api.espn.com/apis/site/v2/sports/$sportPath/$leaguePath/scoreboard"
        val params = buildList {
            if (scoreboardQuery.isNotEmpty()) add(scoreboardQuery)
            if (!dateYmdOrRange.isNullOrBlank()) add("dates=$dateYmdOrRange")
        }
        return if (params.isNotEmpty()) "$base?${params.joinToString("&")}" else base
    }

    fun summaryUrl(eventId: String): String {
        return "https://site.api.espn.com/apis/site/v2/sports/$sportPath/$leaguePath/summary?event=$eventId"
    }

    companion object {
        val phaseOneDefaults: Set<SportLeague> = setOf(NFL, NBA, NCAAB, NCAAF, NHL)
        val expansionLeagues: List<SportLeague> = listOf(MLB, TENNIS_ATP, TENNIS_WTA)

        fun fromLeaguePathOrBadge(raw: String): SportLeague? {
            val clean = raw.trim().lowercase()
            return entries.firstOrNull {
                it.name.equals(clean, ignoreCase = true) ||
                    it.shortBadge.equals(clean, ignoreCase = true) ||
                    it.leaguePath.equals(clean, ignoreCase = true) ||
                    "${it.sportPath}/${it.leaguePath}".equals(clean, ignoreCase = true) ||
                    clean.startsWith(it.defaultOddsSportKey.lowercase())
            }
        }
    }
}

@Serializable
enum class GameState {
    PRE,
    IN,
    POST
}

@Serializable
enum class MarketCategory(val label: String) {
    MARGIN_SPREAD("FanDuel Spread"),
    TOTAL_OVER_UNDER("Over / Under Total"),
    MATCH_WINNER("Moneyline"),
    PRO_PLAYER_BENCHMARK("Pro SGP Player Prop")
}

@Serializable
enum class MarketGroup {
    MATCH_WINNER,
    SPREAD,
    TOTAL,
    TEAM_TOTAL,
    PLAYER_PROP
}

@Serializable
enum class SelectionSide {
    HOME,
    AWAY,
    OVER,
    UNDER
}

@Serializable
enum class LegSettlementStatus {
    PENDING,
    WON,
    LOST,
    PUSH,
    VOID
}

@Serializable
enum class ProfitBoostOption(val boostPct: Int, val label: String) {
    NONE(0, "No Boost"),
    BOOST_25(25, "+25% Boost"),
    BOOST_30(30, "+30% Boost"),
    BOOST_50(50, "+50% Boost")
}

@Serializable
enum class LedgerViewMode(val label: String) {
    REAL_BANKROLL("Real Bankroll"),
    SHADOW_IQ("Shadow IQ")
}

@Serializable
data class BookmakerMarketPrice(
    val bookmakerKey: String,
    val bookmakerTitle: String,
    val homeMoneylineOdds: Int? = null,
    val awayMoneylineOdds: Int? = null,
    val homeSpreadPoint: Double? = null,
    val homeSpreadOdds: Int? = null,
    val awaySpreadPoint: Double? = null,
    val awaySpreadOdds: Int? = null,
    val totalPoint: Double? = null,
    val overOdds: Int? = null,
    val underOdds: Int? = null
)

@Serializable
data class MultiBookEventQuotes(
    val sportKey: String = "",
    val oddsEventId: String = "",
    val fetchedAtEpochMs: Long = 0L,
    val books: Map<String, BookmakerMarketPrice> = emptyMap()
)

@Serializable
enum class LegArchetype(val badgeLabel: String, val shortTag: String) {
    HIGH_FLOOR_ANCHOR("High-Floor Anchor (-380..-175)", "ANCHOR"),
    CORE_VALUE("Core +EV Value (-174..+179)", "CORE +EV"),
    REASONABLE_SUSPICION_SWING("Reasonable Suspicion (+180..+450)", "CATALYST SWING"),
    BEST_AVAILABLE_LEAN("Best Available Lean", "BEST AVAILABLE LEAN")
}

@Serializable
enum class PortfolioTab(val label: String, val shortSubtitle: String) {
    FULL_SESSION_PLAN(
        label = "Full Session Plan",
        shortSubtitle = "Cover Shield + 1x Core $10 Slip + 1x $5 Upside Flier"
    ),
    HIGH_PAYOUT_UPSIDE(
        label = "High-Payout Upside (3–4L)",
        shortSubtitle = "+1000 to +4500 • Core Anchors + Plus-Money Catalysts"
    ),
    BUILDERS_2_3_LEG(
        label = "2–3 Leg Builders",
        shortSubtitle = "+220 to +600 • High Hit-Rate Multipliers"
    ),
    MOONSHOTS_6_10_LEG(
        label = "6–10 Leg Moonshots",
        shortSubtitle = "Cross-Sport + Pro SGP • Cash or FanDuel Bonus Bet"
    )
}

@Serializable
enum class CoverStakeOption(val label: String, val fixedUsd: Int?) {
    STAKE_5("$5", 5),
    STAKE_10("$10", 10),
    STAKE_15("$15", 15),
    STAKE_20("$20", 20),
    AUTO_MATCH("Auto-Match", null);

    fun resolveStakeUsd(parlayRiskUsd: Int, coverDecimalOdds: Double): Int {
        if (fixedUsd != null) return fixedUsd
        val netFactor = (coverDecimalOdds - 1.0).coerceAtLeast(0.25)
        return ceil(parlayRiskUsd.coerceAtLeast(5).toDouble() / netFactor).toInt().coerceIn(5, 250)
    }
}

@Serializable
enum class EngineMode(val label: String, val subtitle: String) {
    MIXED_SGC_CROSS(
        label = "Mixed SGP + Cross",
        subtitle = "Correlated Pro Same-Game Parlays + Cross-Game +EV Lines"
    ),
    APEX_CROSS_SPORT(
        label = "Apex Cross-Sport",
        subtitle = "1 Highest +EV Pick Per Active League"
    ),
    LIVE_ONLY(
        label = "Live In-Play",
        subtitle = "Active In-Game Pace & Score Divergences"
    )
}

@Serializable
enum class SessionSplitConfig(
    val label: String,
    val cardCount: Int,
    val unitsPerCard: Int,
    val totalSessionUnits: Int = 20
) {
    SINGLE_20U(label = "1x $20 Slip", cardCount = 1, unitsPerCard = 20),
    DUAL_10U(label = "2x $10 Slips", cardCount = 2, unitsPerCard = 10),
    QUAD_5U(label = "4x $5 Slips", cardCount = 4, unitsPerCard = 5)
}

@Serializable
enum class AutoRefreshInterval(val label: String, val seconds: Int) {
    OFF("Off", 0),
    SECONDS_60("60s", 60),
    MINUTES_3("3m", 180)
}

@Serializable
enum class AiDriveMode(
    val shortLabel: String,
    val title: String,
    val estMonthlyLabel: String,
    val description: String
) {
    ECO(
        shortLabel = "ECO",
        title = "ECO (~$1/mo)",
        estMonthlyLabel = "~$1/mo",
        description = "Local 10k Monte Carlo + Room + single Flash pass; 0 Argon calls."
    ),
    AUTOPILOT(
        shortLabel = "AUTO",
        title = "AUTO (~$12/mo)",
        estMonthlyLabel = "~$12/mo",
        description = "Adds 6h-cached Flash Search Grounding (beat writers + ref crews) + Flash parlay builder."
    ),
    FSD_SYNDICATE(
        shortLabel = "FSD",
        title = "FSD SYNDICATE (~$30/mo)",
        estMonthlyLabel = "~$30/mo",
        description = "3-Agent Argon Debate + Flash Live PBP Eye Test + SGP Usage Shift + 4 AM Argon Autopsy."
    ),
    LUDICROUS(
        shortLabel = "LUDICROUS",
        title = "LUDICROUS (45m Burst)",
        estMonthlyLabel = "45m Burst -> FSD",
        description = "Timed 45-min live crunch-time burst (60s live PBP polling + Auto-Sniper), auto-reverting to FSD."
    );

    val isHeavyDriveMode: Boolean
        get() = this == FSD_SYNDICATE || this == LUDICROUS
}

data class TokenGovernorTelemetry(
    val monthlySpendUsd: Double = 0.0,
    val dailySpendUsd: Double = 0.0,
    val dailyAllowanceUsd: Double = 1.0,
    val monthlyBudgetUsd: Int = 30,
    val monthlyGroundingUsed: Int = 0,
    val monthlyGroundingCap: Int = 5000,
    val totalPromptTokens: Int = 0,
    val totalCandidateTokens: Int = 0,
    val totalThoughtTokens: Int = 0,
    val totalCachedTokens: Int = 0,
    val effectiveDriveMode: AiDriveMode = AiDriveMode.FSD_SYNDICATE,
    val isDownshifted: Boolean = false,
    val downshiftReason: String? = null,
    val isRateLimitedCooldown: Boolean = false,
    val cooldownRemainingSeconds: Long = 0L
)

@Serializable
data class StadiumWeather(
    val isIndoor: Boolean,
    val temperatureF: Double? = null,
    val windSpeedMph: Double? = null,
    val windGustsMph: Double? = null,
    val precipitationIn: Double? = null,
    val summaryBadge: String
)

@Serializable
data class LiveGameEvent(
    val eventId: String,
    val anonymousProfileCode: String,
    val sport: SportLeague,
    val awayName: String,
    val awayAbbr: String,
    val awayCompetitorId: String = "",
    val awayRank: Int? = null,
    val awayLogoUrl: String = "",
    val awayScore: Int,
    val awayRecord: String,
    val homeName: String,
    val homeAbbr: String,
    val homeCompetitorId: String = "",
    val homeRank: Int? = null,
    val homeLogoUrl: String = "",
    val homeScore: Int,
    val homeRecord: String,
    val state: GameState,
    val period: Int,
    val displayClock: String,
    val statusDetail: String,
    val startTimeIso: String,
    val localKickoffLabel: String = "",
    val scoreDiff: Int,
    val possessionTeam: String? = null,
    val isRedZone: Boolean = false,
    val downDistanceText: String? = null,
    val baselineMarginText: String? = null,
    val baselineMarginValue: Double? = null,
    val baselineTotalValue: Double? = null,
    val homeMoneylineOdds: Int? = null,
    val awayMoneylineOdds: Int? = null,
    val spreadHomeOdds: Int? = null,
    val spreadAwayOdds: Int? = null,
    val overOdds: Int? = null,
    val underOdds: Int? = null,
    val hasLiveBookmakerSpread: Boolean = false,
    val hasLiveBookmakerTotal: Boolean = false,
    val hasLiveBookmakerMoneyline: Boolean = false,
    val oddsSportKey: String = "",
    val oddsApiEventId: String = "",
    val oddsFetchedAtEpochMs: Long = 0L,
    val isLivePreGameOddsLocked: Boolean = false,
    val multiBookQuotes: MultiBookEventQuotes? = null,
    val sharpHomeWinProb: Double? = null,
    val sharpHomeCoverProb: Double? = null,
    val sharpOverProb: Double? = null,
    val bestBookSpreadBadge: String? = null,
    val bestBookTotalBadge: String? = null,
    val steamLagBadge: String? = null,
    val ruledOutKeyPlayers: List<String> = emptyList(),
    val surfaceType: String = "",
    val homeWinPredictorPct: Double? = null,
    val venueName: String,
    val venueCity: String,
    val isIndoor: Boolean,
    val efficiencySummary: String = "",
    val injuryScratchNotes: List<String> = emptyList(),
    val weather: StadiumWeather? = null,
    val edgeTags: List<String> = emptyList(),
    val isHighAlertEdge: Boolean = false,
    val syntheticLine: SyntheticLineSummary? = null,
    val officialsCrew: List<String> = emptyList(),
    val recentPlaysDigest: String = "",
    val winProbSwingNote: String = "",
    val usageRedistributionNote: String = "",
    val activeLeaderAthleteIds: List<String> = emptyList()
) {
    val matchupTitle: String
        get() = "$awayName @ $homeName"

    val fullMatchupTitle: String
        get() = "$awayName vs $homeName"

    val hasAnyLiveBookmakerOdds: Boolean
        get() = !isLivePreGameOddsLocked && (
            hasLiveBookmakerSpread ||
                hasLiveBookmakerTotal ||
                hasLiveBookmakerMoneyline ||
                baselineMarginValue != null ||
                baselineTotalValue != null ||
                homeMoneylineOdds != null ||
                awayMoneylineOdds != null
            )
}

@Serializable
data class SyntheticLineSummary(
    val predHomePts: Float,
    val predAwayPts: Float,
    val syntheticSpread: Float,
    val syntheticTotal: Float,
    val marketHomeSpread: Float,
    val marketTotal: Float,
    val trueHomeWinPct: Double,
    val fairHomeMoneyline: String,
    val fairAwayMoneyline: String = "",
    val trueHomeCoverPct: Double,
    val trueOverPct: Double,
    val bestMarketLabel: String,
    val bestTrueHitPct: Double,
    val modelEdgeOverBreakevenPct: Double,
    val comparisonBarText: String,
    val bestEvPct: Double = 0.0,
    val restAdvantageNote: String? = null,
    val hasBookmakerOdds: Boolean = false,
    val playableEntryBadge: String? = null,
    val targetEntryAmericanOdds: Int? = null,
    val conditionsAdjustmentNote: String? = null,
    val dynamicTrapRiskScore: Int = 18
)

@Serializable
data class BuyLowCandidate(
    val eventId: String,
    val sport: SportLeague,
    val targetTeamAbbr: String,
    val targetTeamName: String,
    val targetTeamLogoUrl: String = "",
    val opponentAbbr: String,
    val opponentName: String = "",
    val opponentLogoUrl: String = "",
    val matchupTitle: String,
    val startTimeText: String,
    val uglyLossRecap: String,
    val marketLineLabel: String,
    val syntheticFairLineLabel: String,
    val lineDiscountPts: Float,
    val bounceBackCoverPct: Double,
    val rationale: String
)

@Serializable
data class DepressedFutureProfile(
    val sport: SportLeague,
    val teamAbbr: String,
    val teamName: String,
    val teamLogoUrl: String = "",
    val netEfficiencyRating: Float,
    val recentL3SlumpDelta: Float,
    val valueRatingScore: Float,
    val summaryNote: String,
    val sniperVerifiedOdds: String? = null
)

@Serializable
data class GroundingSource(
    val title: String,
    val uri: String
)

@Serializable
data class ComboLeg(
    val legId: String,
    val eventId: String,
    val sport: SportLeague,
    val matchup: String,
    val awayTeamFull: String = "",
    val homeTeamFull: String = "",
    val awayLogoUrl: String = "",
    val homeLogoUrl: String = "",
    val kickoffLabel: String = "",
    val marketCategory: MarketCategory,
    val selectionLabel: String,
    val benchmarkLine: String,
    val americanOdds: Int = -110,
    val decimalOdds: Double = 1.9091,
    val estimatedLegHitPct: Double,
    val evPercent: Double = 0.0,
    val archetype: LegArchetype = LegArchetype.CORE_VALUE,
    val catalystBadge: String? = null,
    val zeroBiasRationale: String,
    val isSniperVerified: Boolean = false,
    val sniperDeltaBadge: String? = null,
    val liveStateFactor: String,
    val historicalEfficiencyFactor: String,
    val externalWeatherRestFactor: String,
    val correlationNote: String? = null,
    val syntheticComparisonText: String? = null,
    val trapRiskScore: Int? = null,
    val hasBookmakerOdds: Boolean = true,
    val targetEntryBadge: String? = null,
    // V7 Grading, Calibration & 10-Book Sharp Consensus Metadata
    val legHash: String = "",
    val sportKey: String = "",
    val espnLeaguePath: String = "",
    val espnEventId: String = "",
    val commenceTimeIso: String = "",
    val commenceTimeMs: Long = 0L,
    val marketGroup: MarketGroup = MarketGroup.MATCH_WINNER,
    val selectionSide: SelectionSide = SelectionSide.HOME,
    val participantName: String = "",
    val numericLine: Double? = null,
    val bookmakerKey: String = "fanduel",
    val rawProb: Double = 0.5,
    val calibratedProb: Double = 0.5,
    val sharpConsensusProb: Double = 0.5,
    val bestAltBookKey: String? = null,
    val bestAltBookName: String? = null,
    val bestAltBookOdds: Int? = null,
    val bestAltBookLine: Double? = null,
    val bestLineBadge: String? = null,
    val hasSteamLag: Boolean = false,
    val opposingBestBookName: String? = null,
    val opposingBestAmericanOdds: Int? = null,
    val perBookLegDecimalOdds: Map<String, Double> = emptyMap()
) {
    fun computedLegHash(): String {
        if (legHash.isNotBlank()) return legHash
        val lineToken = numericLine?.let { line ->
            if (abs(line - line.roundToInt()) < 1e-6) line.roundToInt().toString()
            else String.format(java.util.Locale.US, "%.1f", line)
        } ?: "ML"
        val participantToken = participantName.trim().lowercase().replace(Regex("[^a-z0-9]+"), "_")
            .takeIf { it.isNotEmpty() && marketGroup == MarketGroup.PLAYER_PROP }
        return if (participantToken != null) {
            "${eventId}_${marketGroup.name}_${selectionSide.name}_${participantToken}_$lineToken"
        } else {
            "${eventId}_${marketGroup.name}_${selectionSide.name}_$lineToken"
        }
    }
}

@Serializable
data class CoverPlayOption(
    val optionId: String,
    val badgeTitle: String,
    val headlineLabel: String,
    val americanOddsLabel: String,
    val decimalOdds: Double,
    val simulatedWinPct: Double,
    val evPercent: Double,
    val trapRiskScore: Int,
    val legs: List<ComboLeg>,
    val whyShouldHit: String
) {
    fun totalPayoutUsd(stakeUsd: Int): Double = ((stakeUsd * decimalOdds) * 100.0).roundToInt() / 100.0
    fun netProfitUsd(stakeUsd: Int): Double = ((stakeUsd * (decimalOdds - 1.0)) * 100.0).roundToInt() / 100.0
}

@Serializable
data class SessionCoverPlan(
    val singleHighFloorLock: CoverPlayOption? = null,
    val twoLegAnchorDouble: CoverPlayOption? = null
)

@Serializable
data class RecommendedComboCard(
    val cardId: String,
    val title: String,
    val strategyTag: String,
    val legs: List<ComboLeg>,
    val combinedMultiplier: Double,
    val coinFlipBaselinePct: Double,
    val modelProjectedHitPct: Double,
    val edgeDeltaPct: Double,
    val evPercent: Double = 0.0,
    val correlationSummary: String,
    val whatChangedBanner: String? = null,
    val redTeamSummary: String? = null,
    val groundingSources: List<GroundingSource> = emptyList(),
    val isSniping: Boolean = false,
    val recommendedStakeUsd: Int? = null,
    val portfolioTier: PortfolioTab = PortfolioTab.FULL_SESSION_PLAN,
    val isBestAvailableFallback: Boolean = false,
    val isNegativeEvWarning: Boolean = false,
    val hasUnpricedModelLeans: Boolean = false,
    // V7 Copula, Kelly Log-Growth & Multi-Book Line Shopping
    val expectedLogGrowth: Double = 0.0,
    val quarterKellyFraction: Double = 0.0,
    val bestBookParlayBanner: String? = null,
    val hasSteamLagLeg: Boolean = false,
    val copulaMethodNote: String? = null
) {
    val americanOddsLabel: String
        get() = decimalToAmericanOdds(combinedMultiplier)

    fun projectedReturnUnits(allocatedUnits: Int, isBonusBet: Boolean = false): Int {
        return if (isBonusBet) {
            (allocatedUnits * (combinedMultiplier - 1.0)).roundToInt().coerceAtLeast(0)
        } else {
            (allocatedUnits * combinedMultiplier).roundToInt()
        }
    }

    fun projectedNetGainUnits(allocatedUnits: Int, totalSessionUnits: Int, isBonusBet: Boolean = false): Int {
        return if (isBonusBet) {
            projectedReturnUnits(allocatedUnits, isBonusBet = true)
        } else {
            projectedReturnUnits(allocatedUnits, isBonusBet = false) - totalSessionUnits
        }
    }

    fun bonusBetConversionEvUsd(bonusStakeUsd: Int): Double {
        val hitProb = (modelProjectedHitPct / 100.0).coerceIn(0.0005, 0.95)
        val netProfit = bonusStakeUsd * (combinedMultiplier - 1.0)
        return ((hitProb * netProfit) * 100.0).roundToInt() / 100.0
    }

    companion object {
        fun americanToDecimalOdds(americanOdds: Int): Double {
            return if (americanOdds >= 100) {
                1.0 + (americanOdds / 100.0)
            } else {
                val absVal = abs(americanOdds).coerceAtLeast(100)
                1.0 + (100.0 / absVal.toDouble())
            }
        }

        fun formatAmericanOdds(americanOdds: Int): String {
            return if (americanOdds > 0) "+$americanOdds" else americanOdds.toString()
        }

        fun decimalToAmericanOdds(decimalOdds: Double): String {
            if (decimalOdds >= 2.0) {
                val plus = ((decimalOdds - 1.0) * 100.0).roundToInt()
                return "+$plus"
            }
            val denom = (decimalOdds - 1.0).coerceAtLeast(0.05)
            val minus = (100.0 / denom).roundToInt()
            return "-$minus"
        }

        fun computePlayableTargetAmericanOdds(
            trueWinProb: Double,
            evBuffer: Double = 0.04
        ): Int {
            val safeProb = trueWinProb.coerceIn(0.08, 0.92)
            val targetDecimal = ((1.0 + evBuffer) / safeProb).coerceAtLeast(1.06)
            return if (targetDecimal >= 2.0) {
                ((targetDecimal - 1.0) * 100.0).roundToInt()
            } else {
                val minus = (100.0 / (targetDecimal - 1.0).coerceAtLeast(0.05)).roundToInt()
                -minus
            }
        }

        fun formatSignedUsd(value: Double): String {
            val rounded = value.roundToInt()
            return if (rounded >= 0) "+$$rounded" else "-$${abs(rounded)}"
        }

        fun formatSignedUsdCents(value: Double): String {
            return if (value >= 0.0) {
                String.format(java.util.Locale.US, "+$%.2f", value)
            } else {
                String.format(java.util.Locale.US, "-$%.2f", abs(value))
            }
        }

        fun formatSignedPct(value: Double): String {
            return if (value >= 0.0) {
                String.format(java.util.Locale.US, "+%.1f%%", value)
            } else {
                String.format(java.util.Locale.US, "%.1f%%", value)
            }
        }
    }
}

data class AppSettings(
    val enabledLeagues: Set<SportLeague> = SportLeague.phaseOneDefaults,
    val engineMode: EngineMode = EngineMode.MIXED_SGC_CROSS,
    val sessionSplit: SessionSplitConfig = SessionSplitConfig.DUAL_10U,
    val dailySniperBudget: Int = 6,
    val sniperCreditsUsedToday: Int = 0,
    val lastSniperRequestCost: Int = 0,
    val autoSniperEnabled: Boolean = false,
    val autoRefreshInterval: AutoRefreshInterval = AutoRefreshInterval.OFF,
    val notificationsEnabled: Boolean = true,
    val wifiNflArchiveEnabled: Boolean = true,
    val oddsApiKeyOverride: String = "",
    val oddsApiHeadersRemaining: Int? = null,
    val oddsApiHeadersUsed: Int? = null,
    val oddsApiHeadersLastCost: Int? = null,
    val aiDriveMode: AiDriveMode = AiDriveMode.FSD_SYNDICATE,
    val ludicrousExpiresAtMs: Long = 0L,
    val monthlyAiBudgetUsd: Int = 30,
    val manualDriveOverride: Boolean = false,
    val includeUnpricedModelLeans: Boolean = false
) {
    val sniperCreditsRemaining: Int
        get() = (dailySniperBudget - sniperCreditsUsedToday).coerceAtLeast(0)
}
