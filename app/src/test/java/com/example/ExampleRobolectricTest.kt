package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.EspnHistoricalStatsAggregator
import com.example.data.local.ZeroBiasDatabase
import com.example.domain.ComboValidator
import com.example.domain.HistoricalConditionsOddsmaker
import com.example.domain.SessionPortfolioEngine
import com.example.domain.TokenGovernor
import com.example.model.AiDriveMode
import com.example.model.ComboLeg
import com.example.model.CoverStakeOption
import com.example.model.EngineMode
import com.example.model.GameState
import com.example.model.LegArchetype
import com.example.model.LiveGameEvent
import com.example.model.MarketCategory
import com.example.model.RecommendedComboCard
import com.example.model.SessionSplitConfig
import com.example.model.SportLeague
import com.example.model.SyntheticLineSummary
import com.example.util.LocalTimeFormatter
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read app name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("ZeroBias Edge", appName)
    }

    @Test
    fun `wide spectrum ev validator enforces archetypes and blocks heavy chalk or unbacked longshots`() {
        val ev1 = LiveGameEvent(
            eventId = "ev1",
            anonymousProfileCode = "NBA_EV1",
            sport = SportLeague.NBA,
            awayName = "Boston Celtics",
            awayAbbr = "BOS",
            awayScore = 0,
            awayRecord = "44-18",
            homeName = "Philadelphia 76ers",
            homeAbbr = "PHI",
            homeScore = 0,
            homeRecord = "41-21",
            state = GameState.PRE,
            period = 0,
            displayClock = "0:00",
            statusDetail = "7:00 PM",
            startTimeIso = "2026-11-26T00:00Z",
            scoreDiff = 0,
            venueName = "Wells Fargo Center",
            venueCity = "Philadelphia",
            isIndoor = true,
            homeMoneylineOdds = -240
        )
        val ev2 = ev1.copy(
            eventId = "ev2",
            anonymousProfileCode = "NBA_EV2",
            awayName = "Denver Nuggets",
            awayAbbr = "DEN",
            homeName = "Milwaukee Bucks",
            homeAbbr = "MIL",
            awayMoneylineOdds = 240,
            edgeTags = listOf("Rest / B2B Fatigue Advantage")
        )
        val eventsById = mapOf("ev1" to ev1, "ev2" to ev2)

        val anchorLeg = ComboLeg(
            legId = "l1",
            eventId = "ev1",
            sport = SportLeague.NBA,
            matchup = "BOS @ PHI",
            marketCategory = MarketCategory.MATCH_WINNER,
            selectionLabel = "PHI Moneyline",
            benchmarkLine = "-240",
            americanOdds = -240,
            decimalOdds = RecommendedComboCard.americanToDecimalOdds(-240),
            estimatedLegHitPct = 74.5,
            zeroBiasRationale = "Home rest advantage",
            liveStateFactor = "Pre-game",
            historicalEfficiencyFactor = "Top-5 net rating",
            externalWeatherRestFactor = "Indoor Arena",
            correlationNote = "Anchor"
        )

        val swingWithCatalyst = anchorLeg.copy(
            legId = "l2",
            eventId = "ev2",
            selectionLabel = "Denver Nuggets Moneyline",
            benchmarkLine = "+240",
            americanOdds = 240,
            decimalOdds = 3.40,
            estimatedLegHitPct = 33.0,
            catalystBadge = "Rest / B2B Fatigue Advantage"
        )

        val validCard = RecommendedComboCard(
            cardId = "c1",
            title = "Anchor + Catalyst",
            strategyTag = "UPSIDE",
            legs = listOf(anchorLeg, swingWithCatalyst),
            combinedMultiplier = 4.81,
            coinFlipBaselinePct = 20.0,
            modelProjectedHitPct = 24.5,
            edgeDeltaPct = 4.5,
            correlationSummary = "Independent cross-game +EV pairing"
        )

        val sanitized = ComboValidator.validateAndSanitizeCards(
            rawCards = listOf(validCard),
            eventsById = eventsById,
            mode = EngineMode.MIXED_SGC_CROSS,
            previousCards = emptyList(),
            groundingSources = emptyList()
        )
        assertEquals(1, sanitized.size)
        val outLegs = sanitized.first().legs
        assertEquals(LegArchetype.HIGH_FLOOR_ANCHOR, outLegs[0].archetype)
        assertEquals(LegArchetype.REASONABLE_SUSPICION_SWING, outLegs[1].archetype)
        // Verify cryptic "PHI" was expanded to full ESPN displayName
        assertTrue(outLegs[0].selectionLabel.contains("Philadelphia 76ers"))

        // Verify -500 heavy chalk is blocked by hard -380 floor
        val blockedCard = validCard.copy(
            legs = listOf(
                anchorLeg.copy(americanOdds = -500, decimalOdds = 1.20, benchmarkLine = "-500", estimatedLegHitPct = 88.0),
                swingWithCatalyst
            )
        )
        val blockedResult = ComboValidator.validateAndSanitizeCards(
            rawCards = listOf(blockedCard),
            eventsById = eventsById,
            mode = EngineMode.MIXED_SGC_CROSS,
            previousCards = emptyList(),
            groundingSources = emptyList()
        )
        assertTrue(blockedResult.isEmpty())
    }

    @Test
    fun `auto match cover stake and bonus bet payout math work accurately`() {
        val autoStake = CoverStakeOption.AUTO_MATCH.resolveStakeUsd(parlayRiskUsd = 15, coverDecimalOdds = 1.9091)
        assertEquals(17, autoStake)

        val dummyLeg = ComboLeg(
            legId = "m1",
            eventId = "ev1",
            sport = SportLeague.NFL,
            matchup = "Detroit Lions at Green Bay Packers",
            marketCategory = MarketCategory.MARGIN_SPREAD,
            selectionLabel = "Green Bay Packers +2.5",
            benchmarkLine = "-110",
            americanOdds = -110,
            decimalOdds = 1.9091,
            estimatedLegHitPct = 56.0,
            zeroBiasRationale = "Edge",
            liveStateFactor = "Pre",
            historicalEfficiencyFactor = "Strong",
            externalWeatherRestFactor = "Outdoor",
            correlationNote = "Independent"
        )
        val moonshotCard = RecommendedComboCard(
            cardId = "moon1",
            title = "6-Leg Moonshot",
            strategyTag = "MOONSHOT",
            legs = listOf(dummyLeg, dummyLeg.copy(legId = "m2", eventId = "ev2")),
            combinedMultiplier = 25.0,
            coinFlipBaselinePct = 2.0,
            modelProjectedHitPct = 5.0,
            edgeDeltaPct = 3.0,
            correlationSummary = "Moonshot"
        )
        assertEquals(125, moonshotCard.projectedReturnUnits(5, isBonusBet = false))
        assertEquals(120, moonshotCard.projectedReturnUnits(5, isBonusBet = true))
    }

    @Test
    fun `local time formatter strips raw EST and formats ISO UTC into system timezone`() {
        val formatted = LocalTimeFormatter.formatKickoffLocal("2026-11-26T20:00Z")
        assertTrue(formatted.isNotBlank())
        assertTrue(!formatted.contains("STATUS_"))
    }

    @Test
    fun `unpriced matches are excluded from ev parlays by default and never fabricate FanDuel minus 110`() {
        val targetEntry = RecommendedComboCard.computePlayableTargetAmericanOdds(trueWinProb = 0.6094, evBuffer = 0.04)
        assertEquals(-142, targetEntry)

        val unpricedWta1 = LiveGameEvent(
            eventId = "wta1",
            anonymousProfileCode = "WTA_1",
            sport = SportLeague.TENNIS_WTA,
            awayName = "Veronika Erjavec",
            awayAbbr = "ERJ",
            awayRank = 148,
            awayScore = 0,
            awayRecord = "28-19",
            homeName = "Martina Trevisan",
            homeAbbr = "TRE",
            homeRank = 92,
            homeScore = 0,
            homeRecord = "24-21",
            state = GameState.PRE,
            period = 0,
            displayClock = "0:00",
            statusDetail = "11:00 AM",
            startTimeIso = "2026-11-26T18:00Z",
            scoreDiff = 0,
            venueName = "Buenos Aires Lawn Tennis Club",
            venueCity = "Buenos Aires",
            isIndoor = false,
            surfaceType = "Clay",
            syntheticLine = SyntheticLineSummary(
                predHomePts = 13.1f,
                predAwayPts = 10.8f,
                syntheticSpread = -2.3f,
                syntheticTotal = 23.9f,
                marketHomeSpread = 0f,
                marketTotal = 0f,
                trueHomeWinPct = 60.9,
                fairHomeMoneyline = "-156",
                fairAwayMoneyline = "+156",
                trueHomeCoverPct = 60.9,
                trueOverPct = 51.0,
                bestMarketLabel = "Martina Trevisan Match Winner",
                bestTrueHitPct = 60.9,
                modelEdgeOverBreakevenPct = 0.0,
                comparisonBarText = "Model Fair ML: Martina Trevisan -156 (60.9% win)",
                hasBookmakerOdds = false,
                playableEntryBadge = "Unpriced Market • Playable at -142 or better",
                targetEntryAmericanOdds = -142,
                dynamicTrapRiskScore = 22
            )
        )
        val unpricedWta2 = unpricedWta1.copy(
            eventId = "wta2",
            anonymousProfileCode = "WTA_2",
            awayName = "Julia Riera",
            homeName = "Ipek Oz"
        )
        assertFalse(unpricedWta1.hasAnyLiveBookmakerOdds)

        val leg1 = ComboLeg(
            legId = "ul1",
            eventId = "wta1",
            sport = SportLeague.TENNIS_WTA,
            matchup = unpricedWta1.matchupTitle,
            marketCategory = MarketCategory.MATCH_WINNER,
            selectionLabel = "Martina Trevisan Match Winner",
            benchmarkLine = "FanDuel -110",
            americanOdds = -110,
            decimalOdds = 1.9091,
            estimatedLegHitPct = 60.9,
            zeroBiasRationale = "Clay Elo + hold advantage",
            liveStateFactor = "Pre-match",
            historicalEfficiencyFactor = "Rank #92 vs #148",
            externalWeatherRestFactor = "Clay Outdoor"
        )
        val leg2 = leg1.copy(legId = "ul2", eventId = "wta2", selectionLabel = "Ipek Oz Match Winner")
        val rawCard = RecommendedComboCard(
            cardId = "unpriced_card",
            title = "WTA Lean",
            strategyTag = "CORE +EV",
            legs = listOf(leg1, leg2),
            combinedMultiplier = 3.64,
            coinFlipBaselinePct = 27.5,
            modelProjectedHitPct = 37.1,
            edgeDeltaPct = 9.6,
            correlationSummary = "WTA Clay"
        )
        val eventsMap = mapOf("wta1" to unpricedWta1, "wta2" to unpricedWta2)

        // Default: strictly excluded when includeUnpricedModelLeans = false
        val defaultResult = ComboValidator.validateAndSanitizeCards(
            rawCards = listOf(rawCard),
            eventsById = eventsMap,
            mode = EngineMode.MIXED_SGC_CROSS,
            previousCards = emptyList(),
            groundingSources = emptyList(),
            includeUnpricedModelLeans = false
        )
        assertTrue(defaultResult.isEmpty())

        // Opt-in: allowed as Model-Only Unpriced Leans, stripping fake "FanDuel -110"
        val optInResult = ComboValidator.validateAndSanitizeCards(
            rawCards = listOf(rawCard),
            eventsById = eventsMap,
            mode = EngineMode.MIXED_SGC_CROSS,
            previousCards = emptyList(),
            groundingSources = emptyList(),
            includeUnpricedModelLeans = true
        )
        assertEquals(1, optInResult.size)
        val outCard = optInResult.first()
        assertTrue(outCard.hasUnpricedModelLeans)
        assertFalse(outCard.legs.first().hasBookmakerOdds)
        assertFalse(outCard.legs.first().benchmarkLine.contains("FanDuel -110"))
        assertTrue(outCard.legs.first().benchmarkLine.contains("Playable at -142"))
    }

    @Test
    fun `negative ev parlays are flagged honestly and signed currency formatters avoid double sign bugs`() {
        val subZeroLeg1 = ComboLeg(
            legId = "neg1",
            eventId = "ev1",
            sport = SportLeague.NBA,
            matchup = "Boston Celtics @ Philadelphia 76ers",
            marketCategory = MarketCategory.MARGIN_SPREAD,
            selectionLabel = "Philadelphia 76ers +1.5",
            benchmarkLine = "FanDuel -110",
            americanOdds = -110,
            decimalOdds = 1.9091,
            estimatedLegHitPct = 51.0,
            evPercent = -2.6,
            zeroBiasRationale = "Slight lean",
            liveStateFactor = "Pre",
            historicalEfficiencyFactor = "Even",
            externalWeatherRestFactor = "Indoor"
        )
        val subZeroLeg2 = subZeroLeg1.copy(legId = "neg2", eventId = "ev2", estimatedLegHitPct = 50.5)
        val subZeroLeg3 = subZeroLeg1.copy(legId = "neg3", eventId = "ev3", estimatedLegHitPct = 50.8)

        val baseCard = RecommendedComboCard(
            cardId = "neg_card",
            title = "Core +EV 3-Leg Parlay #1",
            strategyTag = "CORE $10 SESSION TICKET • +EV RANKED",
            legs = listOf(subZeroLeg1, subZeroLeg2, subZeroLeg3),
            combinedMultiplier = 6.96,
            coinFlipBaselinePct = 14.4,
            modelProjectedHitPct = 13.1,
            edgeDeltaPct = -1.3,
            correlationSummary = "Multi-game"
        )

        val assembled = ComboValidator.assembleCardMetrics(
            baseCard = baseCard,
            finalLegs = baseCard.legs,
            eventsById = emptyMap(),
            mode = EngineMode.MIXED_SGC_CROSS
        )
        assertTrue(assembled.evPercent < 0.0)
        assertTrue(assembled.isNegativeEvWarning)
        assertFalse(assembled.strategyTag.contains("+EV", ignoreCase = true))
        assertTrue(assembled.strategyTag.contains("NEGATIVE EV", ignoreCase = true))

        assertEquals("-$15", RecommendedComboCard.formatSignedUsd(-15.0))
        assertEquals("+$60", RecommendedComboCard.formatSignedUsd(60.0))
        assertEquals("-$4.25", RecommendedComboCard.formatSignedUsdCents(-4.25))
        assertEquals("+$12.50", RecommendedComboCard.formatSignedUsdCents(12.5))
        assertEquals("-8.8%", RecommendedComboCard.formatSignedPct(-8.8))
        assertEquals("+4.2%", RecommendedComboCard.formatSignedPct(4.2))
    }

    @Test
    fun `token governor trips 429 circuit breaker and estimates tokens when usageMetadata is absent`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ZeroBiasDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.zeroBiasDao()
            val governor = TokenGovernor(dao)

            val quotaError = RuntimeException("You exceeded your current quota, please check your plan (HTTP 429 RESOURCE_EXHAUSTED)")
            assertTrue(governor.isQuotaOrRateLimitError(quotaError))

            val t0 = 1_700_000_000_000L
            assertFalse(governor.isInRateLimitCooldown(t0))
            governor.tripRateLimitCircuitBreaker(cooldownMs = 90_000L, nowMs = t0)
            assertTrue(governor.isInRateLimitCooldown(t0 + 10_000L))
            assertEquals(80L, governor.remainingCooldownSeconds(t0 + 10_000L))
            assertFalse(governor.isInRateLimitCooldown(t0 + 95_000L))

            governor.recordResponseUsage(
                response = null,
                modelName = "gemini-4-argon",
                operationType = "ARGON_SYNDICATE_BATCH",
                driveMode = AiDriveMode.FSD_SYNDICATE,
                usedSearchGrounding = false,
                promptTextForEstimate = "A".repeat(1600),
                responseTextForEstimate = "B".repeat(800)
            )

            val ym = TokenGovernor.currentYearMonth()
            val spend = dao.getMonthlySpendUsd(ym)
            assertTrue(spend > 0.0)
        } finally {
            db.close()
        }
    }

    @Test
    fun `generateWithQuotaCascade falls over across buckets on 429 and only cools down when all buckets fail`() = runBlocking {
        val governor = TokenGovernor(dao = null)
        val attemptedHeavy = mutableListOf<String>()

        val heavySuccess = governor.generateWithQuotaCascade(
            isHeavyDriveMode = AiDriveMode.FSD_SYNDICATE.isHeavyDriveMode
        ) { model ->
            attemptedHeavy.add(model)
            if (model == "gemini-4-argon" || model == "gemini-3.8-flash") {
                throw RuntimeException("429 RESOURCE_EXHAUSTED: You exceeded your current quota")
            }
            "{\"cards\":[]}"
        }
        assertTrue(heavySuccess.isSuccess)
        assertEquals(
            listOf("gemini-4-argon", "gemini-3.8-flash", "gemini-3.5-flash-lite"),
            attemptedHeavy
        )
        assertFalse(governor.isInRateLimitCooldown())

        // ECO/AUTO cascade uses 2-tier Flash -> Flash-Lite and trips cooldown only if all buckets fail
        val governorAllExhausted = TokenGovernor(dao = null)
        val attemptedEco = mutableListOf<String>()
        val allFailed = governorAllExhausted.generateWithQuotaCascade(
            isHeavyDriveMode = AiDriveMode.ECO.isHeavyDriveMode
        ) { model ->
            attemptedEco.add(model)
            throw RuntimeException("HTTP 429 rate limit exceeded")
        }
        assertTrue(allFailed.isFailure)
        assertEquals(listOf("gemini-3.8-flash", "gemini-3.5-flash-lite"), attemptedEco)
        assertTrue(governorAllExhausted.isInRateLimitCooldown())

        // Non-quota errors stop immediately without cascading
        val governorSchemaErr = TokenGovernor(dao = null)
        val attemptedInvalid = mutableListOf<String>()
        val schemaFailed = governorSchemaErr.generateWithQuotaCascade(isHeavyDriveMode = true) { model ->
            attemptedInvalid.add(model)
            throw IllegalArgumentException("Malformed JSON schema payload")
        }
        assertTrue(schemaFailed.isFailure)
        assertEquals(1, attemptedInvalid.size)
        assertFalse(governorSchemaErr.isInRateLimitCooldown())
    }

    @Test
    fun `selecting NFL sport filter strictly excludes live WTA tennis from Cover and Parlay slips even in Live Only mode`() {
        val liveWta = LiveGameEvent(
            eventId = "wta_live_1",
            anonymousProfileCode = "G01",
            sport = SportLeague.TENNIS_WTA,
            awayName = "Maria Lourdes Carle",
            awayAbbr = "CARL",
            awayScore = 1,
            awayRecord = "25-18",
            homeName = "Guiomar Maristany Zuleta De Reales",
            homeAbbr = "MARI",
            homeScore = 1,
            homeRecord = "22-16",
            state = GameState.IN,
            period = 2,
            displayClock = "",
            statusDetail = "Set 2",
            startTimeIso = "2026-11-27T19:35Z",
            scoreDiff = 0,
            baselineTotalValue = 21.5,
            overOdds = -110,
            underOdds = -110,
            hasLiveBookmakerTotal = true,
            venueName = "Buenos Aires Clay",
            venueCity = "Buenos Aires",
            isIndoor = false,
            syntheticLine = SyntheticLineSummary(
                predHomePts = 11.4f,
                predAwayPts = 11.2f,
                syntheticSpread = -0.5f,
                syntheticTotal = 22.5f,
                marketHomeSpread = -0.5f,
                marketTotal = 21.5f,
                trueHomeWinPct = 51.5,
                fairHomeMoneyline = "-106",
                fairAwayMoneyline = "+106",
                trueHomeCoverPct = 51.5,
                trueOverPct = 55.5,
                bestMarketLabel = "Over 21.5 Games",
                bestTrueHitPct = 55.5,
                modelEdgeOverBreakevenPct = 3.1,
                comparisonBarText = "Fair Total 22.5 vs Book 21.5",
                bestEvPct = 6.0,
                hasBookmakerOdds = true,
                dynamicTrapRiskScore = 15
            )
        )

        val upcomingNfl1 = LiveGameEvent(
            eventId = "nfl_pre_1",
            anonymousProfileCode = "G02",
            sport = SportLeague.NFL,
            awayName = "Detroit Lions",
            awayAbbr = "DET",
            awayScore = 0,
            awayRecord = "9-2",
            homeName = "Green Bay Packers",
            homeAbbr = "GB",
            homeScore = 0,
            homeRecord = "8-3",
            state = GameState.PRE,
            period = 0,
            displayClock = "0:00",
            statusDetail = "Sun 2:25 PM",
            startTimeIso = "2026-11-29T21:25Z",
            scoreDiff = 0,
            baselineMarginValue = -2.5,
            baselineTotalValue = 48.5,
            spreadHomeOdds = -110,
            spreadAwayOdds = -110,
            overOdds = -110,
            underOdds = -110,
            homeMoneylineOdds = -142,
            awayMoneylineOdds = 120,
            hasLiveBookmakerSpread = true,
            hasLiveBookmakerTotal = true,
            hasLiveBookmakerMoneyline = true,
            venueName = "Lambeau Field",
            venueCity = "Green Bay",
            isIndoor = false,
            syntheticLine = SyntheticLineSummary(
                predHomePts = 26.5f,
                predAwayPts = 22.0f,
                syntheticSpread = -4.5f,
                syntheticTotal = 48.5f,
                marketHomeSpread = -2.5f,
                marketTotal = 48.5f,
                trueHomeWinPct = 61.5,
                fairHomeMoneyline = "-160",
                fairAwayMoneyline = "+160",
                trueHomeCoverPct = 57.8,
                trueOverPct = 51.2,
                bestMarketLabel = "Green Bay Packers -2.5",
                bestTrueHitPct = 57.8,
                modelEdgeOverBreakevenPct = 5.4,
                comparisonBarText = "Fair GB -4.5 vs Book -2.5",
                bestEvPct = 10.3,
                hasBookmakerOdds = true,
                dynamicTrapRiskScore = 13
            )
        )

        val upcomingNfl2 = upcomingNfl1.copy(
            eventId = "nfl_pre_2",
            anonymousProfileCode = "G03",
            awayName = "Baltimore Ravens",
            awayAbbr = "BAL",
            homeName = "Kansas City Chiefs",
            homeAbbr = "KC",
            syntheticLine = upcomingNfl1.syntheticLine!!.copy(
                bestMarketLabel = "Kansas City Chiefs -2.5"
            )
        )

        val nflPortfolio = SessionPortfolioEngine.buildCompletePortfolio(
            events = listOf(liveWta, upcomingNfl1, upcomingNfl2),
            aiValidatedCards = emptyList(),
            mode = EngineMode.LIVE_ONLY,
            splitConfig = SessionSplitConfig.DUAL_10U,
            groundingSources = emptyList(),
            includeUnpricedModelLeans = false,
            selectedSportFilter = SportLeague.NFL
        )

        assertTrue(nflPortfolio.usedUpcomingFallbackForLiveMode)
        assertNotNull(nflPortfolio.coverPlan.singleHighFloorLock)
        assertTrue(
            nflPortfolio.coverPlan.singleHighFloorLock!!.legs.all { it.sport == SportLeague.NFL }
        )
        assertTrue(nflPortfolio.fullSessionCards.isNotEmpty())
        assertTrue(
            nflPortfolio.fullSessionCards.flatMap { it.legs }.all { it.sport == SportLeague.NFL }
        )
    }

    @Test
    fun `espn standings parsers extract NFL wins losses ties pointsFor and NHL goalsFor without gamesPlayed field`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ZeroBiasDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.zeroBiasDao()
            val aggregator = EspnHistoricalStatsAggregator(context, dao)
            val oddsmaker = HistoricalConditionsOddsmaker(aggregator, dao)

            val nflStandingsJson = JSONObject(
                """
                {
                  "children": [
                    {
                      "standings": {
                        "entries": [
                          {
                            "team": { "id": "8", "abbreviation": "DET", "displayName": "Detroit Lions" },
                            "stats": [
                              { "name": "wins", "value": 10 },
                              { "name": "losses", "value": 1 },
                              { "name": "ties", "value": 0 },
                              { "name": "pointsFor", "value": 348 },
                              { "name": "pointsAgainst", "value": 195 },
                              { "name": "Home", "displayValue": "5-1" },
                              { "name": "Road", "displayValue": "5-0" }
                            ]
                          }
                        ]
                      }
                    }
                  ]
                }
                """.trimIndent()
            )

            val nflRows = aggregator.extractStandingsEntries(nflStandingsJson, SportLeague.NFL)
            assertEquals(1, nflRows.size)
            assertEquals(11, nflRows.first().gamesPlayed)
            assertTrue(nflRows.first().avgPointsFor > 30f)
            assertTrue(nflRows.first().avgPointsAgainst > 17f)

            val nhlEntryJson = JSONObject(
                """
                {
                  "team": { "id": "21", "abbreviation": "COL", "displayName": "Colorado Avalanche" },
                  "stats": [
                    { "name": "wins", "value": 14 },
                    { "name": "losses", "value": 7 },
                    { "name": "otLosses", "value": 2 },
                    { "name": "goalsFor", "value": 82 },
                    { "name": "goalsAgainst", "value": 68 }
                  ]
                }
                """.trimIndent()
            )
            val nhlStanding = oddsmaker.parseStandingEntry(nhlEntryJson, SportLeague.NHL)
            assertNotNull(nhlStanding)
            assertEquals(23, nhlStanding!!.gamesPlayed)
            assertTrue(nhlStanding.avgPtsFor > 3.2f)
            assertTrue(nhlStanding.avgPtsAgainst > 2.5f)
        } finally {
            db.close()
        }
    }

    @Test
    fun `v7 sharp consensus power devig steam lag best line and kickoff proximity ttls work accurately`() {
        val (fairA, fairB) = com.example.domain.SharpConsensusEngine.deVigTwoWayPower(-110, -110)
        assertEquals(0.50, fairA, 1e-4)
        assertEquals(0.50, fairB, 1e-4)

        val (favFair, dogFair) = com.example.domain.SharpConsensusEngine.deVigTwoWayPower(-220, 180)
        assertEquals(1.0, favFair + dogFair, 1e-6)
        assertTrue(favFair in 0.65..0.68)

        val now = 1_732_740_000_000L
        assertEquals(
            45L * 60_000L,
            com.example.domain.SharpConsensusEngine.computeKickoffProximityTtlMs(now + 8L * 3_600_000L, false, now)
        )
        assertEquals(
            15L * 60_000L,
            com.example.domain.SharpConsensusEngine.computeKickoffProximityTtlMs(now + 3L * 3_600_000L, false, now)
        )
        assertEquals(
            5L * 60_000L,
            com.example.domain.SharpConsensusEngine.computeKickoffProximityTtlMs(now + 30L * 60_000L, false, now)
        )
        assertEquals(
            90_000L,
            com.example.domain.SharpConsensusEngine.computeKickoffProximityTtlMs(now + 30L * 60_000L, true, now)
        )

        val quotes = com.example.model.MultiBookEventQuotes(
            sportKey = "americanfootball_nfl",
            oddsEventId = "nfl_ev_sharp",
            fetchedAtEpochMs = now,
            books = mapOf(
                "pinnacle" to com.example.model.BookmakerMarketPrice(
                    bookmakerKey = "pinnacle",
                    bookmakerTitle = "Pinnacle",
                    homeSpreadPoint = -3.5,
                    homeSpreadOdds = -135,
                    awaySpreadPoint = 3.5,
                    awaySpreadOdds = 118
                ),
                "kalshi" to com.example.model.BookmakerMarketPrice(
                    bookmakerKey = "kalshi",
                    bookmakerTitle = "Kalshi",
                    homeSpreadPoint = -3.5,
                    homeSpreadOdds = -138,
                    awaySpreadPoint = 3.5,
                    awaySpreadOdds = 122
                ),
                "lowvig" to com.example.model.BookmakerMarketPrice(
                    bookmakerKey = "lowvig",
                    bookmakerTitle = "LowVig",
                    homeSpreadPoint = -3.5,
                    homeSpreadOdds = -132,
                    awaySpreadPoint = 3.5,
                    awaySpreadOdds = 116
                ),
                "fanduel" to com.example.model.BookmakerMarketPrice(
                    bookmakerKey = "fanduel",
                    bookmakerTitle = "FanDuel",
                    homeSpreadPoint = -3.5,
                    homeSpreadOdds = -102,
                    awaySpreadPoint = 3.5,
                    awaySpreadOdds = -118
                ),
                "draftkings" to com.example.model.BookmakerMarketPrice(
                    bookmakerKey = "draftkings",
                    bookmakerTitle = "DraftKings",
                    homeSpreadPoint = -3.0,
                    homeSpreadOdds = -108,
                    awaySpreadPoint = 3.0,
                    awaySpreadOdds = -112
                )
            )
        )

        val eval = com.example.domain.SharpConsensusEngine.evaluateMarketSide(
            quotes = quotes,
            marketGroup = com.example.model.MarketGroup.SPREAD,
            selectionSide = com.example.model.SelectionSide.HOME,
            referenceLine = -3.5
        )
        assertNotNull(eval)
        assertTrue(eval!!.hasSteamLag)
        assertNotNull(eval.bestLineBadge)
        assertTrue(eval.bestLineBadge!!.contains("DraftKings"))
        assertEquals(1, com.example.domain.SharpConsensusEngine.estimateCreditsCost("h2h"))
    }

    @Test
    fun `v7 hard integrity gates block pickem ml collision non half lines stale live lines and injury shocks`() {
        assertFalse(com.example.domain.CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(24.4))
        assertTrue(com.example.domain.CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(-3.5))
        assertTrue(com.example.domain.CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(48.0))

        val mlLeg = ComboLeg(
            legId = "ml_1",
            eventId = "same_ev",
            sport = SportLeague.NBA,
            matchup = "Boston Celtics @ Milwaukee Bucks",
            marketCategory = MarketCategory.MATCH_WINNER,
            marketGroup = com.example.model.MarketGroup.MATCH_WINNER,
            selectionSide = com.example.model.SelectionSide.HOME,
            selectionLabel = "Milwaukee Bucks Moneyline",
            benchmarkLine = "FanDuel -112",
            americanOdds = -112,
            decimalOdds = 1.8929,
            estimatedLegHitPct = 56.0,
            zeroBiasRationale = "Edge",
            liveStateFactor = "Pre",
            historicalEfficiencyFactor = "Strong",
            externalWeatherRestFactor = "Indoor"
        )
        val pickemSpreadLeg = mlLeg.copy(
            legId = "pk_1",
            marketCategory = MarketCategory.MARGIN_SPREAD,
            marketGroup = com.example.model.MarketGroup.SPREAD,
            numericLine = 0.0,
            selectionLabel = "Milwaukee Bucks +0.0",
            benchmarkLine = "0.0 (-110)"
        )
        assertFalse(com.example.domain.CopulaAndKellyEngine.areSameGameLegsCompatible(mlLeg, pickemSpreadLeg))

        val nowMs = System.currentTimeMillis()
        val staleLiveEvent = LiveGameEvent(
            eventId = "live_stale_1",
            anonymousProfileCode = "NBA_STALE",
            sport = SportLeague.NBA,
            awayName = "Boston Celtics",
            awayAbbr = "BOS",
            awayScore = 54,
            awayRecord = "40-15",
            homeName = "Milwaukee Bucks",
            homeAbbr = "MIL",
            homeScore = 51,
            homeRecord = "38-17",
            state = GameState.IN,
            period = 2,
            displayClock = "2:15",
            statusDetail = "Q2 2:15",
            startTimeIso = "2026-11-27T23:00Z",
            scoreDiff = -3,
            venueName = "Fiserv Forum",
            venueCity = "Milwaukee",
            isIndoor = true,
            homeMoneylineOdds = -120,
            awayMoneylineOdds = 102,
            hasLiveBookmakerMoneyline = true,
            oddsFetchedAtEpochMs = nowMs - 600_000L
        )
        val otherPreEvent = staleLiveEvent.copy(
            eventId = "pre_ok_2",
            state = GameState.PRE,
            oddsFetchedAtEpochMs = nowMs
        )
        val staleCard = RecommendedComboCard(
            cardId = "stale_card",
            title = "Live Stale Attempt",
            strategyTag = "CORE +EV",
            legs = listOf(
                mlLeg.copy(eventId = "live_stale_1"),
                mlLeg.copy(legId = "ok_2", eventId = "pre_ok_2")
            ),
            combinedMultiplier = 3.58,
            coinFlipBaselinePct = 27.9,
            modelProjectedHitPct = 32.0,
            edgeDeltaPct = 4.1,
            correlationSummary = "Cross"
        )
        val validatedStale = ComboValidator.validateAndSanitizeCards(
            rawCards = listOf(staleCard),
            eventsById = mapOf("live_stale_1" to staleLiveEvent, "pre_ok_2" to otherPreEvent),
            mode = EngineMode.MIXED_SGC_CROSS,
            previousCards = emptyList(),
            groundingSources = emptyList()
        )
        assertTrue(validatedStale.isEmpty())

        val injuredHomeEvent = otherPreEvent.copy(
            eventId = "inj_home_1",
            ruledOutKeyPlayers = listOf("MIL|Milwaukee Bucks|Giannis Antetokounmpo|Out")
        )
        val injuryBlockedCard = staleCard.copy(
            legs = listOf(
                mlLeg.copy(eventId = "inj_home_1"),
                mlLeg.copy(legId = "ok_2", eventId = "pre_ok_2")
            )
        )
        val validatedInjured = ComboValidator.validateAndSanitizeCards(
            rawCards = listOf(injuryBlockedCard),
            eventsById = mapOf("inj_home_1" to injuredHomeEvent, "pre_ok_2" to otherPreEvent),
            mode = EngineMode.MIXED_SGC_CROSS,
            previousCards = emptyList(),
            groundingSources = emptyList()
        )
        assertTrue(validatedInjured.isEmpty())
    }

    @Test
    fun `v7 gaussian copula sgp pricing quarter kelly log growth and hold fire gate work accurately`() {
        val favMl = ComboLeg(
            legId = "sgp_1",
            eventId = "nfl_sgp_1",
            sport = SportLeague.NFL,
            matchup = "Detroit Lions @ Green Bay Packers",
            marketCategory = MarketCategory.MATCH_WINNER,
            marketGroup = com.example.model.MarketGroup.MATCH_WINNER,
            selectionSide = com.example.model.SelectionSide.HOME,
            selectionLabel = "Green Bay Packers Moneyline",
            benchmarkLine = "FanDuel -150",
            americanOdds = -150,
            decimalOdds = 1.6667,
            estimatedLegHitPct = 62.0,
            calibratedProb = 0.62,
            zeroBiasRationale = "Home efficiency",
            liveStateFactor = "Pre",
            historicalEfficiencyFactor = "Top-5",
            externalWeatherRestFactor = "Clear"
        )
        val gameOver = favMl.copy(
            legId = "sgp_2",
            marketCategory = MarketCategory.TOTAL_OVER_UNDER,
            marketGroup = com.example.model.MarketGroup.TOTAL,
            selectionSide = com.example.model.SelectionSide.OVER,
            numericLine = 48.5,
            selectionLabel = "Over 48.5 Total Points",
            benchmarkLine = "O 48.5 (-110)",
            americanOdds = -110,
            decimalOdds = 1.9091,
            estimatedLegHitPct = 55.0,
            calibratedProb = 0.55
        )
        val gameUnder = gameOver.copy(
            legId = "sgp_3",
            selectionSide = com.example.model.SelectionSide.UNDER,
            selectionLabel = "Under 48.5 Total Points",
            benchmarkLine = "U 48.5 (-110)"
        )

        val posCopula = com.example.domain.CopulaAndKellyEngine.priceParlayJointProbability(listOf(favMl, gameOver))
        val negCopula = com.example.domain.CopulaAndKellyEngine.priceParlayJointProbability(listOf(favMl, gameUnder))

        assertTrue(posCopula.averagePairwiseRho > 0.0)
        assertTrue(posCopula.jointProbability > posCopula.independentProbability)
        assertTrue(negCopula.averagePairwiseRho < 0.0)
        assertTrue(negCopula.jointProbability < negCopula.independentProbability)

        val kellyPos = com.example.domain.CopulaAndKellyEngine.computeQuarterKellyLogGrowth(
            jointProbability = 0.36,
            combinedDecimalOdds = 3.18
        )
        assertTrue(kellyPos.evPercent > 10.0)
        assertTrue(kellyPos.quarterKellyFraction > 0.0)
        assertTrue(kellyPos.expectedLogGrowth > 0.0)

        val kellyNeg = com.example.domain.CopulaAndKellyEngine.computeQuarterKellyLogGrowth(
            jointProbability = 0.25,
            combinedDecimalOdds = 3.18
        )
        assertEquals(0.0, kellyNeg.quarterKellyFraction, 1e-9)
        assertEquals(0.0, kellyNeg.expectedLogGrowth, 1e-9)

        assertTrue(com.example.domain.CopulaAndKellyEngine.shouldHoldFireBoard(listOf(-1.2, 0.8, 1.9)))
        assertFalse(com.example.domain.CopulaAndKellyEngine.shouldHoldFireBoard(listOf(1.1, 3.4)))
    }

    @Test
    fun `v7 online platt calibration clv delta and dual ledger auto settlement with tennis linescores push void boost and last leg hedge`() = runBlocking {
        val bounded = com.example.domain.PlattCalibrationEngine.boundContextualProbability(
            anchorSharpProb = 0.54,
            uncalibratedModelProb = 0.72,
            isThinOrPropMarket = false
        )
        assertEquals(0.575, bounded, 1e-6)

        val cal1 = com.example.domain.PlattCalibrationEngine.updateCalibrationOnline(
            existing = null,
            calibrationKey = "americanfootball_nfl_SPREAD_PRE",
            rawProb = 0.56,
            outcomeBinary = 1.0,
            clvDelta = 0.028
        )
        assertEquals(1, cal1.gradedCount)
        assertEquals(1, cal1.winsCount)
        assertTrue(cal1.beta > 0.0)
        assertEquals(1, cal1.clvSampleCount)

        val weights = com.example.domain.PlattCalibrationEngine.updateGlobalModifierWeights(
            existing = null,
            outcomeError = 0.44,
            clvDelta = 0.03,
            hadWeatherSignal = true,
            hadSlumpSignal = false,
            hadRestSignal = true
        )
        assertTrue(weights.weatherWeight in 0.25..1.75)
        assertTrue(weights.weatherWeight > 1.0)
        assertEquals(1.0, weights.slumpWeight, 1e-6)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ZeroBiasDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.zeroBiasDao()
            val settlement = com.example.data.AutoSettlementService(
                context = context,
                dao = dao,
                comboHistoryRepository = null
            )

            val wtaNestedJson = """
                {
                  "events": [
                    {
                      "id": "wta_tourn_1",
                      "groupings": [
                        {
                          "competitions": [
                            {
                              "id": "wta_match_101",
                              "status": {
                                "type": { "state": "post", "completed": true, "shortDetail": "Final" }
                              },
                              "competitors": [
                                {
                                  "homeAway": "away",
                                  "winner": false,
                                  "athlete": { "displayName": "Maria Lourdes Carle", "shortName": "Carle" },
                                  "linescores": [ { "value": 4.0 }, { "value": 5.0 } ]
                                },
                                {
                                  "homeAway": "home",
                                  "winner": true,
                                  "athlete": { "displayName": "Martina Trevisan", "shortName": "Trevisan" },
                                  "linescores": [ { "value": 6.0 }, { "value": 7.0 } ]
                                }
                              ]
                            },
                            {
                              "id": "wta_match_walkover",
                              "status": {
                                "type": { "state": "post", "completed": true, "detail": "Walkover", "shortDetail": "W/O" }
                              },
                              "competitors": [
                                {
                                  "homeAway": "away",
                                  "athlete": { "displayName": "Julia Riera", "shortName": "Riera" }
                                },
                                {
                                  "homeAway": "home",
                                  "athlete": { "displayName": "Ipek Oz", "shortName": "Oz" }
                                }
                              ]
                            }
                          ]
                        }
                      ]
                    }
                  ]
                }
            """.trimIndent()

            val parsedTennis = settlement.parseEspnScoreboardForSettlement(wtaNestedJson, SportLeague.TENNIS_WTA)
            assertEquals(2, parsedTennis.size)
            val completedMatch = parsedTennis.first { it.espnEventId == "wta_match_101" }
            assertEquals(13.0, completedMatch.homeTennisGamesSum!!, 1e-4)
            assertEquals(9.0, completedMatch.awayTennisGamesSum!!, 1e-4)

            val tennisOverLeg = com.example.data.local.GradedSlipLeg(
                legHash = "hash_wta_over",
                eventId = "wta_match_101",
                sportBadge = "WTA",
                sportKey = "tennis_wta_buenos_aires",
                espnLeaguePath = "tennis/wta",
                espnEventId = "wta_match_101",
                matchup = "Maria Lourdes Carle @ Martina Trevisan",
                homeTeamFull = "Martina Trevisan",
                awayTeamFull = "Maria Lourdes Carle",
                commenceTimeIso = "2026-11-25T18:00Z",
                commenceTimeMs = 1_764_093_600_000L,
                sportDurationBufferMs = 9_000_000L,
                marketGroup = "TOTAL",
                selectionSide = "OVER",
                selectionLabel = "Over 21.5 Match Games",
                numericLine = 21.5,
                americanOdds = -110,
                decimalOdds = 1.9091,
                bookmakerKey = "fanduel",
                rawProb = 0.56,
                calibratedProb = 0.56,
                sharpConsensusProb = 0.55
            )
            val settledOver = settlement.gradeLegFromScoreRecord(
                leg = tennisOverLeg,
                homeScore = completedMatch.homeTennisGamesSum,
                awayScore = completedMatch.awayTennisGamesSum,
                totalOverride = completedMatch.homeTennisGamesSum + completedMatch.awayTennisGamesSum,
                isWalkoverOrVoid = completedMatch.isWalkoverOrVoid,
                tierLabel = "TIER1_ESPN",
                summaryText = "6-4, 7-5"
            )
            assertEquals(com.example.model.LegSettlementStatus.WON, settledOver!!.settlementStatus)

            val walkoverMatch = parsedTennis.first { it.espnEventId == "wta_match_walkover" }
            assertTrue(walkoverMatch.isWalkoverOrVoid)
            val settledVoid = settlement.gradeLegFromScoreRecord(
                leg = tennisOverLeg.copy(legHash = "hash_void", eventId = "wta_match_walkover"),
                homeScore = 0.0,
                awayScore = 0.0,
                totalOverride = 0.0,
                isWalkoverOrVoid = true,
                tierLabel = "TIER1_ESPN",
                summaryText = "Walkover"
            )
            assertEquals(com.example.model.LegSettlementStatus.VOID, settledVoid!!.settlementStatus)

            // ShadowLedger deduplicates identical legHashes across repeated refreshes
            val sampleCard = RecommendedComboCard(
                cardId = "dup_test_card",
                title = "Shadow Dedup Test",
                strategyTag = "CORE +EV",
                legs = listOf(
                    ComboLeg(
                        legId = "sl_1",
                        eventId = "wta_match_101",
                        sport = SportLeague.TENNIS_WTA,
                        matchup = "Maria Lourdes Carle @ Martina Trevisan",
                        marketCategory = MarketCategory.TOTAL_OVER_UNDER,
                        marketGroup = com.example.model.MarketGroup.TOTAL,
                        selectionSide = com.example.model.SelectionSide.OVER,
                        numericLine = 21.5,
                        selectionLabel = "Over 21.5 Match Games",
                        benchmarkLine = "O 21.5 (-110)",
                        americanOdds = -110,
                        decimalOdds = 1.9091,
                        estimatedLegHitPct = 56.0,
                        zeroBiasRationale = "Clay games",
                        liveStateFactor = "Pre",
                        historicalEfficiencyFactor = "Hold %",
                        externalWeatherRestFactor = "Clay"
                    )
                ),
                combinedMultiplier = 1.9091,
                coinFlipBaselinePct = 52.4,
                modelProjectedHitPct = 56.0,
                edgeDeltaPct = 3.6,
                correlationSummary = "Single"
            )
            settlement.recordRecommendationsToShadowLedger(listOf(sampleCard), emptyMap())
            settlement.recordRecommendationsToShadowLedger(listOf(sampleCard), emptyMap())
            assertEquals(1, dao.getPendingShadowLegs().size)
            assertEquals(1, dao.getPendingShadowSlips().size)

            // Push/Void (1.00x) + +30% Profit Boost parlay repricing
            val wonLegA = tennisOverLeg.copy(
                legHash = "w1",
                decimalOdds = 2.00,
                settlementStatus = com.example.model.LegSettlementStatus.WON
            )
            val pushLegB = tennisOverLeg.copy(
                legHash = "p2",
                decimalOdds = 1.91,
                settlementStatus = com.example.model.LegSettlementStatus.PUSH
            )
            val repricedBoosted = com.example.domain.LiveHedgeCalculator.repriceSlipWithPushVoid(
                legs = listOf(wonLegA, pushLegB),
                stakeUsd = 10.0,
                profitBoostPct = 30
            )
            assertEquals(com.example.model.LegSettlementStatus.WON, repricedBoosted.overallStatus)
            assertEquals(1, repricedBoosted.pushOrVoidCount)
            assertEquals(2.30, repricedBoosted.effectiveDecimalMultiplier, 1e-4)
            assertEquals(23.0, repricedBoosted.grossPayoutUsd, 1e-2)
            assertEquals(13.0, repricedBoosted.netProfitUsd, 1e-2)

            // Last-Leg Hedge Calculator when N-1 legs WON and exact 1 leg PENDING
            val pendingFinalLeg = tennisOverLeg.copy(
                legHash = "pend_last",
                marketGroup = "MATCH_WINNER",
                selectionSide = "HOME",
                matchup = "Detroit Lions @ Green Bay Packers",
                selectionLabel = "Green Bay Packers ML",
                americanOdds = 120,
                decimalOdds = 2.20,
                opposingBestBookName = "DraftKings",
                opposingBestAmericanOdds = 130,
                settlementStatus = com.example.model.LegSettlementStatus.PENDING
            )
            val hedge = com.example.domain.LiveHedgeCalculator.evaluateLastLegHedge(
                slipId = "slip_hedge_1",
                legs = listOf(wonLegA, pendingFinalLeg),
                stakeUsd = 10.0,
                profitBoostPct = 0
            )
            assertNotNull(hedge)
            assertEquals(44.00, hedge!!.activeGrossPayoutUsd, 1e-2)
            assertEquals("DraftKings", hedge.bestOpposingSportsbook)
            assertEquals(19.13, hedge.equalProfitHedgeStakeUsd, 0.02)
            assertEquals(14.87, hedge.lockedNetRiskFreeProfitUsd, 0.02)
            assertEquals(7.69, hedge.breakevenFreerollStakeUsd, 0.02)
        } finally {
            db.close()
        }
    }
}
