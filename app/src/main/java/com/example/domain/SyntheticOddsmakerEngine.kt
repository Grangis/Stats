package com.example.domain

import com.example.data.HistoricalStatsProvider
import com.example.data.local.ModelWeightsEntity
import com.example.data.local.NormalizedFeatureVector
import com.example.data.local.PredictionSnapshotEntity
import com.example.data.local.ZeroBiasDao
import com.example.data.local.GlobalModifierWeightsEntity
import com.example.data.local.ModelCalibrationEntity
import com.example.model.BuyLowCandidate
import com.example.model.DepressedFutureProfile
import com.example.model.GameState
import com.example.model.LiveGameEvent
import com.example.model.MarketGroup
import com.example.model.RecommendedComboCard
import com.example.model.SelectionSide
import com.example.model.SportLeague
import com.example.model.SyntheticLineSummary
import com.example.util.LenientJson
import com.example.util.LocalTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Random
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

class SyntheticOddsmakerEngine(
    private val statsProvider: HistoricalStatsProvider,
    private val dao: ZeroBiasDao,
    private val historicalOddsmaker: HistoricalConditionsOddsmaker = HistoricalConditionsOddsmaker(
        statsProvider = statsProvider,
        dao = dao
    )
) {
    companion object {
        const val MONTE_CARLO_ITERATIONS = 10_000
        const val BREAKEVEN_5050_PCT = 52.38 // Standard -110 implied break-even
        private val NFL_KEY_NUMBERS = setOf(3, 6, 7, 10, 14)
    }

    private val json = LenientJson

    /**
     * Evaluates the multi-sport slate using real Historical + Conditions simulations (10,000 runs),
     * strictly separating Bookmaker Lines from Model Fair Lines:
     * - Never fabricates 12.2 / O/U 24.4 / 50-50 coin-flip numbers when historical rankings/stats are missing.
     * - Unpriced matches without verified historical stats for BOTH competitors are excluded cleanly.
     * - Unpriced matches WITH verified historical stats compute a Model Fair Line + Playable Target Odds badge,
     *   without faking a "+0.0 pt Edge vs FanDuel" or fabricated +EV %.
     */
    suspend fun evaluateSlateAndLockSnapshots(
        events: List<LiveGameEvent>
    ): List<LiveGameEvent> = withContext(Dispatchers.Default) {
        if (events.isEmpty()) return@withContext events

        val calibrationsByKey = dao.getAllModelCalibrations().associateBy { it.calibrationKey }
        val globalMods = dao.getGlobalModifierWeights() ?: GlobalModifierWeightsEntity()

        val weightsBySport = mapOf(
            SportLeague.NBA to applyGlobalModifiers(
                dao.getModelWeights(SportLeague.NBA.name) ?: LocalWeightCalibrator.defaultWeights("NBA"),
                globalMods
            ),
            SportLeague.NFL to applyGlobalModifiers(
                dao.getModelWeights(SportLeague.NFL.name) ?: LocalWeightCalibrator.defaultWeights("NFL"),
                globalMods
            )
        )

        val nowMs = System.currentTimeMillis()
        events.mapNotNull { event ->
            val weights = weightsBySport[event.sport]
                ?: applyGlobalModifiers(LocalWeightCalibrator.defaultWeights(event.sport.name), globalMods)
            projectSingleGameAndMaybeLock(event, weights, calibrationsByKey, nowMs)
        }
    }

    private fun applyGlobalModifiers(
        base: ModelWeightsEntity,
        mods: GlobalModifierWeightsEntity
    ): ModelWeightsEntity {
        val wWeather = (base.wWeather * mods.weatherWeight.toFloat()).coerceIn(0.25f, 1.75f)
        val wRest = (base.wRestFatigue * mods.restWeight.toFloat()).coerceIn(0.25f, 1.75f)
        val wSlump = (base.wEwmaRecent * mods.slumpWeight.toFloat()).coerceIn(0.25f, 1.75f)
        return base.copy(
            wWeather = wWeather,
            wRestFatigue = wRest,
            wEwmaRecent = wSlump
        )
    }

    /**
     * Ranks candidate events by Priced Bookmaker status first, League Priority Tier (NFL & NBA first),
     * and verified +EV % so Gemini & the Portfolio Engine prioritize real bookmaker edges.
     */
    fun selectTopEdgesForAi(
        events: List<LiveGameEvent>,
        maxProEdges: Int = 10,
        maxOtherEdges: Int = 10,
        includeUnpricedModelLeans: Boolean = false
    ): List<LiveGameEvent> {
        val active = events.filter { ev ->
            ev.state != GameState.POST && (ev.hasAnyLiveBookmakerOdds || includeUnpricedModelLeans)
        }
        val tierOne = active.filter { it.sport.priorityTier == 1 }
            .sortedWith(
                compareByDescending<LiveGameEvent> { it.hasAnyLiveBookmakerOdds }
                    .thenByDescending { it.syntheticLine?.bestEvPct ?: it.syntheticLine?.modelEdgeOverBreakevenPct ?: 0.0 }
            )
            .take(maxProEdges)

        val tierTwoAndThree = active.filter { it.sport.priorityTier > 1 }
            .sortedWith(
                compareByDescending<LiveGameEvent> { it.hasAnyLiveBookmakerOdds }
                    .thenBy { it.sport.priorityTier }
                    .thenByDescending { it.syntheticLine?.bestEvPct ?: it.syntheticLine?.modelEdgeOverBreakevenPct ?: 0.0 }
            )
            .take(maxOtherEdges)

        return (tierOne + tierTwoAndThree).distinctBy { it.eventId }
    }

    /**
     * Cold-Shooting Slump & Lookahead Buy-Low Detector:
     * Scans Room-cached final NBA/NFL games + upcoming lookahead matchups for top-half efficiency
     * teams coming off steep single-game cold-shooting losses with healthy core starters
     * where the market spread is discounted >= 1.5 pts vs our Fair Line.
     */
    suspend fun detectBuyLowOpportunities(
        upcomingEvents: List<LiveGameEvent>
    ): List<BuyLowCandidate> = withContext(Dispatchers.Default) {
        val candidates = mutableListOf<BuyLowCandidate>()
        val preGames = upcomingEvents.filter {
            it.state == GameState.PRE &&
                it.sport in statsProvider.supportedLeagues &&
                it.syntheticLine != null &&
                it.baselineMarginValue != null
        }

        val nowMs = System.currentTimeMillis()
        val recent48hCutoffYmd = formatUtcYmd(nowMs - 72L * 3600_000L)

        for (ev in preGames) {
            val syn = ev.syntheticLine ?: continue
            val startEpoch = parseIsoStartTimeEpoch(ev.startTimeIso)
            val hoursOut = (startEpoch - nowMs) / 3_600_000.0
            if (hoursOut > 120.0) continue

            val homeProf = statsProvider.getTeamProfile(ev.sport, ev.homeAbbr)
            val awayProf = statsProvider.getTeamProfile(ev.sport, ev.awayAbbr)
            val kickoffText = ev.localKickoffLabel.ifBlank { ev.statusDetail }
            val mktHomeSpread = resolveHomeMarketSpread(ev) ?: continue

            if (homeProf != null) {
                val lastGame = dao.getTeamFinalGames(ev.sport.name, ev.homeAbbr, limit = 1).firstOrNull()
                if (lastGame != null && lastGame.gameDateYmd >= recent48hCutoffYmd) {
                    val lastScored = if (lastGame.homeAbbr == ev.homeAbbr) lastGame.homePts else lastGame.awayPts
                    val lastOpp = if (lastGame.homeAbbr == ev.homeAbbr) lastGame.awayPts else lastGame.homePts
                    val lostLastGame = lastScored < lastOpp
                    val scoringGap = homeProf.seasonPtsScored - lastScored
                    val zDeficit = scoringGap / homeProf.scoringSigma.coerceAtLeast(6f)
                    val lineDiscountPts = mktHomeSpread - syn.syntheticSpread

                    val homeHasInjuryShock = hasTeamKeyInjuryShock(ev, isHomeTeam = true)
                    if (homeProf.isTopHalfEfficiency &&
                        homeProf.starterOutPenaltyPts <= 2.5f &&
                        !homeHasInjuryShock &&
                        lostLastGame &&
                        zDeficit >= 1.5f &&
                        lineDiscountPts >= 1.5f
                    ) {
                        val bounceProb = max(syn.trueHomeCoverPct, 58.0).coerceAtMost(66.5)
                        candidates.add(
                            BuyLowCandidate(
                                eventId = ev.eventId,
                                sport = ev.sport,
                                targetTeamAbbr = ev.homeAbbr,
                                targetTeamName = ev.homeName,
                                targetTeamLogoUrl = ev.homeLogoUrl,
                                opponentAbbr = ev.awayAbbr,
                                opponentName = ev.awayName,
                                opponentLogoUrl = ev.awayLogoUrl,
                                matchupTitle = ev.matchupTitle,
                                startTimeText = kickoffText,
                                uglyLossRecap = "Last Outing: Scored $lastScored vs $lastOpp (${scoringGap.roundToInt()} pts below ${homeProf.seasonPtsScored.roundToInt()} PPG season average)",
                                marketLineLabel = formatTeamSpread(ev.homeName, mktHomeSpread),
                                syntheticFairLineLabel = formatTeamSpread(ev.homeName, syn.syntheticSpread),
                                lineDiscountPts = round1(lineDiscountPts),
                                bounceBackCoverPct = round1(bounceProb.toFloat()).toDouble(),
                                rationale = "Top-half efficiency squad (${String.format(Locale.US, "%+.1f", homeProf.oppAdjOffEff)} Off Rating) discounted +${round1(lineDiscountPts)} pts after an uncharacteristic cold-shooting loss with core starters healthy."
                            )
                        )
                    }
                }
            }

            if (awayProf != null) {
                val lastGame = dao.getTeamFinalGames(ev.sport.name, ev.awayAbbr, limit = 1).firstOrNull()
                if (lastGame != null && lastGame.gameDateYmd >= recent48hCutoffYmd) {
                    val lastScored = if (lastGame.homeAbbr == ev.awayAbbr) lastGame.homePts else lastGame.awayPts
                    val lastOpp = if (lastGame.homeAbbr == ev.awayAbbr) lastGame.awayPts else lastGame.homePts
                    val lostLastGame = lastScored < lastOpp
                    val scoringGap = awayProf.seasonPtsScored - lastScored
                    val zDeficit = scoringGap / awayProf.scoringSigma.coerceAtLeast(6f)
                    val mktAwaySpread = -mktHomeSpread
                    val synAwaySpread = -syn.syntheticSpread
                    val lineDiscountPts = mktAwaySpread - synAwaySpread

                    val awayHasInjuryShock = hasTeamKeyInjuryShock(ev, isHomeTeam = false)
                    if (awayProf.isTopHalfEfficiency &&
                        awayProf.starterOutPenaltyPts <= 2.5f &&
                        !awayHasInjuryShock &&
                        lostLastGame &&
                        zDeficit >= 1.5f &&
                        lineDiscountPts >= 1.5f
                    ) {
                        val bounceProb = max(100.0 - syn.trueHomeCoverPct, 58.0).coerceAtMost(66.5)
                        candidates.add(
                            BuyLowCandidate(
                                eventId = ev.eventId,
                                sport = ev.sport,
                                targetTeamAbbr = ev.awayAbbr,
                                targetTeamName = ev.awayName,
                                targetTeamLogoUrl = ev.awayLogoUrl,
                                opponentAbbr = ev.homeAbbr,
                                opponentName = ev.homeName,
                                opponentLogoUrl = ev.homeLogoUrl,
                                matchupTitle = ev.matchupTitle,
                                startTimeText = kickoffText,
                                uglyLossRecap = "Last Outing: Scored $lastScored vs $lastOpp (${scoringGap.roundToInt()} pts below ${awayProf.seasonPtsScored.roundToInt()} PPG season average)",
                                marketLineLabel = formatTeamSpread(ev.awayName, mktAwaySpread),
                                syntheticFairLineLabel = formatTeamSpread(ev.awayName, synAwaySpread),
                                lineDiscountPts = round1(lineDiscountPts),
                                bounceBackCoverPct = round1(bounceProb.toFloat()).toDouble(),
                                rationale = "Top-half efficiency squad (${String.format(Locale.US, "%+.1f", awayProf.oppAdjOffEff)} Off Rating) discounted +${round1(lineDiscountPts)} pts following a cold-shooting road slump with starters active."
                            )
                        )
                    }
                }
            }
        }

        candidates.sortedByDescending { it.lineDiscountPts + (it.bounceBackCoverPct.toFloat() - 55f) * 0.4f }
            .distinctBy { "${it.eventId}_${it.targetTeamAbbr}" }
    }

    /**
     * Scans Room-cached NBA & NFL team season profiles for strong net-efficiency contenders
     * in temporary 3-game scoring slumps (Discounted Title & Division Odds).
     */
    suspend fun scanDepressedTeamValueProfiles(): List<DepressedFutureProfile> = withContext(Dispatchers.Default) {
        val allProfiles = dao.getProfilesBySport("NBA") + dao.getProfilesBySport("NFL")
        allProfiles.mapNotNull { prof ->
            val netEff = prof.oppAdjOffEff + prof.oppAdjDefEff
            val recentSlumpPts = prof.seasonPtsScored - prof.ewmaL3Scored
            if (netEff >= 1.2f && recentSlumpPts >= 2.2f && prof.starterOutPenaltyPts <= 3.0f) {
                val valueScore = round1(netEff * 1.4f + recentSlumpPts * 1.1f)
                DepressedFutureProfile(
                    sport = if (prof.sport == "NBA") SportLeague.NBA else SportLeague.NFL,
                    teamAbbr = prof.teamAbbr,
                    teamName = prof.teamName,
                    netEfficiencyRating = round1(netEff),
                    recentL3SlumpDelta = round1(-recentSlumpPts),
                    valueRatingScore = valueScore,
                    summaryNote = "Season ${prof.seasonPtsScored.roundToInt()} PPG vs Last 3 Avg ${prof.ewmaL3Scored.roundToInt()} PPG • +${round1(netEff)} Net Rating intact (Discounted Division & Title Window)."
                )
            } else {
                null
            }
        }.sortedByDescending { it.valueRatingScore }.take(8)
    }

    private suspend fun projectSingleGameAndMaybeLock(
        event: LiveGameEvent,
        weights: ModelWeightsEntity,
        calibrationsByKey: Map<String, ModelCalibrationEntity>,
        nowMs: Long
    ): LiveGameEvent? {
        val liveLocked = event.isLivePreGameOddsLocked
        val postedHomeSpread = if (liveLocked) null else resolveHomeMarketSpread(event)
            ?.takeIf { CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(it.toDouble()) }
        val postedTotal = if (liveLocked) null else event.baselineTotalValue
            ?.takeIf { CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(it) }
            ?.toFloat()
        val hasBookSpread = !liveLocked && postedHomeSpread != null
        val hasBookTotal = !liveLocked && postedTotal != null
        val hasBookMl = !liveLocked && (
            event.hasLiveBookmakerMoneyline ||
                event.homeMoneylineOdds != null ||
                event.awayMoneylineOdds != null
            )
        val hasAnyBookOdds = hasBookSpread || hasBookTotal || hasBookMl

        val histProj = historicalOddsmaker.projectMatchup(
            event = event,
            weights = weights,
            marketHomeSpread = postedHomeSpread,
            marketTotal = postedTotal
        )

        if (histProj == null) {
            return if (hasAnyBookOdds || liveLocked) event else null
        }

        val isTennis = event.sport == SportLeague.TENNIS_ATP || event.sport == SportLeague.TENNIS_WTA
        val isLowScoring = isTennis || event.sport == SportLeague.NHL || event.sport == SportLeague.MLB
        val predHomePts = histProj.predHomePts
        val predAwayPts = histProj.predAwayPts
        val syntheticSpread = histProj.fairHomeSpread
        val syntheticTotal = histProj.fairTotal

        val evalSpread = postedHomeSpread ?: syntheticSpread
        val evalTotal = postedTotal ?: syntheticTotal

        val (simHomeWinProb, simHomeCoverProb, simOverProb) = if (isTennis) {
            Triple(histProj.trueHomeWinProb, histProj.trueHomeCoverProb, histProj.trueOverProb)
        } else {
            runTeamMonteCarlo(
                event = event,
                predHomePts = predHomePts,
                predAwayPts = predAwayPts,
                hSigma = histProj.scoringSigmaHome,
                aSigma = histProj.scoringSigmaAway,
                evalHomeSpread = evalSpread,
                evalTotal = evalTotal
            )
        }

        // 10-Book Sharp Consensus (`p_sharp`) + Line Shopping + Steam Lag Detector
        val multiQuotes = if (liveLocked) null else event.multiBookQuotes
        val sharpMlHome = SharpConsensusEngine.evaluateMarketSide(
            quotes = multiQuotes,
            marketGroup = MarketGroup.MATCH_WINNER,
            selectionSide = SelectionSide.HOME,
            referenceLine = null,
            isLowScoringSport = isLowScoring
        )
        val sharpSpreadHome = SharpConsensusEngine.evaluateMarketSide(
            quotes = multiQuotes,
            marketGroup = MarketGroup.SPREAD,
            selectionSide = SelectionSide.HOME,
            referenceLine = postedHomeSpread?.toDouble(),
            isLowScoringSport = isLowScoring
        )
        val sharpSpreadAway = SharpConsensusEngine.evaluateMarketSide(
            quotes = multiQuotes,
            marketGroup = MarketGroup.SPREAD,
            selectionSide = SelectionSide.AWAY,
            referenceLine = postedHomeSpread?.let { -it.toDouble() },
            isLowScoringSport = isLowScoring
        )
        val sharpTotalOver = SharpConsensusEngine.evaluateMarketSide(
            quotes = multiQuotes,
            marketGroup = MarketGroup.TOTAL,
            selectionSide = SelectionSide.OVER,
            referenceLine = postedTotal?.toDouble(),
            isLowScoringSport = isLowScoring
        )
        val sharpTotalUnder = SharpConsensusEngine.evaluateMarketSide(
            quotes = multiQuotes,
            marketGroup = MarketGroup.TOTAL,
            selectionSide = SelectionSide.UNDER,
            referenceLine = postedTotal?.toDouble(),
            isLowScoringSport = isLowScoring
        )

        // Fallback two-way Power de-vig when only primary bookmaker odds are present
        val fallbackSharpHomeWin = sharpMlHome?.sharpProb ?: run {
            val hMl = event.homeMoneylineOdds
            val aMl = event.awayMoneylineOdds
            if (!liveLocked && hMl != null && aMl != null) {
                SharpConsensusEngine.deVigTwoWayPower(hMl, aMl).first
            } else null
        }
        val fallbackSharpHomeCover = sharpSpreadHome?.sharpProb ?: run {
            val hSp = event.spreadHomeOdds
            val aSp = event.spreadAwayOdds
            if (!liveLocked && hasBookSpread && hSp != null && aSp != null) {
                SharpConsensusEngine.deVigTwoWayPower(hSp, aSp).first
            } else null
        }
        val fallbackSharpOver = sharpTotalOver?.sharpProb ?: run {
            val oOd = event.overOdds
            val uOd = event.underOdds
            if (!liveLocked && hasBookTotal && oOd != null && uOd != null) {
                SharpConsensusEngine.deVigTwoWayPower(oOd, uOd).first
            } else null
        }

        // Bound contextual probability shifts relative to p_sharp ([-0.035, +0.035] liquid) + apply Online Platt (alpha, beta)
        val sportKeyForCal = event.oddsSportKey.ifBlank { event.sport.defaultOddsSportKey }
        val isLive = event.state == GameState.IN
        val mlCal = calibrationsByKey[PlattCalibrationEngine.buildCalibrationKey(sportKeyForCal, MarketGroup.MATCH_WINNER, isLive)]
        val spCal = calibrationsByKey[PlattCalibrationEngine.buildCalibrationKey(sportKeyForCal, MarketGroup.SPREAD, isLive)]
        val totCal = calibrationsByKey[PlattCalibrationEngine.buildCalibrationKey(sportKeyForCal, MarketGroup.TOTAL, isLive)]

        val boundedHomeWin = PlattCalibrationEngine.boundContextualProbability(
            anchorSharpProb = fallbackSharpHomeWin,
            uncalibratedModelProb = simHomeWinProb.toDouble(),
            isThinOrPropMarket = !hasBookMl
        )
        val boundedHomeCover = PlattCalibrationEngine.boundContextualProbability(
            anchorSharpProb = fallbackSharpHomeCover,
            uncalibratedModelProb = simHomeCoverProb.toDouble(),
            isThinOrPropMarket = !hasBookSpread
        )
        val boundedOver = PlattCalibrationEngine.boundContextualProbability(
            anchorSharpProb = fallbackSharpOver,
            uncalibratedModelProb = simOverProb.toDouble(),
            isThinOrPropMarket = !hasBookTotal
        )

        val plattHomeWinProb = PlattCalibrationEngine.calibrateProbability(boundedHomeWin, mlCal)
        val plattHomeCoverProb = PlattCalibrationEngine.calibrateProbability(boundedHomeCover, spCal)
        val plattOverProb = PlattCalibrationEngine.calibrateProbability(boundedOver, totCal)

        val calHomeCoverPct = LocalWeightCalibrator.calibrateHitProbability(plattHomeCoverProb * 100.0, weights)
        val calAwayCoverPct = (100.0 - calHomeCoverPct).coerceIn(12.0, 88.0)
        val calOverPct = LocalWeightCalibrator.calibrateHitProbability(plattOverProb * 100.0, weights)
        val calUnderPct = (100.0 - calOverPct).coerceIn(12.0, 88.0)

        val homeWinPct100 = round1((plattHomeWinProb * 100.0).toFloat()).toDouble()
        val awayWinPct100 = round1(((1.0 - plattHomeWinProb) * 100.0).toFloat()).toDouble()
        val fairHomeMl = probToFairMoneyline(plattHomeWinProb)
        val fairAwayMl = probToFairMoneyline(1.0 - plattHomeWinProb)

        fun calcEv(hitPct: Double, amOdds: Int): Double {
            val dec = RecommendedComboCard.americanToDecimalOdds(amOdds)
            return (((hitPct / 100.0) * dec) - 1.0) * 100.0
        }

        data class PricedSideOption(val label: String, val hitPct: Double, val amOdds: Int)

        val homeInjuryShock = hasTeamKeyInjuryShock(event, isHomeTeam = true)
        val awayInjuryShock = hasTeamKeyInjuryShock(event, isHomeTeam = false)

        val pricedOptions = mutableListOf<PricedSideOption>()
        if (hasBookSpread && postedHomeSpread != null) {
            val spHomeAm = event.spreadHomeOdds ?: -110
            val spAwayAm = event.spreadAwayOdds ?: -110
            val suffix = if (isTennis) " Games" else ""
            if (!homeInjuryShock) {
                pricedOptions.add(PricedSideOption(formatTeamSpread(event.homeName, postedHomeSpread) + suffix, calHomeCoverPct, spHomeAm))
            }
            if (!awayInjuryShock) {
                pricedOptions.add(PricedSideOption(formatTeamSpread(event.awayName, -postedHomeSpread) + suffix, calAwayCoverPct, spAwayAm))
            }
        }
        if (hasBookTotal && postedTotal != null) {
            val ovAm = event.overOdds ?: -110
            val unAm = event.underOdds ?: -110
            val totUnit = if (isTennis) " Games" else ""
            pricedOptions.add(PricedSideOption("Over $postedTotal$totUnit", calOverPct, ovAm))
            pricedOptions.add(PricedSideOption("Under $postedTotal$totUnit", calUnderPct, unAm))
        }
        if (hasBookMl) {
            if (!homeInjuryShock) {
                event.homeMoneylineOdds?.takeIf { it in -380..450 }?.let { ml ->
                    pricedOptions.add(PricedSideOption("${event.homeName} Moneyline", homeWinPct100, ml))
                }
            }
            if (!awayInjuryShock) {
                event.awayMoneylineOdds?.takeIf { it in -380..450 }?.let { ml ->
                    pricedOptions.add(PricedSideOption("${event.awayName} Moneyline", awayWinPct100, ml))
                }
            }
        }
        val rawHomeWinProb = plattHomeWinProb.toFloat()
        val rawHomeCoverProb = plattHomeCoverProb.toFloat()
        val rawOverProb = plattOverProb.toFloat()

        // Leak-Free Pre-Game Snapshot Lock for NBA & NFL strictly when real pre-game slate exists
        val isSupportedRoomLeague = event.sport in statsProvider.supportedLeagues
        val startEpochMs = parseIsoStartTimeEpoch(event.startTimeIso)
        if (isSupportedRoomLeague && event.state == GameState.PRE && startEpochMs > nowMs) {
            val featureVec = NormalizedFeatureVector(
                ewmaRecentDiff = (histProj.recentFormDiff / 5f).coerceIn(-2.5f, 2.5f),
                seasonAdjEffDiff = (histProj.seasonAdjNormalized()).coerceIn(-2.5f, 2.5f),
                homeAltitudeEdge = (histProj.homeAltitudeEdge / 3.5f).coerceIn(-2.5f, 2.5f),
                restDensityDiff = histProj.restDiff,
                injuryImpactDiff = (histProj.injuryDiff / 4f).coerceIn(-2.5f, 2.5f),
                weatherCompression = (histProj.weatherCompressionPts / 5f).coerceIn(-2.5f, 2.5f)
            )
            dao.lockPredictionSnapshotIfAbsent(
                PredictionSnapshotEntity(
                    eventId = event.eventId,
                    sport = event.sport.name,
                    matchup = event.matchupTitle,
                    homeAbbr = event.homeAbbr,
                    awayAbbr = event.awayAbbr,
                    gameStartEpochMs = startEpochMs,
                    lockedAtEpochMs = nowMs,
                    featureVectorJson = json.encodeToString(featureVec),
                    predHomePts = predHomePts,
                    predAwayPts = predAwayPts,
                    syntheticSpread = syntheticSpread,
                    syntheticTotal = syntheticTotal,
                    marketSpreadAtLock = postedHomeSpread,
                    marketTotalAtLock = postedTotal,
                    simHomeCoverProb = rawHomeCoverProb,
                    simOverProb = rawOverProb,
                    simHomeWinProb = rawHomeWinProb,
                    gradingStatus = "PENDING"
                )
            )
        }

        val unitWord = when {
            isTennis -> "gm"
            event.sport == SportLeague.NHL -> "gl"
            else -> "pt"
        }

        val summary = if (pricedOptions.isNotEmpty()) {
            val bestOption = pricedOptions.maxByOrNull { calcEv(it.hitPct, it.amOdds) } ?: pricedOptions.first()
            val bestEvPct = calcEv(bestOption.hitPct, bestOption.amOdds)
            val edgeOverBreakeven = bestOption.hitPct - BREAKEVEN_5050_PCT

            val comparisonText = when {
                hasBookSpread && postedHomeSpread != null -> {
                    val spreadEdgePts = round1(abs(postedHomeSpread - syntheticSpread))
                    val synLabel = formatTeamSpread(event.homeName, syntheticSpread)
                    val mktLabel = formatTeamSpread(event.homeName, postedHomeSpread)
                    "Fair Line: $synLabel (O/U $syntheticTotal) vs Book $mktLabel (+${spreadEdgePts} $unitWord Edge)"
                }
                hasBookMl -> {
                    val bookHomeMl = event.homeMoneylineOdds?.let { RecommendedComboCard.formatAmericanOdds(it) } ?: "N/A"
                    "Fair ML: ${event.homeName} $fairHomeMl vs Book $bookHomeMl (${RecommendedComboCard.formatSignedPct(bestEvPct)} EV)"
                }
                else -> {
                    val totDiff = round1(abs((postedTotal ?: syntheticTotal) - syntheticTotal))
                    "Fair Total: O/U $syntheticTotal vs Book O/U ${postedTotal ?: syntheticTotal} (+$totDiff $unitWord Edge)"
                }
            }

            SyntheticLineSummary(
                predHomePts = predHomePts,
                predAwayPts = predAwayPts,
                syntheticSpread = syntheticSpread,
                syntheticTotal = syntheticTotal,
                marketHomeSpread = postedHomeSpread ?: syntheticSpread,
                marketTotal = postedTotal ?: syntheticTotal,
                trueHomeWinPct = homeWinPct100,
                fairHomeMoneyline = fairHomeMl,
                fairAwayMoneyline = fairAwayMl,
                trueHomeCoverPct = round1(calHomeCoverPct.toFloat()).toDouble(),
                trueOverPct = round1(calOverPct.toFloat()).toDouble(),
                bestMarketLabel = bestOption.label,
                bestTrueHitPct = round1(bestOption.hitPct.toFloat()).toDouble(),
                modelEdgeOverBreakevenPct = round1(edgeOverBreakeven.toFloat()).toDouble(),
                comparisonBarText = comparisonText,
                bestEvPct = round1(bestEvPct.toFloat()).toDouble(),
                restAdvantageNote = histProj.restAdvantageNote,
                hasBookmakerOdds = true,
                playableEntryBadge = null,
                targetEntryAmericanOdds = null,
                conditionsAdjustmentNote = histProj.conditionsNote,
                dynamicTrapRiskScore = histProj.dynamicTrapRiskScore
            )
        } else {
            // Unpriced Matchup (e.g., WTA 125 / ATP Challenger or off-board game with verified historical stats):
            // Never claim "vs FanDuel (+0.0 pt Edge)" or invent -110. Show Model Fair Line + Playable Target Odds!
            val pickHome = rawHomeWinProb >= 0.50f
            val favName = if (pickHome) event.homeName else event.awayName
            val favWinProb = if (pickHome) rawHomeWinProb.toDouble() else (1.0 - rawHomeWinProb.toDouble())
            val favWinPct = if (pickHome) homeWinPct100 else awayWinPct100
            val favFairMl = if (pickHome) fairHomeMl else fairAwayMl
            val targetOdds = RecommendedComboCard.computePlayableTargetAmericanOdds(favWinProb, evBuffer = 0.04)
            val targetOddsStr = RecommendedComboCard.formatAmericanOdds(targetOdds)
            val synLabel = formatTeamSpread(favName, if (pickHome) syntheticSpread else -syntheticSpread) +
                if (isTennis) " gms" else ""
            val entryBadge = if (liveLocked) {
                "LIVE — PRE-GAME ODDS LOCKED • Playable at $targetOddsStr or better"
            } else {
                "Unpriced Market • Playable at $targetOddsStr or better"
            }
            val comparisonText = if (liveLocked) {
                "LIVE — PRE-GAME ODDS LOCKED • Fair: $synLabel (O/U $syntheticTotal)"
            } else {
                "Model Fair: $synLabel (Fair O/U $syntheticTotal) •Target Entry: $targetOddsStr or better"
            }

            SyntheticLineSummary(
                predHomePts = predHomePts,
                predAwayPts = predAwayPts,
                syntheticSpread = syntheticSpread,
                syntheticTotal = syntheticTotal,
                marketHomeSpread = syntheticSpread,
                marketTotal = syntheticTotal,
                trueHomeWinPct = homeWinPct100,
                fairHomeMoneyline = fairHomeMl,
                fairAwayMoneyline = fairAwayMl,
                trueHomeCoverPct = round1(calHomeCoverPct.toFloat()).toDouble(),
                trueOverPct = round1(calOverPct.toFloat()).toDouble(),
                bestMarketLabel = "$favName Model Lean",
                bestTrueHitPct = favWinPct,
                modelEdgeOverBreakevenPct = round1((favWinPct - 50.0).toFloat()).toDouble(),
                comparisonBarText = comparisonText,
                bestEvPct = 0.0,
                restAdvantageNote = histProj.restAdvantageNote,
                hasBookmakerOdds = false,
                playableEntryBadge = entryBadge,
                targetEntryAmericanOdds = targetOdds,
                conditionsAdjustmentNote = histProj.conditionsNote,
                dynamicTrapRiskScore = (histProj.dynamicTrapRiskScore + 6).coerceAtMost(42)
            )
        }

        val steamEval = listOfNotNull(sharpMlHome, sharpSpreadHome, sharpSpreadAway, sharpTotalOver, sharpTotalUnder)
            .filter { it.hasSteamLag }
            .maxByOrNull { it.steamLagDeltaPct }
        val steamBadge = steamEval?.let { "STEAM LAG (+${it.steamLagDeltaPct}%)" }
        val bestSpreadBadge = sharpSpreadHome?.bestLineBadge ?: sharpSpreadAway?.bestLineBadge
        val bestTotalBadge = sharpTotalOver?.bestLineBadge ?: sharpTotalUnder?.bestLineBadge

        val updatedTags = buildList {
            if (liveLocked) add("LIVE — PRE-GAME ODDS LOCKED")
            if (steamBadge != null) add("STEAM LAG")
            if (summary.hasBookmakerOdds && summary.bestEvPct >= 4.0) {
                add("+${round1(summary.bestEvPct.toFloat())}% EV")
            }
            if (!summary.hasBookmakerOdds && !liveLocked) add("FAIR LINE ONLY")
            addAll(event.edgeTags.filterNot { it.contains("50/50") })
        }.distinct().take(5)

        return event.copy(
            syntheticLine = summary,
            sharpHomeWinProb = fallbackSharpHomeWin,
            sharpHomeCoverProb = fallbackSharpHomeCover,
            sharpOverProb = fallbackSharpOver,
            bestBookSpreadBadge = bestSpreadBadge,
            bestBookTotalBadge = bestTotalBadge,
            steamLagBadge = steamBadge,
            edgeTags = updatedTags
        )
    }

    fun hasTeamKeyInjuryShock(event: LiveGameEvent, isHomeTeam: Boolean): Boolean {
        val abbr = (if (isHomeTeam) event.homeAbbr else event.awayAbbr).uppercase(Locale.US)
        val full = (if (isHomeTeam) event.homeName else event.awayName).uppercase(Locale.US)
        return event.ruledOutKeyPlayers.any { entry ->
            val parts = entry.split("|")
            val entryAbbr = parts.getOrNull(0)?.uppercase(Locale.US).orEmpty()
            val entryFull = parts.getOrNull(1)?.uppercase(Locale.US).orEmpty()
            (abbr.isNotBlank() && entryAbbr == abbr) || (full.isNotBlank() && entryFull == full)
        }
    }

    private fun HistoricalMatchupProjection.seasonAdjNormalized(): Float = seasonEffDiff / 6f

    private fun runTeamMonteCarlo(
        event: LiveGameEvent,
        predHomePts: Float,
        predAwayPts: Float,
        hSigma: Float,
        aSigma: Float,
        evalHomeSpread: Float,
        evalTotal: Float
    ): Triple<Float, Float, Float> {
        val rng = Random(event.eventId.hashCode().toLong() xor (event.homeScore * 31L + event.awayScore))
        var homeWins = 0
        var homeCovers = 0
        var spreadPushes = 0
        var overs = 0
        var totalPushes = 0
        val isLowScoringSport = event.sport == SportLeague.NHL || event.sport == SportLeague.MLB

        for (iter in 0 until MONTE_CARLO_ITERATIONS) {
            val u1 = rng.nextDouble().coerceIn(1e-7, 0.9999999)
            val u2 = rng.nextDouble()
            val z1 = (sqrt(-2.0 * ln(u1)) * cos(2.0 * Math.PI * u2)).toFloat()

            val u3 = rng.nextDouble().coerceIn(1e-7, 0.9999999)
            val u4 = rng.nextDouble()
            val z2 = (sqrt(-2.0 * ln(u3)) * cos(2.0 * Math.PI * u4)).toFloat()

            val sharedPace = (z1 + z2) * (if (isLowScoringSport) 0.08f else 0.18f)
            var simH = (predHomePts + z1 * hSigma * 0.92f + sharedPace * (if (isLowScoringSport) 0.35f else 2.0f)).roundToInt()
            var simA = (predAwayPts + z2 * aSigma * 0.92f + sharedPace * (if (isLowScoringSport) 0.35f else 2.0f)).roundToInt()
            simH = simH.coerceAtLeast(0)
            simA = simA.coerceAtLeast(0)

            if (event.sport == SportLeague.NFL || event.sport == SportLeague.NCAAF) {
                val rawDiff = abs(simH - simA)
                if (rawDiff in setOf(2, 4) && rng.nextFloat() < 0.22f) {
                    if (simH >= simA) simH = simA + 3 else simA = simH + 3
                } else if (rawDiff in setOf(6, 8) && rng.nextFloat() < 0.18f) {
                    if (simH >= simA) simH = simA + 7 else simA = simH + 7
                } else if (rawDiff in NFL_KEY_NUMBERS && simH == simA) {
                    simH += 3
                }
            } else if (isLowScoringSport && simH == simA) {
                if (rng.nextFloat() < 0.52f) simH += 1 else simA += 1
            }

            if (simH > simA) homeWins++ else if (simH == simA && iter % 2 == 0) homeWins++

            val coverDiff = (simH - simA).toFloat() + evalHomeSpread
            when {
                abs(coverDiff) < 0.01f -> spreadPushes++
                coverDiff > 0f -> homeCovers++
            }

            val totDiff = (simH + simA).toFloat() - evalTotal
            when {
                abs(totDiff) < 0.01f -> totalPushes++
                totDiff > 0f -> overs++
            }
        }

        val validSpreadSims = (MONTE_CARLO_ITERATIONS - spreadPushes).coerceAtLeast(1)
        val validTotalSims = (MONTE_CARLO_ITERATIONS - totalPushes).coerceAtLeast(1)
        val rawHomeWinProb = (homeWins.toFloat() / MONTE_CARLO_ITERATIONS.toFloat()).coerceIn(0.06f, 0.94f)
        val rawHomeCoverProb = (homeCovers.toFloat() / validSpreadSims.toFloat()).coerceIn(0.18f, 0.82f)
        val rawOverProb = (overs.toFloat() / validTotalSims.toFloat()).coerceIn(0.18f, 0.82f)
        return Triple(rawHomeWinProb, rawHomeCoverProb, rawOverProb)
    }

    fun resolveHomeMarketSpread(event: LiveGameEvent): Float? {
        val rawVal = event.baselineMarginValue?.toFloat() ?: return null
        val text = event.baselineMarginText.orEmpty().uppercase(Locale.US)
        val awayNameUpper = event.awayName.uppercase(Locale.US)
        val homeNameUpper = event.homeName.uppercase(Locale.US)
        val awayAbbrUpper = event.awayAbbr.uppercase(Locale.US)
        val homeAbbrUpper = event.homeAbbr.uppercase(Locale.US)
        return when {
            (text.startsWith(awayNameUpper) || text.startsWith("$awayAbbrUpper ")) && text.contains("-") -> abs(rawVal)
            (text.startsWith(homeNameUpper) || text.startsWith("$homeAbbrUpper ")) && text.contains("-") -> -abs(rawVal)
            else -> rawVal
        }
    }

    fun formatTeamSpread(teamDisplayName: String, spread: Float): String {
        return when {
            abs(spread) < 0.25f -> "$teamDisplayName Pick'em"
            spread < 0f -> "$teamDisplayName ${String.format(Locale.US, "%.1f", spread)}"
            else -> "$teamDisplayName +${String.format(Locale.US, "%.1f", spread)}"
        }
    }

    fun probToFairMoneyline(prob: Double): String {
        val p = prob.coerceIn(0.05, 0.95)
        return if (p >= 0.5) {
            val ml = -((p / (1.0 - p)) * 100.0).roundToInt()
            ml.toString()
        } else {
            val ml = (((1.0 - p) / p) * 100.0).roundToInt()
            "+$ml"
        }
    }

    private fun parseIsoStartTimeEpoch(iso: String): Long {
        return LocalTimeFormatter.parseIsoToEpochMs(iso) ?: (System.currentTimeMillis() + 3_600_000L)
    }

    private fun formatUtcYmd(epochMs: Long): String {
        val sdf = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("America/New_York")
        }
        return sdf.format(java.util.Date(epochMs))
    }

    private fun round1(v: Float): Float = (v * 10f).roundToInt() / 10f
}
