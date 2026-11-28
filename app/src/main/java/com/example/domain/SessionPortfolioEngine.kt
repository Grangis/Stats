package com.example.domain

import com.example.model.ComboLeg
import com.example.model.CoverPlayOption
import com.example.model.EngineMode
import com.example.model.GameState
import com.example.model.GroundingSource
import com.example.model.LegArchetype
import com.example.model.LiveGameEvent
import com.example.model.MarketCategory
import com.example.model.PortfolioTab
import com.example.model.RecommendedComboCard
import com.example.model.SessionCoverPlan
import com.example.model.SessionSplitConfig
import com.example.model.SportLeague
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

import com.example.model.MarketGroup
import com.example.model.SelectionSide
import java.time.Instant

data class FullSessionPortfolioResult(
    val coverPlan: SessionCoverPlan,
    val fullSessionCards: List<RecommendedComboCard>,
    val highPayoutUpsideCards: List<RecommendedComboCard>,
    val builders2To3LegCards: List<RecommendedComboCard>,
    val moonshot6LegCards: List<RecommendedComboCard>,
    val moonshot8LegCards: List<RecommendedComboCard>,
    val moonshot10LegCards: List<RecommendedComboCard>,
    val usedBestAvailableFallback: Boolean,
    val usedUpcomingFallbackForLiveMode: Boolean = false,
    val isHoldFireLowEdgeBoard: Boolean = false,
    val bestBoardEvPct: Double = 0.0
) {
    fun cardsForTab(tab: PortfolioTab, moonshotLegCount: Int): List<RecommendedComboCard> {
        return when (tab) {
            PortfolioTab.FULL_SESSION_PLAN -> fullSessionCards
            PortfolioTab.HIGH_PAYOUT_UPSIDE -> highPayoutUpsideCards
            PortfolioTab.BUILDERS_2_3_LEG -> builders2To3LegCards
            PortfolioTab.MOONSHOTS_6_10_LEG -> when {
                moonshotLegCount >= 10 -> moonshot10LegCards.ifEmpty { moonshot8LegCards.ifEmpty { moonshot6LegCards } }
                moonshotLegCount >= 8 -> moonshot8LegCards.ifEmpty { moonshot6LegCards }
                else -> moonshot6LegCards
            }
        }
    }
}

/**
 * Deterministic + AI-merged Wide-Spectrum +EV Portfolio & Session Cover Builder.
 * Builds:
 * - Cover Your Session (Single High-Floor Lock -150..+105 + 2-Leg Anchor Double +100..+140)
 * - Full Session Plan (1x Core 3-4 Leg $10 Slip + 1x $5 Upside/Moonshot Flier)
 * - High-Payout Upside (3-4 Legs, +1000 to +4500 with Reasonable Suspicion catalysts)
 * - 2-3 Leg Builders (+220 to +600 high hit-rate slips)
 * - 6-10 Leg Moonshots (6, 8, and 10 leg cross-sport + Pro SGP tickets)
 * - Never-Empty Guarantee ("Best Available Lean" badge when < 8 primary legs pass).
 */
object SessionPortfolioEngine {

    fun buildCompletePortfolio(
        events: List<LiveGameEvent>,
        aiValidatedCards: List<RecommendedComboCard>,
        mode: EngineMode,
        splitConfig: SessionSplitConfig,
        groundingSources: List<GroundingSource>,
        includeUnpricedModelLeans: Boolean = false,
        selectedSportFilter: SportLeague? = null
    ): FullSessionPortfolioResult {
        val sportScopedEvents = if (selectedSportFilter != null) {
            events.filter { it.sport == selectedSportFilter }
        } else {
            events
        }
        val sportScopedAiCards = if (selectedSportFilter != null) {
            aiValidatedCards.filter { card -> card.legs.isNotEmpty() && card.legs.all { it.sport == selectedSportFilter } }
        } else {
            aiValidatedCards
        }

        val liveEligible = sportScopedEvents
            .filter { it.state == GameState.IN }
            .filter { it.hasAnyLiveBookmakerOdds || includeUnpricedModelLeans }

        val nonPostEligible = sportScopedEvents
            .filter { it.state != GameState.POST }
            .filter { it.hasAnyLiveBookmakerOdds || includeUnpricedModelLeans }

        var usedUpcomingFallback = false
        val eligibleEvents = when {
            mode != EngineMode.LIVE_ONLY -> nonPostEligible
            liveEligible.isNotEmpty() -> {
                // If All sports is selected, Live In-Play is on, ONLY Tier-3 Tennis is live,
                // and Tier-1/Tier-2 Pro/College upcoming slates exist, blend upcoming Tier-1/2 so NFL & NBA aren't buried!
                val hasLiveProOrCollege = liveEligible.any { it.sport.priorityTier <= 2 }
                val upcomingProOrCollege = nonPostEligible.filter { it.state == GameState.PRE && it.sport.priorityTier <= 2 }
                if (selectedSportFilter == null && !hasLiveProOrCollege && upcomingProOrCollege.isNotEmpty()) {
                    usedUpcomingFallback = true
                    (liveEligible + upcomingProOrCollege).distinctBy { it.eventId }
                } else {
                    liveEligible
                }
            }
            nonPostEligible.isNotEmpty() -> {
                // Selected sport (or entire slate) has 0 live in-play games right now -> show upcoming slate cleanly!
                usedUpcomingFallback = true
                nonPostEligible
            }
            else -> emptyList()
        }

        if (eligibleEvents.isEmpty()) {
            return FullSessionPortfolioResult(
                coverPlan = SessionCoverPlan(),
                fullSessionCards = emptyList(),
                highPayoutUpsideCards = emptyList(),
                builders2To3LegCards = emptyList(),
                moonshot6LegCards = emptyList(),
                moonshot8LegCards = emptyList(),
                moonshot10LegCards = emptyList(),
                usedBestAvailableFallback = false,
                usedUpcomingFallbackForLiveMode = false
            )
        }

        val distinctSportCount = eligibleEvents.map { it.sport }.distinct().size
        val effectiveBuildMode = when {
            mode == EngineMode.APEX_CROSS_SPORT && distinctSportCount <= 1 -> EngineMode.MIXED_SGC_CROSS
            mode == EngineMode.LIVE_ONLY && usedUpcomingFallback -> EngineMode.MIXED_SGC_CROSS
            else -> mode
        }

        val eventsById = eligibleEvents.associateBy { it.eventId }
        val aiLegs = sportScopedAiCards.flatMap { it.legs }
            .filter { it.eventId in eventsById && (it.hasBookmakerOdds || includeUnpricedModelLeans) }
        val candidatePool = buildWideSpectrumLegPool(eligibleEvents, aiLegs, includeUnpricedModelLeans)

        val primaryPassing = candidatePool.filter {
            it.archetype != LegArchetype.BEST_AVAILABLE_LEAN && it.hasBookmakerOdds && it.evPercent > 0.0
        }
        val usedFallback = primaryPassing.size < 8

        val workingPool = if (!usedFallback) {
            primaryPassing
        } else {
            (primaryPassing + candidatePool.filter { it.archetype == LegArchetype.BEST_AVAILABLE_LEAN })
                .distinctBy { "${it.eventId}_${it.marketCategory}_${it.selectionLabel}" }
                .sortedWith(
                    compareByDescending<ComboLeg> { it.hasBookmakerOdds }
                        .thenBy { it.sport.priorityTier }
                        .thenByDescending { it.evPercent }
                )
        }

        val coverPlan = buildSessionCoverPlan(eligibleEvents, candidatePool.filter { it.hasBookmakerOdds })

        // 1. Core 3-4 Leg Slips (merging AI validated cards first when available)
        val coreCards = buildCoreSlips(
            aiCards = sportScopedAiCards.filter { card -> card.legs.all { it.eventId in eventsById } },
            pool = workingPool,
            eventsById = eventsById,
            mode = effectiveBuildMode,
            splitConfig = splitConfig,
            groundingSources = groundingSources
        )

        // 2. High-Payout Upside (3-4 Legs combining Core/Anchor + 1-2 Reasonable Suspicion swings)
        val upsideCards = buildHighPayoutUpsideSlips(
            pool = workingPool,
            allCandidates = candidatePool,
            eventsById = eventsById,
            mode = effectiveBuildMode,
            groundingSources = groundingSources
        )

        // 3. 2-3 Leg High Hit-Rate Builders (+220 to +600)
        val builderCards = buildTwoToThreeLegBuilders(
            pool = workingPool,
            eventsById = eventsById,
            mode = effectiveBuildMode,
            groundingSources = groundingSources
        )

        // 4. 6, 8, and 10 Leg Moonshots (max 2 legs per pro game, 1 per college game)
        val moon6 = buildMoonshotTickets(workingPool, candidatePool, eventsById, effectiveBuildMode, targetLegs = 6, groundingSources = groundingSources)
        val moon8 = buildMoonshotTickets(workingPool, candidatePool, eventsById, effectiveBuildMode, targetLegs = 8, groundingSources = groundingSources)
        val moon10 = buildMoonshotTickets(workingPool, candidatePool, eventsById, effectiveBuildMode, targetLegs = 10, groundingSources = groundingSources)

        val rankedCore = coreCards.sortedWith(
            compareByDescending<RecommendedComboCard> { it.expectedLogGrowth }.thenByDescending { it.evPercent }
        )
        val rankedUpside = upsideCards.sortedWith(
            compareByDescending<RecommendedComboCard> { it.expectedLogGrowth }.thenByDescending { it.evPercent }
        )
        val rankedBuilders = builderCards.sortedWith(
            compareByDescending<RecommendedComboCard> { it.expectedLogGrowth }.thenByDescending { it.evPercent }
        )
        val rankedMoon6 = moon6.sortedWith(
            compareByDescending<RecommendedComboCard> { it.expectedLogGrowth }.thenByDescending { it.evPercent }
        )
        val rankedMoon8 = moon8.sortedWith(
            compareByDescending<RecommendedComboCard> { it.expectedLogGrowth }.thenByDescending { it.evPercent }
        )
        val rankedMoon10 = moon10.sortedWith(
            compareByDescending<RecommendedComboCard> { it.expectedLogGrowth }.thenByDescending { it.evPercent }
        )

        // Full Session Plan Default: 1x Core 3-4 Leg Slip ($10) + 1x Upside/Moonshot Flier ($5)
        val primaryCore = rankedCore.firstOrNull()?.copy(
            recommendedStakeUsd = 10,
            portfolioTier = PortfolioTab.FULL_SESSION_PLAN,
            strategyTag = "CORE $10 SESSION TICKET • ${rankedCore.first().strategyTag}"
        )
        val primaryFlier = (rankedUpside.firstOrNull() ?: rankedMoon6.firstOrNull() ?: rankedCore.getOrNull(1))?.copy(
            cardId = "session_flier_${(rankedUpside.firstOrNull() ?: rankedMoon6.firstOrNull() ?: rankedCore.firstOrNull())?.cardId.orEmpty()}",
            recommendedStakeUsd = 5,
            portfolioTier = PortfolioTab.FULL_SESSION_PLAN,
            strategyTag = "UPSIDE $5 FLIER • REASONABLE SUSPICION"
        )
        val fullSession = listOfNotNull(primaryCore, primaryFlier).ifEmpty { rankedCore }

        // V7 Hold Fire Gate: If zero priced candidate parlays exceed +2.0% EV, trigger HOLD FIRE — LOW EDGE BOARD
        val allBuiltPricedEvs = (fullSession + rankedUpside + rankedBuilders + rankedMoon6)
            .filter { !it.hasUnpricedModelLeans }
            .map { it.evPercent }
        val isHoldFire = CopulaAndKellyEngine.shouldHoldFireBoard(allBuiltPricedEvs)
        val maxEv = allBuiltPricedEvs.maxOrNull() ?: 0.0

        return FullSessionPortfolioResult(
            coverPlan = coverPlan,
            fullSessionCards = fullSession,
            highPayoutUpsideCards = rankedUpside.ifEmpty { rankedCore },
            builders2To3LegCards = rankedBuilders.ifEmpty { rankedCore },
            moonshot6LegCards = rankedMoon6.ifEmpty { rankedUpside.ifEmpty { rankedCore } },
            moonshot8LegCards = rankedMoon8.ifEmpty { rankedMoon6.ifEmpty { rankedCore } },
            moonshot10LegCards = rankedMoon10.ifEmpty { rankedMoon8.ifEmpty { rankedMoon6.ifEmpty { rankedCore } } },
            usedBestAvailableFallback = usedFallback,
            usedUpcomingFallbackForLiveMode = usedUpcomingFallback,
            isHoldFireLowEdgeBoard = isHoldFire,
            bestBoardEvPct = maxEv
        )
    }

    private fun buildWideSpectrumLegPool(
        events: List<LiveGameEvent>,
        aiLegs: List<ComboLeg>,
        includeUnpricedModelLeans: Boolean
    ): List<ComboLeg> {
        val out = mutableListOf<ComboLeg>()
        out.addAll(aiLegs)

        for (ev in events) {
            if (ev.isLivePreGameOddsLocked) continue
            val syn = ev.syntheticLine ?: continue
            val kickoff = ev.localKickoffLabel.ifBlank { ev.statusDetail }
            val postedSpread = ev.baselineMarginValue
                ?.takeIf { CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(it) }
                ?: syn.marketHomeSpread.toDouble()
                    .takeIf { ev.hasLiveBookmakerSpread && CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(it) }
            val postedTotal = ev.baselineTotalValue
                ?.takeIf { CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(it) }
                ?: syn.marketTotal.toDouble()
                    .takeIf { ev.hasLiveBookmakerTotal && CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(it) }

            val hasBookSpread = ev.hasLiveBookmakerSpread && postedSpread != null
            val hasBookTotal = ev.hasLiveBookmakerTotal && postedTotal != null
            val hasBookMl = ev.hasLiveBookmakerMoneyline && (ev.homeMoneylineOdds != null || ev.awayMoneylineOdds != null)

            val homeInjuryShock = ev.ruledOutKeyPlayers.any {
                val p = it.split("|")
                p.getOrNull(0).equals(ev.homeAbbr, ignoreCase = true) || p.getOrNull(1).equals(ev.homeName, ignoreCase = true)
            }
            val awayInjuryShock = ev.ruledOutKeyPlayers.any {
                val p = it.split("|")
                p.getOrNull(0).equals(ev.awayAbbr, ignoreCase = true) || p.getOrNull(1).equals(ev.awayName, ignoreCase = true)
            }

            if (!ev.hasAnyLiveBookmakerOdds) {
                if (!includeUnpricedModelLeans) continue
                val pickHome = syn.trueHomeWinPct >= 50.0
                if ((pickHome && homeInjuryShock) || (!pickHome && awayInjuryShock)) continue
                val favName = if (pickHome) ev.homeName else ev.awayName
                val favPct = if (pickHome) syn.trueHomeWinPct else (100.0 - syn.trueHomeWinPct)
                val targetAm = syn.targetEntryAmericanOdds
                    ?: RecommendedComboCard.computePlayableTargetAmericanOdds(favPct / 100.0, 0.04)
                if (targetAm in ComboValidator.HARD_FLOOR_ODDS..ComboValidator.HARD_CEILING_ODDS) {
                    makeLegCandidate(
                        ev = ev,
                        kickoff = kickoff,
                        category = MarketCategory.MATCH_WINNER,
                        marketGroup = MarketGroup.MATCH_WINNER,
                        selectionSide = if (pickHome) SelectionSide.HOME else SelectionSide.AWAY,
                        participantName = favName,
                        numericLine = null,
                        selection = "$favName Moneyline (Model Lean)",
                        amOdds = targetAm,
                        trueHitPct = favPct,
                        passesLeagueEdgeRule = false,
                        hasBookmakerOdds = false,
                        rationale = "${syn.conditionsAdjustmentNote ?: "Historical rating"} • ${syn.playableEntryBadge.orEmpty()}."
                    )?.let { out.add(it) }
                }
                continue
            }

            val spreadEdgePts = if (hasBookSpread) abs(syn.marketHomeSpread - syn.syntheticSpread) else 0f
            val totalEdgePts = if (hasBookTotal) abs(syn.marketTotal - syn.syntheticTotal) else 0f
            val passesCollegePrimary = !ev.sport.isCollege || spreadEdgePts >= 2.0f || totalEdgePts >= 2.0f

            // A. Verified `.0`/`.5` Bookmaker Spread Candidate ONLY
            if (hasBookSpread && postedSpread != null) {
                val homeCoverPct = syn.trueHomeCoverPct
                val awayCoverPct = (100.0 - homeCoverPct)
                val pickHomeSpread = homeCoverPct >= awayCoverPct
                if (!((pickHomeSpread && homeInjuryShock) || (!pickHomeSpread && awayInjuryShock))) {
                    val chosenSpreadPct = if (pickHomeSpread) homeCoverPct else awayCoverPct
                    val chosenSpreadOdds = if (pickHomeSpread) ev.spreadHomeOdds else ev.spreadAwayOdds
                    if (chosenSpreadOdds != null) {
                        val chosenSpreadLine = if (pickHomeSpread) syn.marketHomeSpread.toDouble() else -syn.marketHomeSpread.toDouble()
                        if (CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(chosenSpreadLine)) {
                            val chosenTeamFull = if (pickHomeSpread) ev.homeName else ev.awayName
                            val spreadSelection = formatSpreadLabel(chosenTeamFull, chosenSpreadLine.toFloat())
                            makeLegCandidate(
                                ev = ev,
                                kickoff = kickoff,
                                category = MarketCategory.MARGIN_SPREAD,
                                marketGroup = MarketGroup.SPREAD,
                                selectionSide = if (pickHomeSpread) SelectionSide.HOME else SelectionSide.AWAY,
                                participantName = chosenTeamFull,
                                numericLine = chosenSpreadLine,
                                selection = spreadSelection,
                                amOdds = chosenSpreadOdds.coerceIn(-155, 135),
                                trueHitPct = chosenSpreadPct,
                                passesLeagueEdgeRule = passesCollegePrimary,
                                hasBookmakerOdds = true,
                                rationale = "10k-sim projects ${ev.awayName} ${syn.predAwayPts} – ${ev.homeName} ${syn.predHomePts} (${syn.comparisonBarText})."
                            )?.let { out.add(it) }
                        }
                    }
                }
            }

            // B. Verified `.0`/`.5` Bookmaker Over / Under Candidate ONLY
            if (hasBookTotal && postedTotal != null) {
                val overPct = syn.trueOverPct
                val underPct = 100.0 - overPct
                val pickOver = overPct >= underPct
                val chosenTotPct = if (pickOver) overPct else underPct
                val chosenTotOdds = if (pickOver) ev.overOdds else ev.underOdds
                if (chosenTotOdds != null && CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(postedTotal)) {
                    val totSelection = if (pickOver) "Over $postedTotal" else "Under $postedTotal"
                    makeLegCandidate(
                        ev = ev,
                        kickoff = kickoff,
                        category = MarketCategory.TOTAL_OVER_UNDER,
                        marketGroup = MarketGroup.TOTAL,
                        selectionSide = if (pickOver) SelectionSide.OVER else SelectionSide.UNDER,
                        participantName = ev.matchupTitle,
                        numericLine = postedTotal,
                        selection = totSelection,
                        amOdds = chosenTotOdds.coerceIn(-155, 135),
                        trueHitPct = chosenTotPct,
                        passesLeagueEdgeRule = passesCollegePrimary,
                        hasBookmakerOdds = true,
                        rationale = "Projected combined score ${syn.syntheticTotal} vs posted book total $postedTotal."
                    )?.let { out.add(it) }
                }
            }

            // C. Verified Bookmaker Moneyline Candidates ONLY (strictly require real posted moneyline price)
            val realHomeMl = ev.homeMoneylineOdds
            val realAwayMl = ev.awayMoneylineOdds

            if (hasBookMl && !homeInjuryShock && realHomeMl != null &&
                realHomeMl in ComboValidator.HARD_FLOOR_ODDS..ComboValidator.HARD_CEILING_ODDS
            ) {
                makeLegCandidate(
                    ev = ev,
                    kickoff = kickoff,
                    category = MarketCategory.MATCH_WINNER,
                    marketGroup = MarketGroup.MATCH_WINNER,
                    selectionSide = SelectionSide.HOME,
                    participantName = ev.homeName,
                    numericLine = null,
                    selection = "${ev.homeName} Moneyline",
                    amOdds = realHomeMl,
                    trueHitPct = syn.trueHomeWinPct,
                    passesLeagueEdgeRule = true,
                    hasBookmakerOdds = true,
                    rationale = "${ev.homeName} wins ${syn.trueHomeWinPct}% of 10,000 simulations (Fair ML ${syn.fairHomeMoneyline})."
                )?.let { out.add(it) }
            }

            val awayWinPct = ((100.0 - syn.trueHomeWinPct) * 10.0).roundToInt() / 10.0
            if (hasBookMl && !awayInjuryShock && realAwayMl != null &&
                realAwayMl in ComboValidator.HARD_FLOOR_ODDS..ComboValidator.HARD_CEILING_ODDS
            ) {
                makeLegCandidate(
                    ev = ev,
                    kickoff = kickoff,
                    category = MarketCategory.MATCH_WINNER,
                    marketGroup = MarketGroup.MATCH_WINNER,
                    selectionSide = SelectionSide.AWAY,
                    participantName = ev.awayName,
                    numericLine = null,
                    selection = "${ev.awayName} Moneyline",
                    amOdds = realAwayMl,
                    trueHitPct = awayWinPct,
                    passesLeagueEdgeRule = true,
                    hasBookmakerOdds = true,
                    rationale = "${ev.awayName} live/upset win rate ${awayWinPct}% across 10,000 simulations."
                )?.let { out.add(it) }
            }
        }

        return out
            .distinctBy { "${it.eventId}_${it.marketCategory}_${it.selectionLabel}" }
            .sortedWith(
                compareByDescending<ComboLeg> { it.hasBookmakerOdds }
                    .thenBy { if (it.archetype == LegArchetype.BEST_AVAILABLE_LEAN) 1 else 0 }
                    .thenBy { it.sport.priorityTier }
                    .thenByDescending { it.evPercent }
            )
    }

    private fun makeLegCandidate(
        ev: LiveGameEvent,
        kickoff: String,
        category: MarketCategory,
        marketGroup: MarketGroup,
        selectionSide: SelectionSide,
        participantName: String,
        numericLine: Double?,
        selection: String,
        amOdds: Int,
        trueHitPct: Double,
        passesLeagueEdgeRule: Boolean,
        hasBookmakerOdds: Boolean,
        rationale: String
    ): ComboLeg? {
        if (amOdds < ComboValidator.HARD_FLOOR_ODDS || amOdds > ComboValidator.HARD_CEILING_ODDS) return null
        if (ev.sport.isCollege && category == MarketCategory.PRO_PLAYER_BENCHMARK) return null
        if (marketGroup != MarketGroup.MATCH_WINNER && !CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(numericLine)) {
            return null
        }

        val isLowScoring = ev.sport == SportLeague.NHL ||
            ev.sport == SportLeague.MLB ||
            ev.sport == SportLeague.TENNIS_ATP ||
            ev.sport == SportLeague.TENNIS_WTA
        val sharpEval = SharpConsensusEngine.evaluateMarketSide(
            quotes = ev.multiBookQuotes,
            marketGroup = marketGroup,
            selectionSide = selectionSide,
            referenceLine = numericLine,
            isLowScoringSport = isLowScoring
        )

        val effectiveOdds = sharpEval?.fanduelOdds ?: amOdds
        val dec = RecommendedComboCard.americanToDecimalOdds(effectiveOdds)
        val implied = 1.0 / dec
        val trueProb = (trueHitPct / 100.0).coerceIn(0.15, 0.86)
        val evPct = if (hasBookmakerOdds) {
            (((trueProb * dec) - 1.0) * 1000.0).roundToInt() / 10.0
        } else {
            0.0
        }
        val trap = ComboValidator.estimateHeuristicTrapRisk(ev, category, effectiveOdds)
        val steamCat = if (sharpEval?.hasSteamLag == true) "Sharp Consensus Steam Lag" else null
        val catalyst = ComboValidator.detectGameScriptCatalyst(ev, selection, steamCat)

        val finalArchetype = if (!hasBookmakerOdds) {
            LegArchetype.BEST_AVAILABLE_LEAN
        } else {
            val primaryArchetype = if (passesLeagueEdgeRule) {
                ComboValidator.classifyArchetype(
                    americanOdds = effectiveOdds,
                    trueProb = trueProb,
                    impliedProb = implied,
                    evPct = evPct,
                    trapScore = trap,
                    catalyst = catalyst,
                    allowBestAvailableFallback = false
                )
            } else null

            primaryArchetype ?: ComboValidator.classifyArchetype(
                americanOdds = effectiveOdds,
                trueProb = trueProb,
                impliedProb = implied,
                evPct = evPct,
                trapScore = trap,
                catalyst = catalyst,
                allowBestAvailableFallback = true
            ) ?: return null
        }

        val oddsText = RecommendedComboCard.formatAmericanOdds(effectiveOdds)
        val benchmarkLabel = when {
            !hasBookmakerOdds -> ev.syntheticLine?.playableEntryBadge ?: "Playable at $oddsText+"
            sharpEval?.bestLineBadge != null -> "FanDuel $oddsText • ${sharpEval.bestLineBadge}"
            else -> "FanDuel $oddsText"
        }
        val commenceMs = runCatching { Instant.parse(ev.startTimeIso).toEpochMilli() }
            .getOrDefault(System.currentTimeMillis())
        val sharpProb = sharpEval?.sharpProb ?: when (marketGroup) {
            MarketGroup.MATCH_WINNER -> ev.sharpHomeWinProb?.let { if (selectionSide == SelectionSide.HOME) it else 1.0 - it }
            MarketGroup.SPREAD -> ev.sharpHomeCoverProb?.let { if (selectionSide == SelectionSide.HOME) it else 1.0 - it }
            MarketGroup.TOTAL -> ev.sharpOverProb?.let { if (selectionSide == SelectionSide.OVER) it else 1.0 - it }
            else -> null
        } ?: trueProb

        val leg = ComboLeg(
            legId = "${ev.eventId}_${category.name}_${selection.hashCode()}",
            eventId = ev.eventId,
            sport = ev.sport,
            matchup = ev.matchupTitle,
            awayTeamFull = ev.awayName,
            homeTeamFull = ev.homeName,
            awayLogoUrl = ev.awayLogoUrl,
            homeLogoUrl = ev.homeLogoUrl,
            kickoffLabel = kickoff,
            marketCategory = category,
            selectionLabel = selection,
            benchmarkLine = benchmarkLabel,
            americanOdds = effectiveOdds,
            decimalOdds = ((dec * 10000.0).roundToInt() / 10000.0),
            estimatedLegHitPct = ((trueProb * 1000.0).roundToInt() / 10.0),
            evPercent = evPct,
            archetype = finalArchetype,
            catalystBadge = if (finalArchetype == LegArchetype.REASONABLE_SUSPICION_SWING || catalyst != null) catalyst else null,
            zeroBiasRationale = rationale,
            liveStateFactor = ev.statusDetail,
            historicalEfficiencyFactor = ev.efficiencySummary.ifBlank {
                ev.syntheticLine?.conditionsAdjustmentNote ?: "Season & Recent Form Power Rating Differential"
            },
            externalWeatherRestFactor = listOfNotNull(
                ev.syntheticLine?.restAdvantageNote,
                ev.syntheticLine?.conditionsAdjustmentNote,
                ev.weather?.summaryBadge
            ).distinct().joinToString(" • ").ifBlank { "Indoor Arena" },
            correlationNote = if (hasBookmakerOdds) "Uncorrelated +EV market edge" else "Unpriced Model Fair Line Lean",
            syntheticComparisonText = ev.syntheticLine?.comparisonBarText,
            trapRiskScore = trap,
            hasBookmakerOdds = hasBookmakerOdds,
            targetEntryBadge = ev.syntheticLine?.playableEntryBadge,
            sportKey = ev.oddsSportKey.ifBlank { ev.sport.defaultOddsSportKey },
            espnLeaguePath = "${ev.sport.sportPath}/${ev.sport.leaguePath}",
            espnEventId = ev.eventId,
            commenceTimeIso = ev.startTimeIso,
            commenceTimeMs = commenceMs,
            marketGroup = marketGroup,
            selectionSide = selectionSide,
            participantName = participantName,
            numericLine = numericLine,
            bookmakerKey = sharpEval?.bestRetailBookKey ?: "fanduel",
            rawProb = trueProb,
            calibratedProb = trueProb,
            sharpConsensusProb = sharpProb,
            bestAltBookKey = sharpEval?.bestRetailBookKey,
            bestAltBookName = sharpEval?.bestRetailBookTitle,
            bestAltBookOdds = sharpEval?.bestRetailOdds,
            bestAltBookLine = sharpEval?.bestRetailLine,
            bestLineBadge = sharpEval?.bestLineBadge,
            hasSteamLag = sharpEval?.hasSteamLag == true,
            opposingBestBookName = sharpEval?.opposingBestBookTitle,
            opposingBestAmericanOdds = sharpEval?.opposingBestOdds,
            perBookLegDecimalOdds = sharpEval?.perBookDecimalOdds?.takeIf { it.isNotEmpty() } ?: mapOf("fanduel" to dec)
        )
        return leg.copy(legHash = leg.computedLegHash())
    }

    private fun buildSessionCoverPlan(
        events: List<LiveGameEvent>,
        allLegs: List<ComboLeg>
    ): SessionCoverPlan {
        if (events.isEmpty() || allLegs.isEmpty()) return SessionCoverPlan()

        // Option 1 — Single High-Floor Lock (-150 to +105, TrapRiskScore < 20)
        val singleCandidates = allLegs.filter {
            it.americanOdds in -150..105 && (it.trapRiskScore ?: 18) < 20
        }.sortedWith(
            compareBy<ComboLeg> { it.sport.priorityTier }
                .thenByDescending { it.estimatedLegHitPct + it.evPercent * 0.6 }
        )
        val topSingle = singleCandidates.firstOrNull() ?: allLegs
            .filter { it.americanOdds in -175..115 }
            .maxByOrNull { it.estimatedLegHitPct }

        val optionOne = topSingle?.let { leg ->
            CoverPlayOption(
                optionId = "cover_single_${leg.eventId}",
                badgeTitle = "OPTION 1 • SINGLE HIGH-FLOOR LOCK",
                headlineLabel = leg.selectionLabel,
                americanOddsLabel = RecommendedComboCard.formatAmericanOdds(leg.americanOdds),
                decimalOdds = leg.decimalOdds,
                simulatedWinPct = leg.estimatedLegHitPct,
                evPercent = leg.evPercent,
                trapRiskScore = (leg.trapRiskScore ?: 14).coerceAtMost(19),
                legs = listOf(leg),
                whyShouldHit = "Highest-floor straight play on the board (${leg.estimatedLegHitPct}% simulated hit rate, +${leg.evPercent}% EV, Trap Risk ${(leg.trapRiskScore ?: 14).coerceAtMost(19)}/100). ${leg.zeroBiasRationale}"
            )
        }

        // Option 2 — 2-Leg Anchor Double (+100 to +140 Combined from top 2 uncorrelated Archetype A favorites -290..-185)
        val strictAnchors = allLegs.filter {
            it.archetype == LegArchetype.HIGH_FLOOR_ANCHOR && it.americanOdds in -290..-185
        }.sortedWith(
            compareBy<ComboLeg> { it.sport.priorityTier }
                .thenByDescending { it.estimatedLegHitPct }
        )
        val widerAnchors = allLegs.filter {
            it.americanOdds in ComboValidator.HARD_FLOOR_ODDS..-155 && (it.trapRiskScore ?: 20) <= 25
        }.sortedWith(
            compareBy<ComboLeg> { it.sport.priorityTier }
                .thenByDescending { it.estimatedLegHitPct }
        )

        val anchorSource = if (strictAnchors.map { it.eventId }.distinct().size >= 2) strictAnchors else widerAnchors
        val pickedTwo = mutableListOf<ComboLeg>()
        for (cand in anchorSource) {
            if (pickedTwo.none { it.eventId == cand.eventId }) {
                pickedTwo.add(cand)
                if (pickedTwo.size == 2) break
            }
        }
        // Fallback to top 2 highest-hit uncorrelated legs if slate has fewer heavy ML favorites
        if (pickedTwo.size < 2) {
            for (cand in allLegs.sortedByDescending { it.estimatedLegHitPct }) {
                if (pickedTwo.none { it.eventId == cand.eventId }) {
                    pickedTwo.add(cand)
                    if (pickedTwo.size == 2) break
                }
            }
        }

        val optionTwo = if (pickedTwo.size == 2) {
            val l1 = pickedTwo[0]
            val l2 = pickedTwo[1]
            val combinedDec = ((l1.decimalOdds * l2.decimalOdds) * 100.0).roundToInt() / 100.0
            val rawJoint = (l1.estimatedLegHitPct / 100.0) * (l2.estimatedLegHitPct / 100.0)
            val simWinPct = ((rawJoint * 1000.0).roundToInt() / 10.0)
            val combEv = (((rawJoint * combinedDec) - 1.0) * 1000.0).roundToInt() / 10.0
            val maxTrap = maxOf(l1.trapRiskScore ?: 16, l2.trapRiskScore ?: 16).coerceAtMost(25)
            CoverPlayOption(
                optionId = "cover_double_${l1.eventId}_${l2.eventId}",
                badgeTitle = "OPTION 2 • 2-LEG ANCHOR DOUBLE",
                headlineLabel = "${l1.selectionLabel} + ${l2.selectionLabel}",
                americanOddsLabel = RecommendedComboCard.decimalToAmericanOdds(combinedDec),
                decimalOdds = combinedDec,
                simulatedWinPct = simWinPct,
                evPercent = combEv,
                trapRiskScore = maxTrap,
                legs = pickedTwo,
                whyShouldHit = "Pairs 2 uncorrelated high-floor anchors (${l1.estimatedLegHitPct}% & ${l2.estimatedLegHitPct}%) into a ${RecommendedComboCard.decimalToAmericanOdds(combinedDec)} double ($simWinPct% combined win rate) built to wipe out today's parlay risk."
            )
        } else null

        return SessionCoverPlan(
            singleHighFloorLock = optionOne,
            twoLegAnchorDouble = optionTwo
        )
    }

    private fun buildCoreSlips(
        aiCards: List<RecommendedComboCard>,
        pool: List<ComboLeg>,
        eventsById: Map<String, LiveGameEvent>,
        mode: EngineMode,
        splitConfig: SessionSplitConfig,
        groundingSources: List<GroundingSource>
    ): List<RecommendedComboCard> {
        val targetCount = splitConfig.cardCount.coerceIn(1, 4)
        val out = mutableListOf<RecommendedComboCard>()
        out.addAll(aiCards.take(targetCount))

        val coreEligible = pool.filter {
            it.archetype != LegArchetype.REASONABLE_SUSPICION_SWING || it.americanOdds <= 210
        }.ifEmpty { pool }

        var rotation = 0
        while (out.size < targetCount && coreEligible.size >= 2) {
            val picked = selectCompatibleLegs(
                source = rotateList(coreEligible, rotation * 2),
                desiredCount = if (eventsById.size >= 3) 3 else 2,
                mode = mode,
                eventsById = eventsById
            )
            rotation++
            if (picked.size < 2) break
            val sig = picked.map { "${it.eventId}_${it.selectionLabel}" }.sorted().joinToString("|")
            if (out.any { c -> c.legs.map { "${it.eventId}_${it.selectionLabel}" }.sorted().joinToString("|") == sig }) {
                if (rotation > 5) break else continue
            }
            val base = RecommendedComboCard(
                cardId = "core_ev_${out.size + 1}_${picked.first().eventId}",
                title = "Core +EV ${picked.size}-Leg Parlay #${out.size + 1}",
                strategyTag = if (picked.any { it.archetype == LegArchetype.BEST_AVAILABLE_LEAN }) {
                    "BEST AVAILABLE LEAN • +EV RANKED"
                } else {
                    "WIDE-SPECTRUM CORE +EV"
                },
                legs = picked,
                combinedMultiplier = 6.0,
                coinFlipBaselinePct = 12.5,
                modelProjectedHitPct = 20.0,
                edgeDeltaPct = 7.5,
                correlationSummary = "",
                portfolioTier = PortfolioTab.FULL_SESSION_PLAN,
                groundingSources = groundingSources.take(4)
            )
            out.add(ComboValidator.assembleCardMetrics(base, picked, eventsById, mode, groundingSources = groundingSources))
            if (rotation > 6) break
        }
        return out
    }

    private fun buildHighPayoutUpsideSlips(
        pool: List<ComboLeg>,
        allCandidates: List<ComboLeg>,
        eventsById: Map<String, LiveGameEvent>,
        mode: EngineMode,
        groundingSources: List<GroundingSource>
    ): List<RecommendedComboCard> {
        val swings = allCandidates.filter {
            it.archetype == LegArchetype.REASONABLE_SUSPICION_SWING ||
                (it.americanOdds >= 135 && !it.catalystBadge.isNullOrBlank() && it.evPercent >= 1.5)
        }.sortedByDescending { it.evPercent }

        val anchorsAndCore = pool.filter { it.americanOdds <= 179 }
        val built = mutableListOf<RecommendedComboCard>()

        for (slipIdx in 0..1) {
            val chosen = mutableListOf<ComboLeg>()
            val rotatedSwings = rotateList(swings, slipIdx)
            for (sw in rotatedSwings) {
                if (canAddLeg(chosen, sw, mode, eventsById)) {
                    chosen.add(sw)
                    if (chosen.size >= 2) break
                }
            }
            val rotatedCore = rotateList(anchorsAndCore.ifEmpty { pool }, slipIdx * 2)
            for (c in rotatedCore) {
                if (chosen.size >= 4) break
                if (canAddLeg(chosen, c, mode, eventsById)) {
                    chosen.add(c)
                }
            }
            if (chosen.size < 3 && pool.size >= 3) {
                for (c in rotateList(pool, slipIdx)) {
                    if (chosen.size >= 4) break
                    if (canAddLeg(chosen, c, mode, eventsById)) chosen.add(c)
                }
            }
            if (chosen.size < 2) continue
            val base = RecommendedComboCard(
                cardId = "upside_${slipIdx + 1}_${chosen.first().eventId}",
                title = "Reasonable Suspicion Upside #${slipIdx + 1} (${chosen.size}-Leg)",
                strategyTag = "HIGH-PAYOUT UPSIDE • CATALYST BACKED",
                legs = chosen,
                combinedMultiplier = 12.0,
                coinFlipBaselinePct = 6.0,
                modelProjectedHitPct = 11.0,
                edgeDeltaPct = 5.0,
                correlationSummary = "",
                recommendedStakeUsd = 5,
                portfolioTier = PortfolioTab.HIGH_PAYOUT_UPSIDE,
                groundingSources = groundingSources.take(4)
            )
            built.add(ComboValidator.assembleCardMetrics(base, chosen, eventsById, mode, groundingSources = groundingSources))
        }
        return built.distinctBy { c -> c.legs.map { "${it.eventId}_${it.selectionLabel}" }.sorted().joinToString("|") }
    }

    private fun buildTwoToThreeLegBuilders(
        pool: List<ComboLeg>,
        eventsById: Map<String, LiveGameEvent>,
        mode: EngineMode,
        groundingSources: List<GroundingSource>
    ): List<RecommendedComboCard> {
        val highHitPool = pool.filter { it.americanOdds in ComboValidator.HARD_FLOOR_ODDS..135 }
            .sortedWith(
                compareBy<ComboLeg> { it.sport.priorityTier }
                    .thenByDescending { it.estimatedLegHitPct + it.evPercent * 0.5 }
            )
            .ifEmpty { pool }

        val built = mutableListOf<RecommendedComboCard>()
        listOf(2, 3).forEachIndexed { idx, legCount ->
            val picked = selectCompatibleLegs(rotateList(highHitPool, idx * 2), legCount, mode, eventsById)
            if (picked.size >= 2) {
                val base = RecommendedComboCard(
                    cardId = "builder_${legCount}L_${picked.first().eventId}",
                    title = "${picked.size}-Leg Bankroll Builder",
                    strategyTag = "${picked.size}-LEG HIGH HIT-RATE BUILDER",
                    legs = picked,
                    combinedMultiplier = 3.5,
                    coinFlipBaselinePct = 25.0,
                    modelProjectedHitPct = 36.0,
                    edgeDeltaPct = 11.0,
                    correlationSummary = "",
                    recommendedStakeUsd = 10,
                    portfolioTier = PortfolioTab.BUILDERS_2_3_LEG,
                    groundingSources = groundingSources.take(4)
                )
                built.add(ComboValidator.assembleCardMetrics(base, picked, eventsById, mode, groundingSources = groundingSources))
            }
        }
        return built.distinctBy { c -> c.legs.map { "${it.eventId}_${it.selectionLabel}" }.sorted().joinToString("|") }
    }

    private fun buildMoonshotTickets(
        pool: List<ComboLeg>,
        allCandidates: List<ComboLeg>,
        eventsById: Map<String, LiveGameEvent>,
        mode: EngineMode,
        targetLegs: Int,
        groundingSources: List<GroundingSource>
    ): List<RecommendedComboCard> {
        // Prioritize strictly positive-EV priced legs first; never pad Moonshots with negative-EV filler
        // when positive-EV legs already form a valid 4+ leg Moonshot!
        val positiveEvCandidates = (pool + allCandidates)
            .filter { it.hasBookmakerOdds && it.evPercent >= 0.5 }
            .distinctBy { "${it.eventId}_${it.marketCategory}_${it.selectionLabel}" }
            .sortedWith(
                compareBy<ComboLeg> { it.sport.priorityTier }
                    .thenByDescending { it.evPercent }
            )

        val positivePicked = selectCompatibleLegs(positiveEvCandidates, targetLegs, mode, eventsById)
        val picked = if (positivePicked.size >= 4) {
            positivePicked
        } else {
            val fallbackMerged = (positiveEvCandidates + pool + allCandidates)
                .distinctBy { "${it.eventId}_${it.marketCategory}_${it.selectionLabel}" }
                .sortedWith(
                    compareByDescending<ComboLeg> { it.evPercent >= 0.0 }
                        .thenBy { it.sport.priorityTier }
                        .thenByDescending { it.evPercent }
                )
            selectCompatibleLegs(fallbackMerged, targetLegs, mode, eventsById)
        }
        if (picked.size < 4) return emptyList()

        val base = RecommendedComboCard(
            cardId = "moonshot_${picked.size}L_${picked.first().eventId}",
            title = "${picked.size}-Leg Cross-Sport + SGP Moonshot",
            strategyTag = "${picked.size}-LEG MOONSHOT TICKET",
            legs = picked,
            combinedMultiplier = 45.0,
            coinFlipBaselinePct = 1.5,
            modelProjectedHitPct = 3.2,
            edgeDeltaPct = 1.7,
            correlationSummary = "",
            recommendedStakeUsd = 5,
            portfolioTier = PortfolioTab.MOONSHOTS_6_10_LEG,
            groundingSources = groundingSources.take(4)
        )
        return listOf(ComboValidator.assembleCardMetrics(base, picked, eventsById, mode, groundingSources = groundingSources))
    }

    private fun selectCompatibleLegs(
        source: List<ComboLeg>,
        desiredCount: Int,
        mode: EngineMode,
        eventsById: Map<String, LiveGameEvent>
    ): List<ComboLeg> {
        val chosen = mutableListOf<ComboLeg>()
        // Pass 1: 1 leg per distinct game first for clean cross-game diversification
        for (cand in source) {
            if (chosen.size >= desiredCount) break
            if (chosen.none { it.eventId == cand.eventId } && canAddLeg(chosen, cand, mode, eventsById)) {
                chosen.add(cand)
            }
        }
        // Pass 2: Allow positively correlated 2nd leg on Pro games (max 2 legs per pro game, never college)
        if (chosen.size < desiredCount && mode != EngineMode.APEX_CROSS_SPORT) {
            for (cand in source) {
                if (chosen.size >= desiredCount) break
                if (cand !in chosen && canAddLeg(chosen, cand, mode, eventsById)) {
                    val sameGame = chosen.filter { it.eventId == cand.eventId }
                    val enriched = if (sameGame.isNotEmpty()) {
                        cand.copy(
                            correlationNote = "Correlated Pro SGP script paired with ${sameGame.first().selectionLabel}."
                        )
                    } else cand
                    chosen.add(enriched)
                }
            }
        }
        return chosen
    }

    private fun canAddLeg(
        existing: List<ComboLeg>,
        candidate: ComboLeg,
        mode: EngineMode,
        eventsById: Map<String, LiveGameEvent>
    ): Boolean {
        val ev = eventsById[candidate.eventId] ?: return false
        if (mode == EngineMode.APEX_CROSS_SPORT && existing.any { it.sport == ev.sport }) return false
        val sameGame = existing.filter { it.eventId == candidate.eventId }
        if (sameGame.isNotEmpty()) {
            if (ev.sport.isCollege) return false
            if (sameGame.size >= 2) return false
            if (ComboValidator.hasNegativeCorrelation(sameGame, candidate)) return false
            if (sameGame.any { !CopulaAndKellyEngine.areSameGameLegsCompatible(it, candidate) }) return false
            if (sameGame.any { it.selectionLabel.equals(candidate.selectionLabel, ignoreCase = true) }) return false
        }
        return true
    }

    private fun estimateMarketMoneylineFromSpread(homeSpread: Float, isHome: Boolean): Int {
        val teamSpread = if (isHome) homeSpread else -homeSpread
        return when {
            abs(teamSpread) < 0.6f -> -110
            teamSpread < 0f -> {
                val fav = (-110 - (abs(teamSpread) * 24f).roundToInt()).coerceAtLeast(-420)
                fav
            }
            else -> {
                val dog = (100 + (teamSpread * 21f).roundToInt()).coerceAtMost(420)
                dog
            }
        }
    }

    private fun formatSpreadLabel(teamName: String, spread: Float): String {
        return when {
            abs(spread) < 0.25f -> "$teamName Pick'em"
            spread < 0f -> "$teamName ${String.format(Locale.US, "%.1f", spread)}"
            else -> "$teamName +${String.format(Locale.US, "%.1f", spread)}"
        }
    }

    private fun <T> rotateList(list: List<T>, offset: Int): List<T> {
        if (list.size <= 1) return list
        val shift = ((offset % list.size) + list.size) % list.size
        return list.drop(shift) + list.take(shift)
    }
}
