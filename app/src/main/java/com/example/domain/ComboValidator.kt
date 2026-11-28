package com.example.domain

import com.example.model.ComboLeg
import com.example.model.EngineMode
import com.example.model.GameState
import com.example.model.GroundingSource
import com.example.model.LegArchetype
import com.example.model.LiveGameEvent
import com.example.model.MarketCategory
import com.example.model.MarketGroup
import com.example.model.RecommendedComboCard
import com.example.model.SelectionSide
import com.example.model.SportLeague
import java.time.Instant
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object ComboValidator {

    const val HARD_FLOOR_ODDS = -380
    const val HARD_CEILING_ODDS = 450

    val VERIFIED_CATALYST_BADGES = listOf(
        "Rest / B2B Fatigue Advantage",
        "Opponent Key Starter Out",
        "High 3PT-Volume Variance Matchup",
        "Outdoor NFL Wind/Weather Total Compression",
        "Live Q1 Cold-Shooting Overreaction",
        "Sharp Consensus Steam Lag"
    )

    private val collegePropKeywordRegex = Regex(
        pattern = "\\b(pts|points|rebounds|reb|assists|ast|yards|yds|touchdowns|tds|receptions|rec|completions|strikeouts|saves|shots|aces|player|prop)\\b",
        option = RegexOption.IGNORE_CASE
    )
    private val americanOddsRegex = Regex("([+-]\\d{3,5})")

    /**
     * V7 Wide-Spectrum +EV Validator with all 4 Hard Integrity Gates + Gaussian Copula + Kelly Log-Growth:
     * 1. Hard Correlation Mutex: `h2h` (`MATCH_WINNER`) and `0.0` Pick'em `SPREAD` share the exact same
     *    canonical `MATCH_WINNER` mutex group; contradictory sides on the same `eventId` are strictly blocked.
     * 2. Verified `.0` / `.5` Bookmaker Lines Only: Rejects any spread, total, team total, or player prop
     *    lacking an actual bookmaker price object or whose numeric line fails `isVerifiedBookmakerHalfOrWholeLine`.
     * 3. Live Stale-Line Lockout: Rejects any leg on an in-progress (`GameState.IN`) game whose pre-game
     *    lines are locked (`isLivePreGameOddsLocked == true`, i.e., live odds older than 90 seconds).
     * 4. ESPN Injury Shock Check: Blocks backing a team missing a newly ruled `Out` or `Doubtful` key starter
     *    and blocks any player prop on a ruled-out/doubtful athlete.
     * 5. Prices SGPs via `CopulaAndKellyEngine.priceParlayJointProbability` and computes Quarter-Kelly
     *    Expected Log-Bankroll Growth (`G`) + 10-book `BEST LINE` & `STEAM LAG` metadata.
     */
    fun validateAndSanitizeCards(
        rawCards: List<RecommendedComboCard>,
        eventsById: Map<String, LiveGameEvent>,
        mode: EngineMode,
        previousCards: List<RecommendedComboCard>,
        groundingSources: List<GroundingSource>,
        maxLegsPerCard: Int = 4,
        allowBestAvailableFallback: Boolean = false,
        includeUnpricedModelLeans: Boolean = false
    ): List<RecommendedComboCard> {
        val previousLegsByCardIndex = previousCards.mapIndexed { index, card ->
            index to card.legs
        }.toMap()

        return rawCards.mapIndexedNotNull { cardIdx, card ->
            val sanitizedLegs = sanitizeLegsForCard(
                legs = card.legs,
                eventsById = eventsById,
                mode = mode,
                allowBestAvailableFallback = allowBestAvailableFallback,
                includeUnpricedModelLeans = includeUnpricedModelLeans
            )
            if (sanitizedLegs.size < 2) {
                return@mapIndexedNotNull null
            }

            val finalLegs = sanitizedLegs.take(maxLegsPerCard.coerceIn(2, 10))
            assembleCardMetrics(
                baseCard = card,
                finalLegs = finalLegs,
                eventsById = eventsById,
                mode = mode,
                previousLegs = previousLegsByCardIndex[cardIdx],
                groundingSources = groundingSources
            )
        }.sortedWith(
            compareByDescending<RecommendedComboCard> { it.expectedLogGrowth }
                .thenByDescending { it.evPercent }
        )
    }

    fun assembleCardMetrics(
        baseCard: RecommendedComboCard,
        finalLegs: List<ComboLeg>,
        eventsById: Map<String, LiveGameEvent>,
        mode: EngineMode,
        previousLegs: List<ComboLeg>? = null,
        groundingSources: List<GroundingSource> = emptyList()
    ): RecommendedComboCard {
        val rawCombinedDecimal = finalLegs.fold(1.0) { acc, leg ->
            acc * leg.decimalOdds.coerceAtLeast(1.12)
        }
        val calibratedMultiplier = ((rawCombinedDecimal * 100.0).roundToInt() / 100.0)

        val marketImpliedJointProb = finalLegs.fold(1.0) { acc, leg ->
            acc * (1.0 / leg.decimalOdds.coerceAtLeast(1.12))
        }
        val baselineImpliedPct = ((marketImpliedJointProb * 1000.0).roundToInt() / 10.0).coerceAtLeast(0.1)

        // V7 Gaussian Copula SGP Pricing (replaces legacy +3.5% flat heuristic)
        val copulaPricing = CopulaAndKellyEngine.priceParlayJointProbability(finalLegs)
        val clampedJointProb = copulaPricing.jointProbability.coerceIn(0.0005, 0.85)
        val modelProjectedHitPct = ((clampedJointProb * 1000.0).roundToInt() / 10.0)
        val edgeDeltaPct = (((modelProjectedHitPct - baselineImpliedPct) * 10.0).roundToInt() / 10.0)

        // V7 Quarter-Kelly Expected Log-Bankroll Growth (`G`)
        val kellyMetrics = CopulaAndKellyEngine.computeQuarterKellyLogGrowth(
            jointProbability = clampedJointProb,
            combinedDecimalOdds = calibratedMultiplier
        )
        val cardEvPct = ((kellyMetrics.evPercent * 10.0).roundToInt() / 10.0)

        // 10-Book Parlay Line-Shopping Banner (>= +12% net payout gain on another legal Colorado book)
        val bestBookParlayBanner = SharpConsensusEngine.detectBestParlayBookBanner(
            perLegBookDecimals = finalLegs.map { it.perBookLegDecimalOdds },
            fanduelCombinedMultiplier = calibratedMultiplier
        )
        val hasSteamLag = finalLegs.any { it.hasSteamLag }

        val computedDiffBanner = computeRefreshDiffBanner(
            previousLegs = previousLegs,
            newLegs = finalLegs,
            eventsById = eventsById,
            aiProvidedDiff = baseCard.whatChangedBanner
        )

        val correlationSummary = buildCorrelationSummary(finalLegs, mode, copulaPricing.methodLabel)
        val hasFallback = finalLegs.any { it.archetype == LegArchetype.BEST_AVAILABLE_LEAN }
        val hasUnpriced = finalLegs.any { !it.hasBookmakerOdds }
        val isNegativeEv = cardEvPct < 0.0
        val cleanStrategyTag = if (isNegativeEv) {
            baseCard.strategyTag
                .replace("+EV", "HIGH-VARIANCE", ignoreCase = true)
                .let { tag ->
                    if (tag.contains("NEGATIVE EV", ignoreCase = true)) tag
                    else "NEGATIVE EV • RECREATION ONLY • $tag"
                }
        } else {
            baseCard.strategyTag
        }

        return baseCard.copy(
            strategyTag = cleanStrategyTag,
            legs = finalLegs,
            combinedMultiplier = calibratedMultiplier,
            coinFlipBaselinePct = baselineImpliedPct,
            modelProjectedHitPct = modelProjectedHitPct,
            edgeDeltaPct = edgeDeltaPct,
            evPercent = cardEvPct,
            correlationSummary = correlationSummary,
            whatChangedBanner = computedDiffBanner,
            isBestAvailableFallback = hasFallback,
            isNegativeEvWarning = isNegativeEv,
            hasUnpricedModelLeans = hasUnpriced,
            expectedLogGrowth = kellyMetrics.expectedLogGrowth,
            quarterKellyFraction = kellyMetrics.quarterKellyFraction,
            bestBookParlayBanner = bestBookParlayBanner,
            hasSteamLagLeg = hasSteamLag,
            copulaMethodNote = copulaPricing.methodLabel,
            groundingSources = if (baseCard.groundingSources.isNotEmpty()) {
                baseCard.groundingSources
            } else {
                groundingSources.take(4)
            }
        )
    }

    fun sanitizeLegsForCard(
        legs: List<ComboLeg>,
        eventsById: Map<String, LiveGameEvent>,
        mode: EngineMode,
        allowBestAvailableFallback: Boolean = false,
        includeUnpricedModelLeans: Boolean = false
    ): List<ComboLeg> {
        val accepted = mutableListOf<ComboLeg>()
        val usedSportsInApex = mutableSetOf<SportLeague>()

        for (rawLeg in legs) {
            val liveEvent = eventsById[rawLeg.eventId] ?: continue
            if (mode == EngineMode.LIVE_ONLY && liveEvent.state != GameState.IN) continue
            if (liveEvent.state == GameState.POST) continue
            if (liveEvent.state == GameState.IN && isBlowoutGarbageRisk(liveEvent)) continue

            // V7 Hard Gate #3: Live Stale-Line Lockout (90s freshness rule)
            val isStaleLiveFetch = liveEvent.state == GameState.IN &&
                liveEvent.oddsFetchedAtEpochMs > 0L &&
                (System.currentTimeMillis() - liveEvent.oddsFetchedAtEpochMs) > SharpConsensusEngine.LIVE_ODDS_FRESHNESS_MAX_AGE_MS
            if (liveEvent.isLivePreGameOddsLocked || isStaleLiveFetch) continue

            // College Sports Hard Rule: strictly ban all player props on NCAAB and NCAAF
            if (liveEvent.sport.isCollege) {
                if (rawLeg.marketCategory == MarketCategory.PRO_PLAYER_BENCHMARK) continue
                if (looksLikeCollegePlayerProp(rawLeg.selectionLabel, liveEvent)) continue
            }

            if (mode == EngineMode.APEX_CROSS_SPORT && liveEvent.sport in usedSportsInApex) continue

            val readableSelection = expandInitialsInSelection(rawLeg.selectionLabel, liveEvent)
            val resolvedMeta = inferLegMarketMetadata(rawLeg, readableSelection, liveEvent) ?: continue

            // V7 Hard Gate #2: Verified `.0` / `.5` Bookmaker Lines Only
            val hasRealBookOdds = liveEvent.hasAnyLiveBookmakerOdds && rawLeg.hasBookmakerOdds
            if (!hasRealBookOdds) {
                if (!includeUnpricedModelLeans) continue
                // Even when inspecting unpriced leans, only MATCH_WINNER fair ML leans are permitted — never unlined spreads/totals!
                if (resolvedMeta.marketGroup != MarketGroup.MATCH_WINNER) continue
            } else if (resolvedMeta.marketGroup != MarketGroup.MATCH_WINNER) {
                if (!CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(resolvedMeta.numericLine)) {
                    continue
                }
            }

            // V7 Hard Gate #4: ESPN Injury Shock Check (never back a side missing a newly Out/Doubtful starter)
            if (violatesInjuryShockGate(resolvedMeta, liveEvent)) continue

            val candidatePreEnriched = rawLeg.copy(
                selectionLabel = readableSelection,
                marketGroup = resolvedMeta.marketGroup,
                selectionSide = resolvedMeta.selectionSide,
                participantName = resolvedMeta.participantName,
                numericLine = resolvedMeta.numericLine
            )

            // V7 Hard Gate #1: Canonical Correlation Mutex (including ML + Spread 0.0 Pick'em) & Max-2-Per-Game
            val existingSameGameLegs = accepted.filter { it.eventId == liveEvent.eventId }
            if (existingSameGameLegs.isNotEmpty()) {
                if (liveEvent.sport.isCollege) continue
                if (existingSameGameLegs.size >= 2) continue
                if (hasNegativeCorrelation(existingSameGameLegs, candidatePreEnriched)) continue
                if (existingSameGameLegs.any { !CopulaAndKellyEngine.areSameGameLegsCompatible(it, candidatePreEnriched) }) {
                    continue
                }
            }

            val rawParsedOdds = americanOddsRegex.find(rawLeg.benchmarkLine)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (rawParsedOdds != null && (rawParsedOdds < HARD_FLOOR_ODDS || rawParsedOdds > HARD_CEILING_ODDS)) continue
            if (abs(rawLeg.americanOdds) >= 100 && (rawLeg.americanOdds < HARD_FLOOR_ODDS || rawLeg.americanOdds > HARD_CEILING_ODDS)) continue

            // Evaluate 10-book Sharp Consensus + Colorado retail line shopping
            val isLowScoring = liveEvent.sport == SportLeague.NHL ||
                liveEvent.sport == SportLeague.MLB ||
                liveEvent.sport == SportLeague.TENNIS_ATP ||
                liveEvent.sport == SportLeague.TENNIS_WTA
            val sharpEval = SharpConsensusEngine.evaluateMarketSide(
                quotes = liveEvent.multiBookQuotes,
                marketGroup = resolvedMeta.marketGroup,
                selectionSide = resolvedMeta.selectionSide,
                referenceLine = resolvedMeta.numericLine,
                isLowScoringSport = isLowScoring
            )

            val resolvedOdds = sharpEval?.fanduelOdds
                ?: resolveAmericanOddsForLeg(candidatePreEnriched, liveEvent, includeUnpricedModelLeans)
                ?: continue
            if (resolvedOdds < HARD_FLOOR_ODDS || resolvedOdds > HARD_CEILING_ODDS) continue

            val decimalOdds = RecommendedComboCard.americanToDecimalOdds(resolvedOdds)
            val impliedProb = 1.0 / decimalOdds

            val minReasonablePct = ((impliedProb * 100.0) - 4.0).coerceIn(18.0, 74.0)
            val maxReasonablePct = ((impliedProb * 100.0) + 14.0).coerceIn(32.0, 84.0)
            val calibratedHitPct = ((rawLeg.estimatedLegHitPct.coerceIn(minReasonablePct, maxReasonablePct) * 10.0).roundToInt() / 10.0)
            val calibratedProb = (calibratedHitPct / 100.0).coerceIn(0.05, 0.92)
            val sharpProb = sharpEval?.sharpProb ?: resolveFallbackSharpProb(resolvedMeta, liveEvent) ?: calibratedProb
            val rawProb = if (rawLeg.rawProb in 0.05..0.95 && abs(rawLeg.rawProb - 0.5) > 1e-5) {
                rawLeg.rawProb
            } else {
                calibratedProb
            }

            val evPct = if (hasRealBookOdds) {
                (((calibratedProb * decimalOdds) - 1.0) * 1000.0).roundToInt() / 10.0
            } else {
                0.0
            }

            val trapScore = rawLeg.trapRiskScore ?: estimateHeuristicTrapRisk(liveEvent, rawLeg.marketCategory, resolvedOdds)
            val steamCatalyst = if (sharpEval?.hasSteamLag == true) "Sharp Consensus Steam Lag" else null
            val detectedCatalyst = detectGameScriptCatalyst(
                event = liveEvent,
                selectionLabel = readableSelection,
                explicitCatalyst = rawLeg.catalystBadge ?: steamCatalyst
            )

            val archetype = if (!hasRealBookOdds) {
                LegArchetype.BEST_AVAILABLE_LEAN
            } else {
                classifyArchetype(
                    americanOdds = resolvedOdds,
                    trueProb = calibratedProb,
                    impliedProb = impliedProb,
                    evPct = evPct,
                    trapScore = trapScore,
                    catalyst = detectedCatalyst,
                    allowBestAvailableFallback = allowBestAvailableFallback
                ) ?: continue
            }

            val formattedOdds = RecommendedComboCard.formatAmericanOdds(resolvedOdds)
            val cleanBenchmark = when {
                !hasRealBookOdds -> liveEvent.syntheticLine?.playableEntryBadge
                    ?: "Unpriced Market • Playable at $formattedOdds or better"
                sharpEval?.bestLineBadge != null -> "FanDuel $formattedOdds • ${sharpEval.bestLineBadge}"
                rawLeg.benchmarkLine.contains("FD", ignoreCase = true) ||
                    rawLeg.benchmarkLine.contains("FanDuel", ignoreCase = true) ||
                    rawLeg.benchmarkLine.contains(formattedOdds) -> rawLeg.benchmarkLine
                else -> "FanDuel $formattedOdds"
            }

            val enrichedCorrelationNote = if (existingSameGameLegs.isNotEmpty()) {
                val rho = CopulaAndKellyEngine.estimateSameGamePairwiseRho(existingSameGameLegs.first(), candidatePreEnriched)
                rawLeg.correlationNote?.takeIf { it.isNotBlank() }
                    ?: "Gaussian Copula SGP (ρ=${String.format(Locale.US, "%+.2f", rho)}) paired with ${existingSameGameLegs.first().selectionLabel}."
            } else {
                rawLeg.correlationNote?.takeIf { it.isNotBlank() }
            }

            val commenceMs = runCatching { Instant.parse(liveEvent.startTimeIso).toEpochMilli() }
                .getOrDefault(System.currentTimeMillis())
            val perBookDecimals = if (sharpEval != null && sharpEval.perBookDecimalOdds.isNotEmpty()) {
                sharpEval.perBookDecimalOdds
            } else {
                mapOf("fanduel" to decimalOdds)
            }

            val builtLeg = candidatePreEnriched.copy(
                sport = liveEvent.sport,
                matchup = liveEvent.matchupTitle,
                awayTeamFull = liveEvent.awayName,
                homeTeamFull = liveEvent.homeName,
                awayLogoUrl = liveEvent.awayLogoUrl,
                homeLogoUrl = liveEvent.homeLogoUrl,
                kickoffLabel = liveEvent.localKickoffLabel.ifBlank { liveEvent.statusDetail },
                benchmarkLine = cleanBenchmark,
                americanOdds = resolvedOdds,
                decimalOdds = ((decimalOdds * 10000.0).roundToInt() / 10000.0),
                estimatedLegHitPct = calibratedHitPct,
                evPercent = evPct,
                archetype = archetype,
                catalystBadge = if (archetype == LegArchetype.REASONABLE_SUSPICION_SWING) detectedCatalyst else (rawLeg.catalystBadge ?: steamCatalyst),
                trapRiskScore = trapScore,
                correlationNote = enrichedCorrelationNote,
                syntheticComparisonText = liveEvent.syntheticLine?.comparisonBarText ?: rawLeg.syntheticComparisonText,
                hasBookmakerOdds = hasRealBookOdds,
                targetEntryBadge = liveEvent.syntheticLine?.playableEntryBadge,
                sportKey = liveEvent.oddsSportKey.ifBlank { liveEvent.sport.defaultOddsSportKey },
                espnLeaguePath = "${liveEvent.sport.sportPath}/${liveEvent.sport.leaguePath}",
                espnEventId = liveEvent.eventId,
                commenceTimeIso = liveEvent.startTimeIso,
                commenceTimeMs = commenceMs,
                bookmakerKey = sharpEval?.bestRetailBookKey ?: "fanduel",
                rawProb = rawProb,
                calibratedProb = calibratedProb,
                sharpConsensusProb = sharpProb,
                bestAltBookKey = sharpEval?.bestRetailBookKey,
                bestAltBookName = sharpEval?.bestRetailBookTitle,
                bestAltBookOdds = sharpEval?.bestRetailOdds,
                bestAltBookLine = sharpEval?.bestRetailLine,
                bestLineBadge = sharpEval?.bestLineBadge,
                hasSteamLag = sharpEval?.hasSteamLag == true,
                opposingBestBookName = sharpEval?.opposingBestBookTitle,
                opposingBestAmericanOdds = sharpEval?.opposingBestOdds,
                perBookLegDecimalOdds = perBookDecimals
            )
            accepted.add(builtLeg.copy(legHash = builtLeg.computedLegHash()))
            usedSportsInApex.add(liveEvent.sport)
        }

        return accepted
    }

    data class InferredLegMeta(
        val marketGroup: MarketGroup,
        val selectionSide: SelectionSide,
        val participantName: String,
        val numericLine: Double?
    )

    fun inferLegMarketMetadata(
        leg: ComboLeg,
        readableSelection: String,
        event: LiveGameEvent
    ): InferredLegMeta? {
        val selLower = readableSelection.lowercase(Locale.US)
        val picksAway = selLower.contains(event.awayName.lowercase(Locale.US)) ||
            selLower.startsWith("${event.awayAbbr.lowercase(Locale.US)} ")
        val picksHome = selLower.contains(event.homeName.lowercase(Locale.US)) ||
            selLower.startsWith("${event.homeAbbr.lowercase(Locale.US)} ")

        return when (leg.marketCategory) {
            MarketCategory.MATCH_WINNER -> {
                val side = if (picksAway && !picksHome) SelectionSide.AWAY else SelectionSide.HOME
                val participant = if (side == SelectionSide.AWAY) event.awayName else event.homeName
                InferredLegMeta(
                    marketGroup = MarketGroup.MATCH_WINNER,
                    selectionSide = side,
                    participantName = participant,
                    numericLine = null
                )
            }

            MarketCategory.MARGIN_SPREAD -> {
                val side = if (picksAway && !picksHome) SelectionSide.AWAY else SelectionSide.HOME
                val participant = if (side == SelectionSide.AWAY) event.awayName else event.homeName
                val eventHomeSpread = event.syntheticLine?.marketHomeSpread?.toDouble()
                    ?: event.baselineMarginValue
                val line = leg.numericLine
                    ?: extractSpreadOrTotalLineFromSelection(readableSelection)
                    ?: if (selLower.contains("pick'em") || selLower.contains("pk")) {
                        0.0
                    } else if (eventHomeSpread != null) {
                        if (side == SelectionSide.HOME) eventHomeSpread else -eventHomeSpread
                    } else null
                if (line == null) return null
                InferredLegMeta(
                    marketGroup = MarketGroup.SPREAD,
                    selectionSide = side,
                    participantName = participant,
                    numericLine = line
                )
            }

            MarketCategory.TOTAL_OVER_UNDER -> {
                val side = if (selLower.contains("under")) SelectionSide.UNDER else SelectionSide.OVER
                val isTeamTotal = (picksHome || picksAway) && selLower.contains("team total")
                val line = leg.numericLine
                    ?: extractSpreadOrTotalLineFromSelection(readableSelection)
                    ?: event.baselineTotalValue
                    ?: event.syntheticLine?.marketTotal?.takeIf { event.hasLiveBookmakerTotal }?.toDouble()
                if (line == null) return null
                val participant = when {
                    isTeamTotal && picksHome -> event.homeName
                    isTeamTotal && picksAway -> event.awayName
                    else -> event.matchupTitle
                }
                InferredLegMeta(
                    marketGroup = if (isTeamTotal) MarketGroup.TEAM_TOTAL else MarketGroup.TOTAL,
                    selectionSide = side,
                    participantName = participant,
                    numericLine = line
                )
            }

            MarketCategory.PRO_PLAYER_BENCHMARK -> {
                val side = if (selLower.contains("under")) SelectionSide.UNDER else SelectionSide.OVER
                val line = leg.numericLine ?: extractSpreadOrTotalLineFromSelection(readableSelection) ?: return null
                val playerName = leg.participantName.ifBlank {
                    readableSelection
                        .substringBefore("(")
                        .substringBefore(" Over")
                        .substringBefore(" Under")
                        .trim()
                }
                if (playerName.isBlank()) return null
                InferredLegMeta(
                    marketGroup = MarketGroup.PLAYER_PROP,
                    selectionSide = side,
                    participantName = playerName,
                    numericLine = line
                )
            }
        }
    }

    private fun violatesInjuryShockGate(
        meta: InferredLegMeta,
        event: LiveGameEvent
    ): Boolean {
        if (event.ruledOutKeyPlayers.isEmpty()) return false
        return when (meta.marketGroup) {
            MarketGroup.MATCH_WINNER, MarketGroup.SPREAD -> {
                val backedAbbr = (if (meta.selectionSide == SelectionSide.HOME) event.homeAbbr else event.awayAbbr).uppercase(Locale.US)
                val backedFull = (if (meta.selectionSide == SelectionSide.HOME) event.homeName else event.awayName).uppercase(Locale.US)
                event.ruledOutKeyPlayers.any { entry ->
                    if (entry.contains("|")) {
                        val parts = entry.split("|")
                        val eAbbr = parts.getOrNull(0)?.uppercase(Locale.US).orEmpty()
                        val eFull = parts.getOrNull(1)?.uppercase(Locale.US).orEmpty()
                        (backedAbbr.isNotBlank() && eAbbr == backedAbbr) || (backedFull.isNotBlank() && eFull == backedFull)
                    } else {
                        val upper = entry.uppercase(Locale.US)
                        (backedFull.isNotBlank() && upper.contains(backedFull)) ||
                            (backedAbbr.isNotBlank() && Regex("\\b${Regex.escape(backedAbbr)}\\b").containsMatchIn(upper))
                    }
                }
            }
            MarketGroup.TEAM_TOTAL -> {
                if (meta.selectionSide != SelectionSide.OVER) false
                else event.ruledOutKeyPlayers.any { entry ->
                    val eFull = if (entry.contains("|")) entry.split("|").getOrNull(1).orEmpty() else entry
                    eFull.isNotBlank() && (
                        meta.participantName.contains(eFull, ignoreCase = true) ||
                            eFull.contains(meta.participantName, ignoreCase = true)
                        )
                }
            }
            MarketGroup.PLAYER_PROP -> {
                val target = meta.participantName.lowercase(Locale.US)
                event.ruledOutKeyPlayers.any { entry ->
                    val ath = if (entry.contains("|")) {
                        entry.split("|").getOrNull(2)?.lowercase(Locale.US).orEmpty()
                    } else {
                        entry.substringBefore("(").lowercase(Locale.US).trim()
                    }
                    ath.isNotBlank() && (target.contains(ath) || ath.contains(target))
                }
            }
            MarketGroup.TOTAL -> false
        }
    }

    private fun resolveFallbackSharpProb(meta: InferredLegMeta, event: LiveGameEvent): Double? {
        return when (meta.marketGroup) {
            MarketGroup.MATCH_WINNER -> event.sharpHomeWinProb?.let {
                if (meta.selectionSide == SelectionSide.HOME) it else (1.0 - it)
            }
            MarketGroup.SPREAD -> event.sharpHomeCoverProb?.let {
                if (meta.selectionSide == SelectionSide.HOME) it else (1.0 - it)
            }
            MarketGroup.TOTAL -> event.sharpOverProb?.let {
                if (meta.selectionSide == SelectionSide.OVER) it else (1.0 - it)
            }
            else -> null
        }
    }

    private fun extractSpreadOrTotalLineFromSelection(selection: String): Double? {
        // Strip team names like "76ers" or "49ers" before extracting numeric spread/total line
        val cleaned = selection
            .replace("76ers", "Sixers", ignoreCase = true)
            .replace("49ers", "Niners", ignoreCase = true)
            .replace("3PT", "ThreePt", ignoreCase = true)
            .replace("3-PT", "ThreePt", ignoreCase = true)
        val matches = Regex("""([+-]?\d+(?:\.\d+)?)""").findAll(cleaned).toList()
        val lastToken = matches.lastOrNull()?.groupValues?.getOrNull(1) ?: return null
        return lastToken.toDoubleOrNull()
    }

    fun classifyArchetype(
        americanOdds: Int,
        trueProb: Double,
        impliedProb: Double,
        evPct: Double,
        trapScore: Int,
        catalyst: String?,
        allowBestAvailableFallback: Boolean
    ): LegArchetype? {
        if (americanOdds < HARD_FLOOR_ODDS || americanOdds > HARD_CEILING_ODDS) return null
        return when {
            americanOdds in HARD_FLOOR_ODDS..-175 -> {
                if (trueProb >= impliedProb + 0.025 && trapScore <= 25) {
                    LegArchetype.HIGH_FLOOR_ANCHOR
                } else if (allowBestAvailableFallback && trapScore <= 35) {
                    LegArchetype.BEST_AVAILABLE_LEAN
                } else {
                    null
                }
            }
            americanOdds in -174..179 -> {
                if (evPct >= 1.5 && trapScore <= 40) {
                    LegArchetype.CORE_VALUE
                } else if (allowBestAvailableFallback && trapScore <= 45) {
                    LegArchetype.BEST_AVAILABLE_LEAN
                } else {
                    null
                }
            }
            americanOdds in 180..HARD_CEILING_ODDS -> {
                if (evPct >= 4.0 && !catalyst.isNullOrBlank() && trapScore <= 40) {
                    LegArchetype.REASONABLE_SUSPICION_SWING
                } else {
                    null
                }
            }
            else -> null
        }
    }

    fun detectGameScriptCatalyst(
        event: LiveGameEvent,
        selectionLabel: String,
        explicitCatalyst: String? = null
    ): String? {
        if (!explicitCatalyst.isNullOrBlank()) {
            val matched = VERIFIED_CATALYST_BADGES.firstOrNull {
                explicitCatalyst.contains(it.take(12), ignoreCase = true)
            }
            if (matched != null) return matched
        }
        if (event.steamLagBadge != null) {
            return "Sharp Consensus Steam Lag"
        }
        if (event.state == GameState.IN && event.period == 1 && abs(event.scoreDiff) >= 7) {
            return "Live Q1 Cold-Shooting Overreaction"
        }
        val wind = event.weather?.windSpeedMph ?: 0.0
        val precip = event.weather?.precipitationIn ?: 0.0
        if (!event.isIndoor && (event.sport == SportLeague.NFL || event.sport == SportLeague.NCAAF) &&
            (wind >= 14.0 || precip > 0.02)
        ) {
            return "Outdoor NFL Wind/Weather Total Compression"
        }
        if (!event.syntheticLine?.restAdvantageNote.isNullOrBlank()) {
            return "Rest / B2B Fatigue Advantage"
        }

        val selUpper = selectionLabel.uppercase(Locale.US)
        val picksHome = selUpper.contains(event.homeName.uppercase(Locale.US)) ||
            selUpper.startsWith("${event.homeAbbr.uppercase(Locale.US)} ")
        val picksAway = selUpper.contains(event.awayName.uppercase(Locale.US)) ||
            selUpper.startsWith("${event.awayAbbr.uppercase(Locale.US)} ")
        val awayHasOut = event.injuryScratchNotes.any {
            it.contains("Out", ignoreCase = true) &&
                (it.startsWith(event.awayName, ignoreCase = true) || it.startsWith(event.awayAbbr, ignoreCase = true))
        }
        val homeHasOut = event.injuryScratchNotes.any {
            it.contains("Out", ignoreCase = true) &&
                (it.startsWith(event.homeName, ignoreCase = true) || it.startsWith(event.homeAbbr, ignoreCase = true))
        }
        if ((picksHome && awayHasOut) || (picksAway && homeHasOut) ||
            (event.usageRedistributionNote.isNotBlank() && !event.sport.isCollege)
        ) {
            return "Opponent Key Starter Out"
        }

        if ((event.sport == SportLeague.NBA || event.sport == SportLeague.NCAAB) &&
            ((event.baselineTotalValue ?: 0.0) >= (if (event.sport == SportLeague.NBA) 228.5 else 151.5) ||
                event.efficiencySummary.contains("3PT%", ignoreCase = true))
        ) {
            return "High 3PT-Volume Variance Matchup"
        }

        return null
    }

    fun expandInitialsInSelection(rawSelection: String, event: LiveGameEvent): String {
        val trimmed = rawSelection.trim()
        val awayAbbr = event.awayAbbr.trim()
        val homeAbbr = event.homeAbbr.trim()
        return when {
            awayAbbr.isNotBlank() && (trimmed.equals(awayAbbr, ignoreCase = true) || trimmed.startsWith("$awayAbbr ", ignoreCase = true)) ->
                event.awayName + trimmed.substring(awayAbbr.length)
            homeAbbr.isNotBlank() && (trimmed.equals(homeAbbr, ignoreCase = true) || trimmed.startsWith("$homeAbbr ", ignoreCase = true)) ->
                event.homeName + trimmed.substring(homeAbbr.length)
            else -> trimmed
        }
    }

    private fun resolveAmericanOddsForLeg(
        rawLeg: ComboLeg,
        event: LiveGameEvent,
        includeUnpricedModelLeans: Boolean = false
    ): Int? {
        if (!event.hasAnyLiveBookmakerOdds) {
            return if (includeUnpricedModelLeans) {
                event.syntheticLine?.targetEntryAmericanOdds ?: -115
            } else {
                null
            }
        }
        val parsedFromBenchmark = americanOddsRegex.find(rawLeg.benchmarkLine)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return when (rawLeg.marketCategory) {
            MarketCategory.MARGIN_SPREAD -> {
                if (!event.hasLiveBookmakerSpread && event.baselineMarginValue == null) return null
                val picksAway = rawLeg.selectionSide == SelectionSide.AWAY
                parsedFromBenchmark?.takeIf { it in -155..135 }
                    ?: (if (picksAway) event.spreadAwayOdds else event.spreadHomeOdds)
                    ?: -110
            }
            MarketCategory.TOTAL_OVER_UNDER -> {
                if (!event.hasLiveBookmakerTotal && event.baselineTotalValue == null) return null
                val picksUnder = rawLeg.selectionSide == SelectionSide.UNDER
                parsedFromBenchmark?.takeIf { it in -155..135 }
                    ?: (if (picksUnder) event.underOdds else event.overOdds)
                    ?: -110
            }
            MarketCategory.MATCH_WINNER -> {
                val picksAway = rawLeg.selectionSide == SelectionSide.AWAY
                val postedMl = if (picksAway) event.awayMoneylineOdds else event.homeMoneylineOdds
                when {
                    postedMl != null && abs(postedMl) >= 100 -> postedMl
                    parsedFromBenchmark != null && abs(parsedFromBenchmark) >= 100 -> parsedFromBenchmark
                    rawLeg.americanOdds != -110 && abs(rawLeg.americanOdds) >= 100 -> rawLeg.americanOdds
                    event.baselineMarginValue != null -> {
                        val sp = event.baselineMarginValue.toFloat() * (if (picksAway) -1f else 1f)
                        if (abs(sp) < 0.6f) -110
                        else if (sp < 0f) (-110 - (abs(sp) * 24f).roundToInt()).coerceAtLeast(-380)
                        else (100 + (sp * 21f).roundToInt()).coerceAtMost(420)
                    }
                    else -> null
                }
            }
            MarketCategory.PRO_PLAYER_BENCHMARK -> {
                // V7 Hard Gate #2: Player props require an explicit verified bookmaker price (never synthetic fallback)
                parsedFromBenchmark ?: rawLeg.americanOdds.takeIf { abs(it) >= 100 && rawLeg.hasBookmakerOdds }
            }
        }
    }

    fun estimateHeuristicTrapRisk(
        event: LiveGameEvent,
        category: MarketCategory,
        americanOdds: Int
    ): Int {
        var risk = event.syntheticLine?.dynamicTrapRiskScore ?: 14
        if (event.state == GameState.IN && abs(event.scoreDiff) >= 15) risk += 10
        if (americanOdds <= -280) risk += 5
        if (americanOdds >= 240) risk += 7
        if (!event.hasAnyLiveBookmakerOdds) risk += 6
        if (category == MarketCategory.MARGIN_SPREAD && (event.sport == SportLeague.NFL || event.sport == SportLeague.NCAAF)) {
            val sp = abs(event.baselineMarginValue ?: 0.0)
            if (sp in 2.6..2.9 || sp in 6.6..6.9) risk += 4
        }
        return risk.coerceIn(6, 45)
    }

    fun looksLikeCollegePlayerProp(selection: String, event: LiveGameEvent): Boolean {
        val normalized = selection.trim()
        val mentionsTeamOrTotal =
            normalized.contains(event.awayAbbr, ignoreCase = true) ||
                normalized.contains(event.homeAbbr, ignoreCase = true) ||
                normalized.contains(event.awayName, ignoreCase = true) ||
                normalized.contains(event.homeName, ignoreCase = true) ||
                normalized.startsWith("Over", ignoreCase = true) ||
                normalized.startsWith("Under", ignoreCase = true) ||
                normalized.startsWith("Total", ignoreCase = true)

        if (!mentionsTeamOrTotal && collegePropKeywordRegex.containsMatchIn(normalized)) {
            return true
        }
        val strictPlayerStatWords = listOf(
            "rebounds", "assists", "receptions", "passing yds", "rushing yds",
            "receiving yds", "completions", "3-pt made", "threes", "blocks", "steals"
        )
        return strictPlayerStatWords.any { normalized.contains(it, ignoreCase = true) }
    }

    fun hasNegativeCorrelation(existingSameGame: List<ComboLeg>, candidate: ComboLeg): Boolean {
        val candidateLower = candidate.selectionLabel.lowercase(Locale.US)
        for (existing in existingSameGame) {
            if (!CopulaAndKellyEngine.areSameGameLegsCompatible(existing, candidate)) {
                return true
            }
            val existingLower = existing.selectionLabel.lowercase(Locale.US)
            val existingIsUnder = existing.marketCategory == MarketCategory.TOTAL_OVER_UNDER &&
                existingLower.contains("under")
            val candidateIsOverProp = candidate.marketCategory == MarketCategory.PRO_PLAYER_BENCHMARK &&
                candidateLower.contains("over")
            if (existingIsUnder && candidateIsOverProp) return true

            val candidateIsUnder = candidate.marketCategory == MarketCategory.TOTAL_OVER_UNDER &&
                candidateLower.contains("under")
            val existingIsOverProp = existing.marketCategory == MarketCategory.PRO_PLAYER_BENCHMARK &&
                existingLower.contains("over")
            if (candidateIsUnder && existingIsOverProp) return true
        }
        return false
    }

    private fun isBlowoutGarbageRisk(event: LiveGameEvent): Boolean {
        val margin = abs(event.scoreDiff)
        return when (event.sport) {
            SportLeague.NBA, SportLeague.NCAAB -> event.period >= 4 && margin >= 22
            SportLeague.NFL, SportLeague.NCAAF -> event.period >= 4 && margin >= 24
            else -> false
        }
    }

    private fun buildCorrelationSummary(
        legs: List<ComboLeg>,
        mode: EngineMode,
        copulaMethodLabel: String
    ): String {
        val groupedByEvent = legs.groupBy { it.eventId }
        val sgcCount = groupedByEvent.values.count { it.size >= 2 }
        val distinctSports = legs.map { it.sport.shortBadge }.distinct()
        val catalystCount = legs.count { it.archetype == LegArchetype.REASONABLE_SUSPICION_SWING }
        return when {
            mode == EngineMode.APEX_CROSS_SPORT ->
                "Apex Cross-Sport +EV Ticket across ${distinctSports.joinToString(" + ")} (1 independent pick per league)."
            sgcCount > 0 ->
                "$copulaMethodLabel SGP paired with independent cross-game +EV lines across ${distinctSports.joinToString(", ")}."
            catalystCount > 0 ->
                "Anchors & Core +EV Lines paired with $catalystCount Reasonable Suspicion upside swing(s)."
            else ->
                "Uncorrelated Multi-Game +EV Ticket across ${distinctSports.joinToString(", ")}."
        }
    }

    private fun computeRefreshDiffBanner(
        previousLegs: List<ComboLeg>?,
        newLegs: List<ComboLeg>,
        eventsById: Map<String, LiveGameEvent>,
        aiProvidedDiff: String?
    ): String? {
        if (previousLegs.isNullOrEmpty()) return null
        val prevIds = previousLegs.map { "${it.eventId}:${it.selectionLabel}" }.toSet()
        val newIds = newLegs.map { "${it.eventId}:${it.selectionLabel}" }.toSet()
        if (prevIds == newIds) {
            return aiProvidedDiff?.takeIf { it.isNotBlank() && !it.equals("none", ignoreCase = true) }
        }
        val dropped = previousLegs.filter { "${it.eventId}:${it.selectionLabel}" !in newIds }
        val added = newLegs.filter { "${it.eventId}:${it.selectionLabel}" !in prevIds }
        if (dropped.isNotEmpty() && added.isNotEmpty()) {
            val droppedLeg = dropped.first()
            val addedLeg = added.first()
            val droppedEvent = eventsById[droppedLeg.eventId]
            val reason = when {
                droppedEvent == null || droppedEvent.state == GameState.POST -> "game went Final"
                droppedEvent.isLivePreGameOddsLocked -> "live pre-game odds locked (>90s)"
                abs(droppedEvent.scoreDiff) >= 18 -> "live blowout benching risk (${droppedEvent.awayScore}-${droppedEvent.homeScore})"
                else -> aiProvidedDiff?.takeIf { it.isNotBlank() } ?: "live pace & +EV shift"
            }
            return "Live Swap: Replaced ${droppedLeg.selectionLabel} ($reason) -> Added ${addedLeg.selectionLabel} (+${addedLeg.evPercent}% EV)."
        }
        return aiProvidedDiff?.takeIf { it.isNotBlank() && !it.equals("none", ignoreCase = true) }
    }
}
