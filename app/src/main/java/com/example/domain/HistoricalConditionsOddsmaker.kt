package com.example.domain

import android.util.Log
import com.example.data.HistoricalStatsProvider
import com.example.data.HttpCacheFactory
import com.example.data.StadiumCoordinates
import com.example.data.local.ModelWeightsEntity
import com.example.data.local.ZeroBiasDao
import com.example.model.GameState
import com.example.model.LiveGameEvent
import com.example.model.SportLeague
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Random
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

enum class TennisSurface(val label: String, val baseServiceHoldProb: Double) {
    CLAY("Clay", 0.665),
    HARD("Hard", 0.735),
    GRASS("Grass", 0.805),
    INDOOR("Indoor Hard", 0.775)
}

data class TennisPlayerRating(
    val athleteId: String,
    val displayName: String,
    val rank: Int?,
    val points: Double?,
    val seasonWins: Int?,
    val seasonLosses: Int?,
    val recentGameDiffPerMatch: Double = 0.0
) {
    val hasVerifiedData: Boolean
        get() = (rank != null && rank in 1..1500) ||
            (points != null && points > 0.0) ||
            (seasonWins != null && seasonLosses != null && (seasonWins + seasonLosses) > 0)
}

data class TeamStandingMetrics(
    val teamId: String,
    val abbr: String,
    val displayName: String,
    val avgPtsFor: Float,
    val avgPtsAgainst: Float,
    val homeWinPct: Float?,
    val awayWinPct: Float?,
    val gamesPlayed: Int,
    val paceFactor: Float = 1.0f
)

data class HistoricalMatchupProjection(
    val predHomePts: Float,
    val predAwayPts: Float,
    val fairHomeSpread: Float,
    val fairTotal: Float,
    val trueHomeWinProb: Float,
    val trueHomeCoverProb: Float,
    val trueOverProb: Float,
    val scoringSigmaHome: Float,
    val scoringSigmaAway: Float,
    val recentFormDiff: Float,
    val seasonEffDiff: Float,
    val homeAltitudeEdge: Float,
    val restDiff: Float,
    val restAdvantageNote: String?,
    val injuryDiff: Float,
    val weatherCompressionPts: Float,
    val conditionsNote: String?,
    val dynamicTrapRiskScore: Int
)

/**
 * Historical + Conditions Probable Oddsmaker:
 * Replaces synthetic 12.2 / O/U 24.4 / 50-50 coin-flip defaults with real historical rankings,
 * efficiency splits, tournament surface physics, and Open-Meteo weather/altitude modifiers.
 * Strictly returns null if real historical stats/rankings cannot be resolved for BOTH competitors.
 */
class HistoricalConditionsOddsmaker(
    private val statsProvider: HistoricalStatsProvider,
    private val dao: ZeroBiasDao,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(14, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private const val TAG = "HistCondOddsmaker"
        private const val CACHE_TTL_12H_MS = 12L * 3600_000L
        private const val TENNIS_SIM_ITERATIONS = 10_000
    }

    private val fetchMutex = Mutex()
    private val tennisRankingsByLeague = ConcurrentHashMap<SportLeague, Pair<Long, Map<String, TennisPlayerRating>>>()
    private val athleteProfileCache = ConcurrentHashMap<String, Pair<Long, TennisPlayerRating?>>()
    private val teamStandingsCache = ConcurrentHashMap<SportLeague, Pair<Long, Map<String, TeamStandingMetrics>>>()
    private val teamStatsCache = ConcurrentHashMap<String, Pair<Long, TeamStandingMetrics?>>()

    suspend fun projectMatchup(
        event: LiveGameEvent,
        weights: ModelWeightsEntity,
        marketHomeSpread: Float?,
        marketTotal: Float?
    ): HistoricalMatchupProjection? = withContext(Dispatchers.IO) {
        if (event.sport == SportLeague.TENNIS_ATP || event.sport == SportLeague.TENNIS_WTA) {
            projectTennisMatchup(event, marketHomeSpread, marketTotal)
        } else {
            projectTeamSportMatchup(event, weights, marketHomeSpread, marketTotal)
        }
    }

    private suspend fun projectTennisMatchup(
        event: LiveGameEvent,
        marketHomeSpread: Float?,
        marketTotal: Float?
    ): HistoricalMatchupProjection? {
        val rankingsMap = ensureTennisRankingsLoaded(event.sport)

        val homePlayer = resolveTennisPlayer(
            league = event.sport,
            competitorId = event.homeCompetitorId,
            displayName = event.homeName,
            inlineRank = event.homeRank,
            recordStr = event.homeRecord,
            rankingsMap = rankingsMap
        )
        val awayPlayer = resolveTennisPlayer(
            league = event.sport,
            competitorId = event.awayCompetitorId,
            displayName = event.awayName,
            inlineRank = event.awayRank,
            recordStr = event.awayRecord,
            rankingsMap = rankingsMap
        )

        // Strict Exclusion Rule: If real rankings/points/records cannot be resolved for BOTH players, exclude completely!
        if (homePlayer == null || awayPlayer == null || !homePlayer.hasVerifiedData || !awayPlayer.hasVerifiedData) {
            return null
        }

        val surface = inferTennisSurface(event)
        val isWta = event.sport == SportLeague.TENNIS_WTA
        val baseTourHold = if (isWta) surface.baseServiceHoldProb - 0.085 else surface.baseServiceHoldProb

        val homeElo = computeTennisElo(homePlayer)
        val awayElo = computeTennisElo(awayPlayer)
        val eloDiff = (homeElo - awayElo).coerceIn(-480.0, 480.0)
        val rawLogEloHomeProb = 1.0 / (1.0 + 10.0.pow(-eloDiff / 400.0))

        // Open-Meteo Outdoor Conditions & Altitude Modifiers
        val tempF = event.weather?.temperatureF
        val windMph = event.weather?.windSpeedMph ?: 0.0
        val gustsMph = event.weather?.windGustsMph ?: 0.0
        val precipIn = event.weather?.precipitationIn ?: 0.0
        val geo = StadiumCoordinates.resolve(event.venueCity)
        val altitudeFt = geo?.altitudeFeet ?: 0

        var holdShiftShared = 0.0
        var eloSurfaceScale = 1.0
        val conditionNotes = mutableListOf<String>()
        conditionNotes.add("${surface.label} Court")

        if (!event.isIndoor) {
            // 80°F+ heat on clay boosts topspin bounce and clay-specialist margin
            if (surface == TennisSurface.CLAY && tempF != null && tempF >= 80.0) {
                eloSurfaceScale += 0.08
                holdShiftShared += 0.012
                conditionNotes.add("${tempF.roundToInt()}°F Hot Clay Topspin Bounce")
            } else if (tempF != null && tempF >= 86.0) {
                holdShiftShared -= 0.010
                conditionNotes.add("${tempF.roundToInt()}°F Heat Endurance Factor")
            }

            // Winds >= 12 mph reduce tennis service hold % and increase break variance
            val effectiveWind = max(windMph, gustsMph * 0.72)
            if (effectiveWind >= 12.0) {
                val windDrop = ((effectiveWind - 10.0) * 0.0042).coerceIn(0.015, 0.060)
                holdShiftShared -= windDrop
                eloSurfaceScale -= 0.06
                conditionNotes.add("${windMph.roundToInt()} mph Wind Service Hold Compression")
            }
            if (precipIn > 0.02) {
                holdShiftShared -= 0.015
                conditionNotes.add("Heavy Damp Conditions")
            }
        }

        if (altitudeFt >= 2000) {
            val altBoost = ((altitudeFt - 1500) / 1000.0 * 0.008).coerceIn(0.006, 0.038)
            holdShiftShared += altBoost
            conditionNotes.add("${altitudeFt}ft High-Altitude Fast Serve")
        }

        // Convert Elo gap + surface + conditions into player-specific service game hold probabilities
        val scaledEloGap = eloDiff * eloSurfaceScale
        val skillHoldDelta = (scaledEloGap / 400.0) * (if (surface == TennisSurface.CLAY) 0.082 else 0.072)
        val homeFormBoost = (homePlayer.recentGameDiffPerMatch - awayPlayer.recentGameDiffPerMatch) * 0.005

        val homeHoldProb = (baseTourHold + holdShiftShared + skillHoldDelta + homeFormBoost).coerceIn(0.42, 0.92)
        val awayHoldProb = (baseTourHold + holdShiftShared - skillHoldDelta - homeFormBoost).coerceIn(0.42, 0.92)

        // 10,000-iteration Best-of-3 Set Simulation for exact game spread, total games, and match win %
        val rng = Random(event.eventId.hashCode().toLong() xor (homePlayer.displayName.hashCode().toLong() * 31L))
        var homeMatchWins = 0
        var totalHomeGamesSum = 0L
        var totalAwayGamesSum = 0L
        var homeSpreadCovers = 0
        var spreadPushes = 0
        var totalOvers = 0
        var totalPushes = 0

        val gameMargins = IntArray(TENNIS_SIM_ITERATIONS)
        val gameTotals = IntArray(TENNIS_SIM_ITERATIONS)

        for (iter in 0 until TENNIS_SIM_ITERATIONS) {
            var hSets = 0
            var aSets = 0
            var hMatchGames = 0
            var aMatchGames = 0
            var homeServesNext = (iter % 2 == 0)

            while (hSets < 2 && aSets < 2) {
                var hGames = 0
                var aGames = 0
                while (true) {
                    if (hGames == 6 && aGames == 6) {
                        // Tiebreak weighted by service hold edge
                        val tbHomeProb = (0.50 + (homeHoldProb - awayHoldProb) * 1.15).coerceIn(0.22, 0.78)
                        if (rng.nextDouble() < tbHomeProb) hGames++ else aGames++
                        homeServesNext = !homeServesNext
                        break
                    }
                    if ((hGames >= 6 || aGames >= 6) && abs(hGames - aGames) >= 2) {
                        break
                    }
                    val serverHold = if (homeServesNext) homeHoldProb else awayHoldProb
                    val serverWon = rng.nextDouble() < serverHold
                    if (homeServesNext) {
                        if (serverWon) hGames++ else aGames++
                    } else {
                        if (serverWon) aGames++ else hGames++
                    }
                    homeServesNext = !homeServesNext
                }
                hMatchGames += hGames
                aMatchGames += aGames
                if (hGames > aGames) hSets++ else aSets++
            }

            if (hSets > aSets) homeMatchWins++
            totalHomeGamesSum += hMatchGames
            totalAwayGamesSum += aMatchGames
            gameMargins[iter] = hMatchGames - aMatchGames
            gameTotals[iter] = hMatchGames + aMatchGames
        }

        val meanHomeGames = (totalHomeGamesSum.toDouble() / TENNIS_SIM_ITERATIONS).toFloat()
        val meanAwayGames = (totalAwayGamesSum.toDouble() / TENNIS_SIM_ITERATIONS).toFloat()

        // Blend simulated match win % with analytical log-ranking Elo prior for rock-solid calibration
        val simWinProb = homeMatchWins.toDouble() / TENNIS_SIM_ITERATIONS.toDouble()
        val blendedHomeWinProb = (simWinProb * 0.65 + rawLogEloHomeProb * 0.35).coerceIn(0.07, 0.93).toFloat()

        val fairSpread = roundHalf(-(meanHomeGames - meanAwayGames))
        val fairTotalGames = roundHalf(meanHomeGames + meanAwayGames)

        val evalSpread = marketHomeSpread ?: fairSpread
        val evalTotal = marketTotal ?: fairTotalGames

        for (iter in 0 until TENNIS_SIM_ITERATIONS) {
            val spDiff = gameMargins[iter].toFloat() + evalSpread
            when {
                abs(spDiff) < 0.01f -> spreadPushes++
                spDiff > 0f -> homeSpreadCovers++
            }
            val totDiff = gameTotals[iter].toFloat() - evalTotal
            when {
                abs(totDiff) < 0.01f -> totalPushes++
                totDiff > 0f -> totalOvers++
            }
        }

        val validSp = (TENNIS_SIM_ITERATIONS - spreadPushes).coerceAtLeast(1)
        val validTot = (TENNIS_SIM_ITERATIONS - totalPushes).coerceAtLeast(1)
        val coverProb = (homeSpreadCovers.toFloat() / validSp.toFloat()).coerceIn(0.18f, 0.82f)
        val overProb = (totalOvers.toFloat() / validTot.toFloat()).coerceIn(0.18f, 0.82f)

        // Dynamic Trap Risk based on data depth, wind volatility, and ranking proximity
        var dynamicTrap = 11
        if (homePlayer.rank == null || awayPlayer.rank == null) dynamicTrap += 7
        if ((homePlayer.rank ?: 200) > 150 || (awayPlayer.rank ?: 200) > 150) dynamicTrap += 5
        if (windMph >= 14.0) dynamicTrap += 6
        if (abs(eloDiff) < 35.0) dynamicTrap += 4

        val rankBadgeHome = homePlayer.rank?.let { "#$it" } ?: "${homePlayer.seasonWins}-${homePlayer.seasonLosses}"
        val rankBadgeAway = awayPlayer.rank?.let { "#$it" } ?: "${awayPlayer.seasonWins}-${awayPlayer.seasonLosses}"
        conditionNotes.add(0, "Rankings $rankBadgeAway vs $rankBadgeHome")

        return HistoricalMatchupProjection(
            predHomePts = round1(meanHomeGames),
            predAwayPts = round1(meanAwayGames),
            fairHomeSpread = fairSpread,
            fairTotal = fairTotalGames,
            trueHomeWinProb = blendedHomeWinProb,
            trueHomeCoverProb = coverProb,
            trueOverProb = overProb,
            scoringSigmaHome = 2.7f,
            scoringSigmaAway = 2.7f,
            recentFormDiff = (homePlayer.recentGameDiffPerMatch - awayPlayer.recentGameDiffPerMatch).toFloat(),
            seasonEffDiff = (eloDiff / 50.0).toFloat(),
            homeAltitudeEdge = if (altitudeFt >= 2000) 0.4f else 0f,
            restDiff = 0f,
            restAdvantageNote = null,
            injuryDiff = 0f,
            weatherCompressionPts = holdShiftShared.toFloat() * 10f,
            conditionsNote = conditionNotes.joinToString(" • "),
            dynamicTrapRiskScore = dynamicTrap.coerceIn(8, 38)
        )
    }

    private suspend fun projectTeamSportMatchup(
        event: LiveGameEvent,
        weights: ModelWeightsEntity,
        marketHomeSpread: Float?,
        marketTotal: Float?
    ): HistoricalMatchupProjection? {
        val isRoomSupported = event.sport in statsProvider.supportedLeagues
        val homeProf = if (isRoomSupported) statsProvider.getTeamProfile(event.sport, event.homeAbbr) else null
        val awayProf = if (isRoomSupported) statsProvider.getTeamProfile(event.sport, event.awayAbbr) else null

        val hasDeepRoomProfiles = homeProf != null && awayProf != null &&
            homeProf.gamesSampled >= 2 && awayProf.gamesSampled >= 2

        val homeStanding = if (!hasDeepRoomProfiles) resolveTeamStandingMetrics(event.sport, event.homeCompetitorId, event.homeAbbr, event.homeName) else null
        val awayStanding = if (!hasDeepRoomProfiles) resolveTeamStandingMetrics(event.sport, event.awayCompetitorId, event.awayAbbr, event.awayName) else null

        val homeRecWinPct = parseRecordWinPct(event.homeRecord)
        val awayRecWinPct = parseRecordWinPct(event.awayRecord)

        val hasPredictorOrMarketAnchor = event.homeWinPredictorPct != null ||
            event.hasAnyLiveBookmakerOdds ||
            marketHomeSpread != null ||
            marketTotal != null

        val homeHasRealStats = (homeProf != null && homeProf.gamesSampled >= 1) ||
            (homeStanding != null && homeStanding.gamesPlayed >= 1) ||
            homeRecWinPct != null ||
            event.homeRank != null ||
            hasPredictorOrMarketAnchor
        val awayHasRealStats = (awayProf != null && awayProf.gamesSampled >= 1) ||
            (awayStanding != null && awayStanding.gamesPlayed >= 1) ||
            awayRecWinPct != null ||
            event.awayRank != null ||
            hasPredictorOrMarketAnchor

        // Strict Exclusion Rule: Never guess 50/50 when real historical stats/records/anchors are missing for either team
        if (!homeHasRealStats || !awayHasRealStats) {
            return null
        }

        val leagueBase = baseScoringForTeamSport(event.sport)
        val hRec = homeRecWinPct ?: homeStanding?.homeWinPct ?: event.homeRank?.let { (0.82f - it * 0.01f).coerceIn(0.52f, 0.85f) } ?: 0.5f
        val aRec = awayRecWinPct ?: awayStanding?.awayWinPct ?: event.awayRank?.let { (0.82f - it * 0.01f).coerceIn(0.52f, 0.85f) } ?: 0.5f

        val hSeasonS = when {
            homeProf != null && homeProf.seasonPtsScored > 0f -> homeProf.seasonPtsScored
            homeStanding != null && homeStanding.avgPtsFor > 0f -> homeStanding.avgPtsFor
            marketTotal != null -> (marketTotal * 0.5f) - ((marketHomeSpread ?: 0f) * 0.5f)
            else -> leagueBase.meanPtsPerTeam + (hRec - 0.5f) * leagueBase.recordSpreadScale * 0.55f
        }
        val hSeasonA = when {
            homeProf != null && homeProf.seasonPtsAllowed > 0f -> homeProf.seasonPtsAllowed
            homeStanding != null && homeStanding.avgPtsAgainst > 0f -> homeStanding.avgPtsAgainst
            marketTotal != null -> (marketTotal * 0.5f) + ((marketHomeSpread ?: 0f) * 0.5f)
            else -> leagueBase.meanPtsPerTeam - (hRec - 0.5f) * leagueBase.recordSpreadScale * 0.55f
        }
        val aSeasonS = when {
            awayProf != null && awayProf.seasonPtsScored > 0f -> awayProf.seasonPtsScored
            awayStanding != null && awayStanding.avgPtsFor > 0f -> awayStanding.avgPtsFor
            marketTotal != null -> (marketTotal * 0.5f) + ((marketHomeSpread ?: 0f) * 0.5f)
            else -> leagueBase.meanPtsPerTeam + (aRec - 0.5f) * leagueBase.recordSpreadScale * 0.55f
        }
        val aSeasonA = when {
            awayProf != null && awayProf.seasonPtsAllowed > 0f -> awayProf.seasonPtsAllowed
            awayStanding != null && awayStanding.avgPtsAgainst > 0f -> awayStanding.avgPtsAgainst
            marketTotal != null -> (marketTotal * 0.5f) - ((marketHomeSpread ?: 0f) * 0.5f)
            else -> leagueBase.meanPtsPerTeam - (aRec - 0.5f) * leagueBase.recordSpreadScale * 0.55f
        }

        val hRecent = if (homeProf != null && homeProf.gamesSampled >= 2) {
            homeProf.ewmaL3Scored * 0.30f + homeProf.ewmaL5Scored * 0.40f + homeProf.ewmaL10Scored * 0.30f
        } else hSeasonS
        val aRecent = if (awayProf != null && awayProf.gamesSampled >= 2) {
            awayProf.ewmaL3Scored * 0.30f + awayProf.ewmaL5Scored * 0.40f + awayProf.ewmaL10Scored * 0.30f
        } else aSeasonS

        val recentFormDiff = ((hRecent - hSeasonS) - (aRecent - aSeasonS)) * 0.45f
        val homeNetPts = hSeasonS - hSeasonA
        val awayNetPts = aSeasonS - aSeasonA

        // Home/Away split adjustment when ESPN standings splits are available
        val splitEdgePts = run {
            val hHomeSplit = homeStanding?.homeWinPct
            val aAwaySplit = awayStanding?.awayWinPct
            if (hHomeSplit != null && aAwaySplit != null) {
                ((hHomeSplit - aAwaySplit) - (hRec - aRec)).coerceIn(-0.25f, 0.25f) * (leagueBase.recordSpreadScale * 0.35f)
            } else 0f
        }

        val espnPredMargin = event.homeWinPredictorPct?.let { pct ->
            ((pct.toFloat() - 50f) / 50f) * (leagueBase.stdDevPerTeam * 1.15f) - leagueBase.homeAdvantagePts
        }

        val seasonEffDiff = if (hasDeepRoomProfiles) {
            val roomDiff = (((homeProf!!.oppAdjOffEff + homeProf.oppAdjDefEff) - (awayProf!!.oppAdjOffEff + awayProf.oppAdjDefEff)) * 0.50f)
            if (espnPredMargin != null) roomDiff * 0.72f + espnPredMargin * 0.28f else roomDiff
        } else {
            val netRatingDiff = (homeNetPts - awayNetPts) * 0.52f + splitEdgePts
            when {
                espnPredMargin != null && abs(netRatingDiff) > 0.05f -> espnPredMargin * 0.45f + netRatingDiff * 0.55f
                espnPredMargin != null -> espnPredMargin
                else -> netRatingDiff
            }
        }

        // Venue Altitude + Home Court/Field Advantage
        val geo = StadiumCoordinates.resolve(event.venueCity)
        val venueAltitudeFt = geo?.altitudeFeet ?: 0
        val computedAltBonus = when {
            homeProf != null && homeProf.altitudeBonus > 0f -> homeProf.altitudeBonus
            venueAltitudeFt >= 4000 -> if (event.sport == SportLeague.NBA || event.sport == SportLeague.NCAAB) 1.6f else 1.2f
            else -> 0f
        }
        val homeAltEdge = (homeProf?.homeCourtDelta ?: leagueBase.homeAdvantagePts) + computedAltBonus

        val (restDiff, restNote) = computeRestAdvantage(event, homeProf?.restPenaltyCurve, awayProf?.restPenaltyCurve)
        val injuryDiff = if (hasDeepRoomProfiles) {
            awayProf!!.starterOutPenaltyPts - homeProf!!.starterOutPenaltyPts
        } else {
            computeScratchAdvantage(event)
        }

        // Open-Meteo Outdoor Weather Modifiers (Football Wind >= 12 mph, Precipitation, Heat, MLB Wind/Temp)
        val tempF = event.weather?.temperatureF?.toFloat()
        val windMph = (event.weather?.windSpeedMph ?: 0.0).toFloat()
        val gustsMph = (event.weather?.windGustsMph ?: 0.0).toFloat()
        val precipIn = (event.weather?.precipitationIn ?: 0.0).toFloat()
        val condNotes = mutableListOf<String>()

        val weatherTotalDrag = if (!event.isIndoor) {
            when (event.sport) {
                SportLeague.NFL, SportLeague.NCAAF -> {
                    val effWind = max(windMph, gustsMph * 0.70f)
                    val windDrag = if (effWind >= 12f) (effWind - 10f) * 0.32f else 0f
                    val rainDrag = if (precipIn > 0.02f) 2.2f else 0f
                    val coldDrag = if (tempF != null && tempF <= 25f) 1.1f else 0f
                    if (effWind >= 12f) condNotes.add("${windMph.roundToInt()} mph Wind Passing/FG Compression")
                    if (precipIn > 0.02f) condNotes.add("Wet Turf Scoring Drag")
                    -(windDrag + rainDrag + coldDrag)
                }
                SportLeague.MLB -> {
                    val heatLift = if (tempF != null && tempF >= 82f) {
                        condNotes.add("${tempF.roundToInt()}°F Warm Ball Carry")
                        0.45f
                    } else 0f
                    val altCoorsLift = if (venueAltitudeFt >= 4500) {
                        condNotes.add("${venueAltitudeFt}ft High-Altitude Carry")
                        1.35f
                    } else 0f
                    heatLift + altCoorsLift
                }
                else -> 0f
            }
        } else 0f

        if (venueAltitudeFt >= 4000 && condNotes.none { it.contains("Altitude") }) {
            condNotes.add("${venueAltitudeFt}ft Altitude Home Edge")
        }

        val (h2hMarginAdj, h2hTotalAdj) = if (isRoomSupported) {
            statsProvider.getHeadToHeadMarginAdjust(event.sport, event.homeAbbr, event.awayAbbr)
        } else {
            0f to 0f
        }

        val paceMult = ((homeStanding?.paceFactor ?: 1f) + (awayStanding?.paceFactor ?: 1f)) * 0.5f
        val rawExpectedTotal = (((hSeasonS + aSeasonA) * 0.5f + (aSeasonS + hSeasonA) * 0.5f) * paceMult) +
            ((hRecent - hSeasonS) + (aRecent - aSeasonS)) * 0.30f * weights.wEwmaRecent +
            weatherTotalDrag * weights.wWeather +
            h2hTotalAdj +
            weights.biasTotalPts

        val rawExpectedHomeMargin =
            seasonEffDiff * weights.wSeasonEff +
                recentFormDiff * weights.wEwmaRecent +
                homeAltEdge * weights.wHomeAltitude +
                restDiff * weights.wRestFatigue +
                injuryDiff * weights.wInjury +
                h2hMarginAdj +
                weights.biasHomePts

        val maxPeriods = when (event.sport) {
            SportLeague.NCAAB -> 2f
            SportLeague.NHL -> 3f
            SportLeague.MLB -> 9f
            else -> 4f
        }
        val (predHomePts, predAwayPts) = if (event.state == GameState.IN && event.period >= 1) {
            val frac = (event.period.coerceAtMost(maxPeriods.toInt()) / maxPeriods).coerceIn(0.15f, 0.85f)
            val remFrac = 1f - frac
            val projH = event.homeScore + ((rawExpectedTotal + rawExpectedHomeMargin) * 0.5f) * remFrac
            val projA = event.awayScore + ((rawExpectedTotal - rawExpectedHomeMargin) * 0.5f) * remFrac
            projH to projA
        } else {
            val hPts = max(0.5f, (rawExpectedTotal + rawExpectedHomeMargin) * 0.5f)
            val aPts = max(0.5f, (rawExpectedTotal - rawExpectedHomeMargin) * 0.5f)
            hPts to aPts
        }

        val fairSpread = if (event.sport == SportLeague.NHL || event.sport == SportLeague.MLB) {
            if (predHomePts >= predAwayPts) -1.5f else 1.5f
        } else {
            roundHalf(-(predHomePts - predAwayPts))
        }
        val fairTotal = roundHalf(predHomePts + predAwayPts)

        val hSigma = (homeProf?.scoringSigma ?: leagueBase.stdDevPerTeam) * weights.sigmaScale
        val aSigma = (awayProf?.scoringSigma ?: leagueBase.stdDevPerTeam) * weights.sigmaScale

        var dynamicTrap = if (hasDeepRoomProfiles) 11 else 16
        if (!event.isIndoor && windMph >= 15f) dynamicTrap += 5
        if (event.injuryScratchNotes.size >= 3) dynamicTrap += 4
        if (event.state == GameState.IN && abs(event.scoreDiff) >= 14) dynamicTrap += 9
        if ((event.sport == SportLeague.NFL || event.sport == SportLeague.NCAAF) && marketHomeSpread != null) {
            val absSp = abs(marketHomeSpread)
            if (absSp in 2.6f..2.9f || absSp in 6.6f..6.9f) dynamicTrap += 5
        }

        return HistoricalMatchupProjection(
            predHomePts = round1(predHomePts),
            predAwayPts = round1(predAwayPts),
            fairHomeSpread = fairSpread,
            fairTotal = fairTotal,
            trueHomeWinProb = 0.5f, // Computed precisely by 10,000 Monte Carlo runs in SyntheticOddsmakerEngine
            trueHomeCoverProb = 0.5f,
            trueOverProb = 0.5f,
            scoringSigmaHome = hSigma,
            scoringSigmaAway = aSigma,
            recentFormDiff = recentFormDiff,
            seasonEffDiff = seasonEffDiff,
            homeAltitudeEdge = homeAltEdge,
            restDiff = restDiff,
            restAdvantageNote = restNote,
            injuryDiff = injuryDiff,
            weatherCompressionPts = weatherTotalDrag,
            conditionsNote = condNotes.takeIf { it.isNotEmpty() }?.joinToString(" • "),
            dynamicTrapRiskScore = dynamicTrap.coerceIn(8, 40)
        )
    }

    private suspend fun ensureTennisRankingsLoaded(league: SportLeague): Map<String, TennisPlayerRating> {
        val now = System.currentTimeMillis()
        tennisRankingsByLeague[league]?.let { (ts, map) ->
            if (now - ts < CACHE_TTL_12H_MS && map.isNotEmpty()) return map
        }

        return fetchMutex.withLock {
            tennisRankingsByLeague[league]?.let { (ts, map) ->
                if (now - ts < CACHE_TTL_12H_MS && map.isNotEmpty()) return@withLock map
            }

            val url = "https://site.api.espn.com/apis/site/v2/sports/tennis/${league.leaguePath}/rankings"
            val parsed = mutableMapOf<String, TennisPlayerRating>()
            try {
                val res = HttpCacheFactory.executeGzipGet(httpClient, url)
                if (res.statusCode in 200..299 && !res.bodyText.isNullOrBlank()) {
                    val root = JSONObject(res.bodyText)
                    val rankingsArr = root.optJSONArray("rankings") ?: JSONArray()
                    for (r in 0 until rankingsArr.length()) {
                        val rankGroup = rankingsArr.optJSONObject(r) ?: continue
                        val ranks = rankGroup.optJSONArray("ranks") ?: continue
                        for (i in 0 until ranks.length()) {
                            val entry = ranks.optJSONObject(i) ?: continue
                            val curRank = entry.optInt("current", 0).takeIf { it > 0 }
                            val pts = entry.optDouble("points", Double.NaN).takeIf { !it.isNaN() && it > 0.0 }
                            val ath = entry.optJSONObject("athlete") ?: continue
                            val aid = ath.optString("id").trim()
                            val dName = ath.optString("displayName")
                                .ifBlank { ath.optString("fullName") }
                                .ifBlank { ath.optString("shortname") }
                                .trim()
                            if (dName.isBlank()) continue
                            val recSummary = entry.optString("recordSummary")
                                .ifBlank { ath.optString("record") }
                            val (w, l) = parseWinsLosses(recSummary)
                            val rating = TennisPlayerRating(
                                athleteId = aid,
                                displayName = dName,
                                rank = curRank,
                                points = pts,
                                seasonWins = w,
                                seasonLosses = l
                            )
                            if (aid.isNotBlank()) parsed["id:$aid"] = rating
                            parsed["name:${normalizeKey(dName)}"] = rating
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Tennis rankings fetch skipped for ${league.shortBadge}: ${e.message}")
            }

            if (parsed.isNotEmpty()) {
                tennisRankingsByLeague[league] = now to parsed
            }
            parsed
        }
    }

    private fun resolveTennisPlayer(
        league: SportLeague,
        competitorId: String,
        displayName: String,
        inlineRank: Int?,
        recordStr: String,
        rankingsMap: Map<String, TennisPlayerRating>
    ): TennisPlayerRating? {
        val (recW, recL) = parseWinsLosses(recordStr)
        val fromId = if (competitorId.isNotBlank()) rankingsMap["id:$competitorId"] else null
        val normName = normalizeKey(displayName)
        val fromName = rankingsMap["name:$normName"] ?: rankingsMap.entries.firstOrNull { (k, _) ->
            k.startsWith("name:") && (k.removePrefix("name:").endsWith(normName.takeLast(8)) &&
                k.removePrefix("name:").take(4) == normName.take(4))
        }?.value

        val matched = fromId ?: fromName
        if (matched != null) {
            val mergedW = recW ?: matched.seasonWins
            val mergedL = recL ?: matched.seasonLosses
            val formDiff = if (mergedW != null && mergedL != null && (mergedW + mergedL) > 0) {
                val pct = mergedW.toDouble() / (mergedW + mergedL).toDouble()
                (pct - 0.50) * 4.5
            } else 0.0
            return matched.copy(
                rank = inlineRank?.takeIf { it in 1..1500 } ?: matched.rank,
                seasonWins = mergedW,
                seasonLosses = mergedL,
                recentGameDiffPerMatch = formDiff
            )
        }

        // Fallback 2: Fetch ESPN public athlete overview when Challenger player is outside cached top rankings
        if (competitorId.isNotBlank()) {
            val now = System.currentTimeMillis()
            val cacheKey = "${league.leaguePath}:$competitorId"
            val cached = athleteProfileCache[cacheKey]
            val fetched = if (cached != null && now - cached.first < CACHE_TTL_12H_MS) {
                cached.second
            } else {
                val prof = fetchTennisAthleteOverview(league, competitorId, displayName)
                athleteProfileCache[cacheKey] = now to prof
                prof
            }
            if (fetched != null && fetched.hasVerifiedData) {
                return fetched.copy(
                    rank = inlineRank?.takeIf { it in 1..1500 } ?: fetched.rank,
                    seasonWins = recW ?: fetched.seasonWins,
                    seasonLosses = recL ?: fetched.seasonLosses
                )
            }
        }

        // Fallback 3: Inline tournament rank or verified season match record from scoreboard
        val validRank = inlineRank?.takeIf { it in 1..1500 }
        if (validRank != null || (recW != null && recL != null && (recW + recL) >= 2)) {
            val formDiff = if (recW != null && recL != null && (recW + recL) > 0) {
                ((recW.toDouble() / (recW + recL).toDouble()) - 0.50) * 4.5
            } else 0.0
            return TennisPlayerRating(
                athleteId = competitorId,
                displayName = displayName,
                rank = validRank,
                points = null,
                seasonWins = recW,
                seasonLosses = recL,
                recentGameDiffPerMatch = formDiff
            )
        }

        return null
    }

    private fun fetchTennisAthleteOverview(
        league: SportLeague,
        athleteId: String,
        fallbackName: String
    ): TennisPlayerRating? {
        val url = "https://site.web.api.espn.com/apis/common/v3/sports/tennis/${league.leaguePath}/athletes/$athleteId"
        return try {
            val res = HttpCacheFactory.executeGzipGet(httpClient, url)
            if (res.statusCode !in 200..299 || res.bodyText.isNullOrBlank()) return null
            val root = JSONObject(res.bodyText)
            val ath = root.optJSONObject("athlete") ?: root
            val rankText = ath.optString("rank").replace(Regex("[^0-9]"), "")
            val parsedRank = rankText.toIntOrNull()?.takeIf { it in 1..1500 }

            var wins: Int? = null
            var losses: Int? = null
            val statsSummary = ath.optJSONObject("statsSummary")?.optJSONArray("statistics")
            if (statsSummary != null) {
                for (i in 0 until statsSummary.length()) {
                    val st = statsSummary.optJSONObject(i) ?: continue
                    val nm = st.optString("name").lowercase(Locale.US)
                    val dv = st.optString("displayValue")
                    if (nm.contains("record") || dv.contains("-")) {
                        val (w, l) = parseWinsLosses(dv)
                        if (w != null && l != null) {
                            wins = w
                            losses = l
                            break
                        }
                    }
                }
            }
            TennisPlayerRating(
                athleteId = athleteId,
                displayName = ath.optString("displayName").ifBlank { fallbackName },
                rank = parsedRank,
                points = null,
                seasonWins = wins,
                seasonLosses = losses
            ).takeIf { it.hasVerifiedData }
        } catch (_: Exception) {
            null
        }
    }

    private fun computeTennisElo(player: TennisPlayerRating): Double {
        // Log-ranking Elo curve calibrated to ATP/WTA match win rates (#1 ~ 2150, #10 ~ 1910, #50 ~ 1745, #150 ~ 1630, #350 ~ 1540)
        val rankElo = player.rank?.let { r ->
            2150.0 - 104.0 * ln(r.coerceIn(1, 1500).toDouble())
        }
        val pointsElo = player.points?.takeIf { it > 15.0 }?.let { pts ->
            1280.0 + 96.0 * ln(pts)
        }
        val recordDelta = if (player.seasonWins != null && player.seasonLosses != null &&
            (player.seasonWins + player.seasonLosses) >= 3
        ) {
            val total = (player.seasonWins + player.seasonLosses).toDouble()
            val winPct = (player.seasonWins.toDouble() / total).coerceIn(0.15, 0.88)
            val sampleWeight = (total / 18.0).coerceAtMost(1.0)
            (winPct - 0.50) * 260.0 * sampleWeight
        } else 0.0

        val base = when {
            rankElo != null && pointsElo != null -> rankElo * 0.72 + pointsElo * 0.28
            rankElo != null -> rankElo
            pointsElo != null -> pointsElo
            else -> 1620.0
        }
        return base + recordDelta
    }

    private fun inferTennisSurface(event: LiveGameEvent): TennisSurface {
        if (event.isIndoor) return TennisSurface.INDOOR
        val combined = "${event.surfaceType} ${event.venueName} ${event.venueCity}".lowercase(Locale.US)
        return when {
            combined.contains("clay") ||
                combined.contains("terre") ||
                combined.contains("roland") ||
                combined.contains("madrid") ||
                combined.contains("rome") ||
                combined.contains("barcelona") ||
                combined.contains("monte carlo") ||
                combined.contains("charleston") ||
                combined.contains("buenos aires") ||
                combined.contains("santiago") ||
                combined.contains("bogota") ||
                combined.contains("parma") ||
                combined.contains("oeiras") ||
                combined.contains("antalya") -> TennisSurface.CLAY
            combined.contains("grass") ||
                combined.contains("wimbledon") ||
                combined.contains("halle") ||
                combined.contains("queen") ||
                combined.contains("eastbourne") ||
                combined.contains("mallorca") -> TennisSurface.GRASS
            combined.contains("indoor") -> TennisSurface.INDOOR
            else -> TennisSurface.HARD
        }
    }

    private suspend fun resolveTeamStandingMetrics(
        league: SportLeague,
        teamId: String,
        abbr: String,
        displayName: String
    ): TeamStandingMetrics? {
        val standingsMap = ensureLeagueStandingsLoaded(league)
        standingsMap["id:$teamId"]?.let { return it }
        standingsMap["abbr:${abbr.uppercase(Locale.US)}"]?.let { return it }
        standingsMap["name:${normalizeKey(displayName)}"]?.let { return it }

        if (teamId.isNotBlank()) {
            val now = System.currentTimeMillis()
            val key = "${league.name}:$teamId"
            teamStatsCache[key]?.let { (ts, cached) ->
                if (now - ts < CACHE_TTL_12H_MS) return cached
            }
            val fetched = fetchSingleTeamStatistics(league, teamId, abbr, displayName)
            teamStatsCache[key] = now to fetched
            return fetched
        }
        return null
    }

    private suspend fun ensureLeagueStandingsLoaded(league: SportLeague): Map<String, TeamStandingMetrics> {
        val now = System.currentTimeMillis()
        teamStandingsCache[league]?.let { (ts, map) ->
            if (now - ts < CACHE_TTL_12H_MS && map.isNotEmpty()) return map
        }

        return fetchMutex.withLock {
            teamStandingsCache[league]?.let { (ts, map) ->
                if (now - ts < CACHE_TTL_12H_MS && map.isNotEmpty()) return@withLock map
            }
            val url = "https://site.api.espn.com/apis/v2/sports/${league.sportPath}/${league.leaguePath}/standings"
            val out = mutableMapOf<String, TeamStandingMetrics>()
            try {
                val res = HttpCacheFactory.executeGzipGet(httpClient, url)
                if (res.statusCode in 200..299 && !res.bodyText.isNullOrBlank()) {
                    val root = JSONObject(res.bodyText)
                    extractStandingsEntriesRecursive(root, league, out)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Standings fetch skipped for ${league.shortBadge}: ${e.message}")
            }
            if (out.isNotEmpty()) {
                teamStandingsCache[league] = now to out
            }
            out
        }
    }

    private fun extractStandingsEntriesRecursive(
        node: JSONObject,
        league: SportLeague,
        out: MutableMap<String, TeamStandingMetrics>
    ) {
        node.optJSONObject("standings")?.optJSONArray("entries")?.let { entries ->
            for (i in 0 until entries.length()) {
                val entry = entries.optJSONObject(i) ?: continue
                parseStandingEntry(entry, league)?.let { m ->
                    if (m.teamId.isNotBlank()) out["id:${m.teamId}"] = m
                    if (m.abbr.isNotBlank()) out["abbr:${m.abbr.uppercase(Locale.US)}"] = m
                    if (m.displayName.isNotBlank()) out["name:${normalizeKey(m.displayName)}"] = m
                }
            }
        }
        val children = node.optJSONArray("children") ?: return
        for (c in 0 until children.length()) {
            val child = children.optJSONObject(c) ?: continue
            extractStandingsEntriesRecursive(child, league, out)
        }
    }

    internal fun parseStandingEntry(entry: JSONObject, league: SportLeague): TeamStandingMetrics? {
        val team = entry.optJSONObject("team") ?: return null
        val tid = team.optString("id").trim()
        val abbr = team.optString("abbreviation").trim()
        val dName = team.optString("displayName").ifBlank { team.optString("name") }.trim()
        val stats = entry.optJSONArray("stats") ?: return null

        var wins = 0f
        var losses = 0f
        var ties = 0f
        var gamesPlayed = 0
        var ptsFor = 0f
        var ptsAgainst = 0f
        var diffTotal = Float.NaN
        var avgPtsFor = 0f
        var avgPtsAgainst = 0f
        var overallWinPct: Float? = null
        var homeWinPct: Float? = null
        var awayWinPct: Float? = null

        for (s in 0 until stats.length()) {
            val st = stats.optJSONObject(s) ?: continue
            val name = st.optString("name").lowercase(Locale.US)
            val v = st.optDouble("value", Double.NaN)
            val disp = st.optString("displayValue")
            when (name) {
                "wins" -> if (!v.isNaN()) wins = v.toFloat()
                "losses" -> if (!v.isNaN()) losses = v.toFloat()
                "ties", "otlosses", "overtimelosses" -> if (!v.isNaN()) ties += v.toFloat()
                "gamesplayed" -> if (!v.isNaN()) gamesPlayed = v.roundToInt()
                "pointsfor", "goalsfor", "runsfor" -> if (!v.isNaN()) ptsFor = v.toFloat()
                "pointsagainst", "goalsagainst", "runsagainst" -> if (!v.isNaN()) ptsAgainst = v.toFloat()
                "differential", "pointdifferential", "goaldifferential" -> if (!v.isNaN()) diffTotal = v.toFloat()
                "avgpointsfor", "avggoals", "scoringoffense" -> if (!v.isNaN()) avgPtsFor = v.toFloat()
                "avgpointsagainst", "avggoalsagainst", "scoringdefense" -> if (!v.isNaN()) avgPtsAgainst = v.toFloat()
                "winpercent" -> if (!v.isNaN()) overallWinPct = v.toFloat().coerceIn(0.05f, 0.95f)
                "overall", "total" -> {
                    parseRecordWinPct(disp)?.let { if (overallWinPct == null) overallWinPct = it }
                    val (w, l) = parseWinsLosses(disp)
                    if (gamesPlayed <= 0 && w != null && l != null) gamesPlayed = w + l
                }
                "home" -> homeWinPct = parseRecordWinPct(disp)
                "road", "away" -> awayWinPct = parseRecordWinPct(disp)
            }
        }

        val wlt = (wins + losses + ties).roundToInt()
        if (gamesPlayed <= 0) gamesPlayed = wlt
        if (gamesPlayed <= 0) return null

        if (avgPtsFor <= 0f && ptsFor > 0f) avgPtsFor = ptsFor / gamesPlayed.toFloat()
        if (avgPtsAgainst <= 0f && ptsAgainst > 0f) avgPtsAgainst = ptsAgainst / gamesPlayed.toFloat()
        if (avgPtsAgainst <= 0f && ptsFor > 0f && !diffTotal.isNaN()) {
            avgPtsAgainst = ((ptsFor - diffTotal) / gamesPlayed.toFloat()).coerceAtLeast(0.5f)
        }

        val baseParams = baseScoringForTeamSport(league)
        val resolvedWinPct = overallWinPct ?: if (wlt > 0) {
            ((wins + 0.5f * ties) / wlt.toFloat()).coerceIn(0.08f, 0.92f)
        } else 0.5f

        if (avgPtsFor <= 0f) {
            avgPtsFor = baseParams.meanPtsPerTeam + (resolvedWinPct - 0.5f) * baseParams.recordSpreadScale * 0.55f
        }
        if (avgPtsAgainst <= 0f) {
            avgPtsAgainst = baseParams.meanPtsPerTeam - (resolvedWinPct - 0.5f) * baseParams.recordSpreadScale * 0.55f
        }

        val baseMean = (baseParams.meanPtsPerTeam * 2f).coerceAtLeast(1f)
        val paceFactor = ((avgPtsFor + avgPtsAgainst) / baseMean).coerceIn(0.88f, 1.14f)

        return TeamStandingMetrics(
            teamId = tid,
            abbr = abbr,
            displayName = dName,
            avgPtsFor = avgPtsFor,
            avgPtsAgainst = avgPtsAgainst,
            homeWinPct = homeWinPct ?: resolvedWinPct,
            awayWinPct = awayWinPct ?: resolvedWinPct,
            gamesPlayed = gamesPlayed,
            paceFactor = paceFactor
        )
    }

    private fun fetchSingleTeamStatistics(
        league: SportLeague,
        teamId: String,
        abbr: String,
        displayName: String
    ): TeamStandingMetrics? {
        val url = "https://site.api.espn.com/apis/site/v2/sports/${league.sportPath}/${league.leaguePath}/teams/$teamId/statistics"
        return try {
            val res = HttpCacheFactory.executeGzipGet(httpClient, url)
            if (res.statusCode !in 200..299 || res.bodyText.isNullOrBlank()) return null
            val root = JSONObject(res.bodyText)
            val cats = root.optJSONObject("results")?.optJSONObject("stats")?.optJSONArray("categories")
                ?: root.optJSONObject("stats")?.optJSONArray("categories")
                ?: return null
            var avgPts = 0f
            var gp = 0
            for (c in 0 until cats.length()) {
                val stats = cats.optJSONObject(c)?.optJSONArray("stats") ?: continue
                for (s in 0 until stats.length()) {
                    val st = stats.optJSONObject(s) ?: continue
                    val nm = st.optString("name").lowercase(Locale.US)
                    val v = st.optDouble("value", Double.NaN)
                    if (nm in setOf("avgpoints", "totalpointspergame", "pointspergame", "scoringoffense", "avggoals", "goalspergame", "runspergame") && !v.isNaN() && v > 0.0) {
                        avgPts = v.toFloat()
                    }
                    if (nm == "gamesplayed" && !v.isNaN()) gp = v.roundToInt()
                }
            }
            if (avgPts <= 0f) return null
            val baseMean = baseScoringForTeamSport(league).meanPtsPerTeam
            TeamStandingMetrics(
                teamId = teamId,
                abbr = abbr,
                displayName = displayName,
                avgPtsFor = avgPts,
                avgPtsAgainst = baseMean,
                homeWinPct = null,
                awayWinPct = null,
                gamesPlayed = gp.coerceAtLeast(3)
            )
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun computeRestAdvantage(
        event: LiveGameEvent,
        homePenaltyBase: Float?,
        awayPenaltyBase: Float?
    ): Pair<Float, String?> {
        val gameEpoch = com.example.util.LocalTimeFormatter.parseIsoToEpochMs(event.startTimeIso)
            ?: (System.currentTimeMillis() + 3_600_000L)
        val homeLast = dao.getTeamFinalGames(event.sport.name, event.homeAbbr, limit = 1).firstOrNull()
        val awayLast = dao.getTeamFinalGames(event.sport.name, event.awayAbbr, limit = 1).firstOrNull()
        if (homeLast == null && awayLast == null) return 0f to null

        val homeDays = homeLast?.let { daysBetween(it.gameDateYmd, gameEpoch) } ?: 3
        val awayDays = awayLast?.let { daysBetween(it.gameDateYmd, gameEpoch) } ?: 3

        val hPenalty = when {
            (event.sport == SportLeague.NBA || event.sport == SportLeague.NCAAB || event.sport == SportLeague.NHL) && homeDays <= 1 ->
                homePenaltyBase ?: (if (event.sport == SportLeague.NHL) 0.22f else 2.2f)
            (event.sport == SportLeague.NFL || event.sport == SportLeague.NCAAF) && homeDays <= 5 ->
                homePenaltyBase ?: 1.6f
            else -> 0f
        }
        val aPenalty = when {
            (event.sport == SportLeague.NBA || event.sport == SportLeague.NCAAB || event.sport == SportLeague.NHL) && awayDays <= 1 ->
                (awayPenaltyBase ?: (if (event.sport == SportLeague.NHL) 0.22f else 2.2f)) + (if (event.sport == SportLeague.NHL) 0.08f else 0.35f)
            (event.sport == SportLeague.NFL || event.sport == SportLeague.NCAAF) && awayDays <= 5 ->
                (awayPenaltyBase ?: 1.6f) + 0.25f
            else -> 0f
        }
        val diff = (aPenalty - hPenalty).coerceIn(-3.2f, 3.2f)
        val minNoteworthy = if (event.sport == SportLeague.NHL) 0.15f else 1.2f
        val note = when {
            diff >= minNoteworthy -> "${event.homeName} Rest Advantage (${event.awayName} on short rest / B2B)"
            diff <= -minNoteworthy -> "${event.awayName} Rest Advantage (${event.homeName} on short rest / B2B)"
            else -> null
        }
        return diff to note
    }

    private fun computeScratchAdvantage(event: LiveGameEvent): Float {
        if (event.injuryScratchNotes.isEmpty()) return 0f
        var homeOuts = 0
        var awayOuts = 0
        for (note in event.injuryScratchNotes) {
            if (!note.contains("Out", ignoreCase = true)) continue
            if (note.startsWith(event.homeName, ignoreCase = true) || note.startsWith(event.homeAbbr, ignoreCase = true)) {
                homeOuts++
            } else if (note.startsWith(event.awayName, ignoreCase = true) || note.startsWith(event.awayAbbr, ignoreCase = true)) {
                awayOuts++
            }
        }
        val weight = if (event.sport == SportLeague.NHL || event.sport == SportLeague.MLB) 0.18f else 1.15f
        return ((awayOuts - homeOuts) * weight).coerceIn(-3.5f, 3.5f)
    }

    private data class TeamSportBaseParams(
        val meanPtsPerTeam: Float,
        val stdDevPerTeam: Float,
        val homeAdvantagePts: Float,
        val recordSpreadScale: Float
    )

    private fun baseScoringForTeamSport(sport: SportLeague): TeamSportBaseParams = when (sport) {
        SportLeague.NBA -> TeamSportBaseParams(113.5f, 11.5f, 2.3f, 13.0f)
        SportLeague.NFL -> TeamSportBaseParams(22.4f, 9.8f, 1.9f, 11.0f)
        SportLeague.NCAAB -> TeamSportBaseParams(73.8f, 9.2f, 3.2f, 15.5f)
        SportLeague.NCAAF -> TeamSportBaseParams(27.5f, 11.0f, 2.6f, 16.5f)
        SportLeague.NHL -> TeamSportBaseParams(3.08f, 1.55f, 0.24f, 1.45f)
        SportLeague.MLB -> TeamSportBaseParams(4.45f, 2.15f, 0.22f, 1.55f)
        SportLeague.TENNIS_ATP, SportLeague.TENNIS_WTA -> TeamSportBaseParams(0f, 1f, 0f, 0f)
    }

    private fun parseWinsLosses(raw: String): Pair<Int?, Int?> {
        if (raw.isBlank()) return null to null
        val match = Regex("(\\d+)\\s*-\\s*(\\d+)").find(raw) ?: return null to null
        val w = match.groupValues[1].toIntOrNull()
        val l = match.groupValues[2].toIntOrNull()
        return w to l
    }

    private fun parseRecordWinPct(record: String): Float? {
        if (record.isBlank()) return null
        val nums = record.split("-", "/").mapNotNull { it.trim().toFloatOrNull() }
        if (nums.size < 2) return null
        val wins = nums[0]
        val losses = nums[1]
        val otLosses = nums.getOrNull(2) ?: 0f
        val games = wins + losses + otLosses
        if (games <= 0f) return null
        return ((wins + otLosses * 0.5f) / games).coerceIn(0.08f, 0.92f)
    }

    private fun daysBetween(ymd: String, targetEpochMs: Long): Int {
        if (ymd.length < 8) return 3
        return try {
            val sdf = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("America/New_York")
            }
            val d = sdf.parse(ymd.take(8)) ?: return 3
            (((targetEpochMs - d.time) / 86_400_000L).toInt()).coerceIn(0, 14)
        } catch (_: Exception) {
            3
        }
    }

    private fun normalizeKey(name: String): String {
        val decomposed = Normalizer.normalize(name.trim(), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]"), "")
    }

    private fun round1(v: Float): Float = (v * 10f).roundToInt() / 10f

    private fun roundHalf(v: Float): Float = (v * 2f).roundToInt() / 2f
}
