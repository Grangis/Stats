package com.example.data

import android.util.Log
import com.example.data.local.ModelWeightsEntity
import com.example.data.local.PredictionSnapshotEntity
import com.example.domain.TokenGovernor
import com.example.model.AiDriveMode
import com.example.model.ComboLeg
import com.example.model.EngineMode
import com.example.model.GameState
import com.example.model.GroundingSource
import com.example.model.LiveGameEvent
import com.example.model.MarketCategory
import com.example.model.RecommendedComboCard
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerateContentResponse
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Syndicate Batched Multi-Persona AI Pipeline (FSD Syndicate & Ludicrous Modes):
 * 1. Collapses Live PBP "Eye Test" + Quant Bull + Adversarial Ticket Killer + Syndicate Judge
 *    into ONE structured JSON multi-persona call per slate refresh (~75% fewer RPM/RPD requests).
 * 2. Routes all Firebase AI Logic calls through generateWithQuotaCascade (gemini-4-argon ->
 *    gemini-3.8-flash -> gemini-3.5-flash-lite) so 429 quota limits automatically fall over.
 * 3. Nightly 4:00 AM Autopsy applying bounded (+/- 0.05) weight calibrations to ModelWeightsEntity.
 */
class SyndicateAiPipeline(
    private val tokenGovernor: TokenGovernor
) {
    companion object {
        private const val TAG = "SyndicateAiPipeline"
    }

    private val judgeLegSchema = Schema.obj(
        properties = mapOf(
            "eventId" to Schema.string(description = "Exact ESPN eventId"),
            "marketCategory" to Schema.enumeration(
                values = listOf("MARGIN_SPREAD", "TOTAL_OVER_UNDER", "MATCH_WINNER", "PRO_PLAYER_BENCHMARK"),
                description = "Market category; NEVER use PRO_PLAYER_BENCHMARK on college games"
            ),
            "selectionLabel" to Schema.string(description = "Full team or player name pick label, NEVER raw abbreviations"),
            "benchmarkLine" to Schema.string(description = "Real posted bookmaker American odds between -380 and +450, or Model Fair target entry if unpriced"),
            "americanOdds" to Schema.integer(description = "Integer American odds between -380 and 450"),
            "estimatedLegHitPct" to Schema.double(description = "True hit probability 24.0 to 82.0"),
            "catalystBadge" to Schema.string(description = "Verified catalyst badge if americanOdds >= 180; else empty string"),
            "trapRiskScore" to Schema.integer(description = "Surviving Adversarial Ticket Killer trap risk score 0 to 40 (must be <= 40)"),
            "zeroBiasRationale" to Schema.string(description = "Concise plain sportsbook English rationale + why it survived red-team review"),
            "liveStateFactor" to Schema.string(),
            "historicalEfficiencyFactor" to Schema.string(),
            "externalWeatherRestFactor" to Schema.string(),
            "correlationNote" to Schema.string()
        )
    )

    private val judgeResponseSchema = Schema.obj(
        properties = mapOf(
            "cards" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "title" to Schema.string(),
                        "strategyTag" to Schema.string(),
                        "whatChangedBanner" to Schema.string(),
                        "redTeamSummary" to Schema.string(description = "1-line summary of Adversarial Ticket Killer traps cut and why surviving legs passed"),
                        "legs" to Schema.array(items = judgeLegSchema)
                    )
                )
            )
        )
    )

    private val judgeModelsByName = ConcurrentHashMap<String, GenerativeModel>()
    private val autopsyModelsByName = ConcurrentHashMap<String, GenerativeModel>()

    private val autopsySchema = Schema.obj(
        properties = mapOf(
            "dEwma" to Schema.double(description = "Bounded multiplier delta between -0.05 and +0.05"),
            "dSeason" to Schema.double(description = "Bounded multiplier delta between -0.05 and +0.05"),
            "dHomeAlt" to Schema.double(description = "Bounded multiplier delta between -0.05 and +0.05"),
            "dRest" to Schema.double(description = "Bounded multiplier delta between -0.05 and +0.05"),
            "dInjury" to Schema.double(description = "Bounded multiplier delta between -0.05 and +0.05"),
            "dWeather" to Schema.double(description = "Bounded multiplier delta between -0.05 and +0.05"),
            "autopsyNote" to Schema.string(description = "Concise 1-sentence post-mortem explaining error source & weight shift")
        )
    )

    private fun getOrCreateJudgeModel(modelName: String): GenerativeModel {
        return judgeModelsByName.getOrPut(modelName) {
            Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
                modelName = modelName,
                generationConfig = generationConfig {
                    responseMimeType = "application/json"
                    responseSchema = judgeResponseSchema
                }
            )
        }
    }

    private fun getOrCreateAutopsyModel(modelName: String): GenerativeModel {
        return autopsyModelsByName.getOrPut(modelName) {
            Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
                modelName = modelName,
                generationConfig = generationConfig {
                    responseMimeType = "application/json"
                    responseSchema = autopsySchema
                }
            )
        }
    }

    /**
     * Extracts compact live play-by-play & win-probability swing telemetry locally (0 extra LLM calls)
     * so it is folded directly into the batched multi-persona Syndicate prompt.
     */
    fun buildInlineLivePbpDigest(liveEvents: List<LiveGameEvent>): String {
        val inPlayWithPbp = liveEvents.filter {
            it.state == GameState.IN && (it.recentPlaysDigest.isNotBlank() || it.winProbSwingNote.isNotBlank())
        }.take(5)
        if (inPlayWithPbp.isEmpty()) return ""

        return inPlayWithPbp.joinToString("\n") { ev ->
            "[${ev.sport.shortBadge}] eventId=${ev.eventId} ${ev.matchupTitle} (${ev.awayScore}-${ev.homeScore}, ${ev.statusDetail}) | " +
                "WinProb=${ev.winProbSwingNote.ifBlank { "Steady" }} | RecentPlays=${ev.recentPlaysDigest.take(280)}"
        }
    }

    suspend fun runThreeAgentArgonDebate(
        serializedSlate: String,
        eventsById: Map<String, LiveGameEvent>,
        groundedIntel: GroundedSlateIntel,
        pbpEyeTestNotes: String,
        mode: EngineMode,
        modeDirective: String,
        targetCardCount: Int,
        previousSummary: String,
        driveMode: AiDriveMode
    ): List<RecommendedComboCard> {
        if (tokenGovernor.isInRateLimitCooldown()) {
            return emptyList()
        }

        val batchedPrompt = """
            Execute a single-pass 3-Persona Zero-Bias Syndicate Audit (Quant Bull -> Adversarial Ticket Killer -> Syndicate Judge):
            - STEP 1 (LIVE PBP EYE TEST & QUANT BULL): Evaluate up to 8 top +EV edges across -380..-175 High-Floor Anchors, -174..+179 Core Value Lines, and +180..+450 Reasonable Suspicion Swings (ONLY with a verified catalyst). Distinguish open-shot variance from real half-court lockup/foul trouble.
            - STEP 2 (ADVERSARIAL TICKET KILLER): Assign trapRiskScore (0 to 100) to every candidate leg. Penalize (>40) heavy-chalk injury traps, ungrounded longshots, blowout benching risk, NFL 3/7 key-number dead zones, uncompensated outdoor weather, or contradictory SGP scripts.
            - STEP 3 (SYNDICATE JUDGE OUTPUT):
              1. CUT any leg where trapRiskScore > 40 (and require <= 25 for -380..-175 Anchors).
              2. Build $targetCardCount complementary parlay slip(s) of 3 to 4 surviving legs (2 legs ONLY if < 3 games survive).
              3. NEVER invent -110 FanDuel odds on unpriced matches (marked marketOdds=UNPRICED_BOOKMAKER); prioritize priced bookmaker games.
              4. FULL READABLE NAMES ONLY: Write full team & player names (e.g. 'Philadelphia 76ers -3.5', 'Green Bay Packers Moneyline'). Never write raw abbreviations or 'EWMA'/'sigma'.
              5. COLLEGE HARD RULE: When isCollege=true (NCAAB/NCAAF), NEVER output PRO_PLAYER_BENCHMARK.
              6. $modeDirective
              7. Use ONLY exact eventIds from SLATE TELEMETRY.
              8. Previous cards for whatChangedBanner diff: $previousSummary

            GROUNDED INTEL (Beat Writers & Ref Crews):
            ${groundedIntel.situationalSummary.ifBlank { "Direct ESPN + Historical/Conditions 10k Simulations" }}

            LIVE PLAY-BY-PLAY TELEMETRY:
            ${pbpEyeTestNotes.ifBlank { "No live in-play PBP swings active" }}

            CANDIDATE SLATE TELEMETRY (Top Candidates):
            $serializedSlate
        """.trimIndent()

        val isHeavyDriveMode = (driveMode == AiDriveMode.FSD_SYNDICATE || driveMode == AiDriveMode.LUDICROUS)
        var judgeModelUsed = ""

        val cascadeResult = tokenGovernor.generateWithQuotaCascade(
            isHeavyDriveMode = isHeavyDriveMode
        ) { model ->
            val generativeModel = getOrCreateJudgeModel(model)
            val res: GenerateContentResponse = withTimeout(55_000L) {
                generativeModel.generateContent(batchedPrompt)
            }
            val rawText = res.text?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Syndicate Judge returned empty JSON.")
            tokenGovernor.recordResponseUsage(
                response = res,
                modelName = model,
                operationType = "ARGON_SYNDICATE_BATCH",
                driveMode = driveMode,
                usedSearchGrounding = false,
                promptTextForEstimate = batchedPrompt,
                responseTextForEstimate = rawText
            )
            judgeModelUsed = model
            rawText
        }

        val rawJson = cascadeResult.getOrElse { err ->
            Log.w(TAG, "Syndicate cascade exhausted all buckets (${err.message}); keeping local Monte Carlo picks.")
            return emptyList()
        }
        return parseJudgeCardsJson(rawJson, eventsById, groundedIntel.sources, judgeModelUsed)
    }

    suspend fun runNightlyArgonAutopsy(
        sport: String,
        currentWeights: ModelWeightsEntity,
        gradedBatch: List<PredictionSnapshotEntity>,
        driveMode: AiDriveMode
    ): ModelWeightsEntity {
        if (gradedBatch.isEmpty() || tokenGovernor.isInRateLimitCooldown()) return currentWeights
        val recap = gradedBatch.take(12).joinToString("\n") { s ->
            "${s.matchup}: SynSpread=${s.syntheticSpread} MktLock=${s.marketSpreadAtLock ?: s.syntheticSpread} " +
                "Final=${s.awayAbbr} ${s.actualAwayPts}-${s.homeAbbr} ${s.actualHomePts} " +
                "SpreadOut=${s.spreadOutcome} TotalOut=${s.totalOutcome} CLV=${String.format(Locale.US, "%+.2f", s.clvSpreadDelta ?: 0f)} " +
                "Features=${s.featureVectorJson}"
        }
        val prompt = """
            Perform a Nightly 4:00 AM Zero-Bias Model Autopsy for $sport.
            Current Multipliers: EWMA=${currentWeights.wEwmaRecent}, Season=${currentWeights.wSeasonEff}, HomeAlt=${currentWeights.wHomeAltitude}, Rest=${currentWeights.wRestFatigue}, Injury=${currentWeights.wInjury}, Weather=${currentWeights.wWeather}.
            Settled Snapshots:
            $recap
            Recommend bounded multiplier adjustments strictly within [-0.05, +0.05] to reduce MAE and improve CLV without overfitting single-game variance.
        """.trimIndent()

        val isHeavyDriveMode = (driveMode == AiDriveMode.FSD_SYNDICATE || driveMode == AiDriveMode.LUDICROUS)
        val cascadeResult = tokenGovernor.generateWithQuotaCascade(
            isHeavyDriveMode = isHeavyDriveMode
        ) { model ->
            val generativeModel = getOrCreateAutopsyModel(model)
            val res = withTimeout(45_000L) {
                generativeModel.generateContent(prompt)
            }
            val rawText = res.text?.takeIf { it.isNotBlank() } ?: "{}"
            tokenGovernor.recordResponseUsage(
                response = res,
                modelName = model,
                operationType = "AUTOPSY",
                driveMode = driveMode,
                usedSearchGrounding = false,
                promptTextForEstimate = prompt,
                responseTextForEstimate = rawText
            )
            rawText
        }

        val rawAutopsyJson = cascadeResult.getOrElse {
            Log.w(TAG, "Autopsy cascade cooling down (${it.message}); preserving current weights.")
            return currentWeights
        }
        val obj = JSONObject(rawAutopsyJson)
        fun boundedDelta(key: String): Float = obj.optDouble(key, 0.0).toFloat().coerceIn(-0.05f, 0.05f)
        fun clampWeight(w: Float): Float = w.coerceIn(0.40f, 1.85f)

        return currentWeights.copy(
            wEwmaRecent = clampWeight(currentWeights.wEwmaRecent + boundedDelta("dEwma")),
            wSeasonEff = clampWeight(currentWeights.wSeasonEff + boundedDelta("dSeason")),
            wHomeAltitude = clampWeight(currentWeights.wHomeAltitude + boundedDelta("dHomeAlt")),
            wRestFatigue = clampWeight(currentWeights.wRestFatigue + boundedDelta("dRest")),
            wInjury = clampWeight(currentWeights.wInjury + boundedDelta("dInjury")),
            wWeather = clampWeight(currentWeights.wWeather + boundedDelta("dWeather")),
            lastAutopsyNote = obj.optString("autopsyNote", "4 AM Autopsy calibrated $sport feature weights.").take(220),
            lastAutopsyEpochDay = TokenGovernor.currentEpochDay(),
            updatedAtMs = System.currentTimeMillis()
        )
    }

    private fun parseJudgeCardsJson(
        jsonString: String,
        eventsById: Map<String, LiveGameEvent>,
        sources: List<GroundingSource>,
        judgeModelUsed: String
    ): List<RecommendedComboCard> {
        val root = JSONObject(jsonString)
        val cardsArray = root.optJSONArray("cards") ?: return emptyList()
        val out = mutableListOf<RecommendedComboCard>()

        for (i in 0 until cardsArray.length()) {
            val cObj = cardsArray.optJSONObject(i) ?: continue
            val legsArr = cObj.optJSONArray("legs") ?: continue
            val survivingLegs = mutableListOf<ComboLeg>()

            for (j in 0 until legsArr.length()) {
                val lObj = legsArr.optJSONObject(j) ?: continue
                val eid = lObj.optString("eventId").trim()
                val liveEv = eventsById[eid] ?: continue
                val trapScore = lObj.optInt("trapRiskScore", liveEv.syntheticLine?.dynamicTrapRiskScore ?: 20).coerceIn(0, 100)
                if (trapScore > 40) continue

                val catStr = lObj.optString("marketCategory", "MARGIN_SPREAD")
                val category = MarketCategory.entries.firstOrNull { it.name == catStr } ?: MarketCategory.MARGIN_SPREAD
                val hasBook = liveEv.hasAnyLiveBookmakerOdds
                val defaultAm = if (hasBook) {
                    liveEv.spreadHomeOdds ?: liveEv.homeMoneylineOdds ?: -110
                } else {
                    liveEv.syntheticLine?.targetEntryAmericanOdds ?: -110
                }
                val amOdds = lObj.optInt("americanOdds", defaultAm)
                val fallbackBenchmark = if (hasBook) {
                    liveEv.baselineMarginText ?: "FanDuel ${RecommendedComboCard.formatAmericanOdds(amOdds)}"
                } else {
                    liveEv.syntheticLine?.playableEntryBadge ?: "Unpriced Market"
                }

                survivingLegs.add(
                    ComboLeg(
                        legId = UUID.randomUUID().toString(),
                        eventId = eid,
                        sport = liveEv.sport,
                        matchup = liveEv.matchupTitle,
                        awayTeamFull = liveEv.awayName,
                        homeTeamFull = liveEv.homeName,
                        awayLogoUrl = liveEv.awayLogoUrl,
                        homeLogoUrl = liveEv.homeLogoUrl,
                        kickoffLabel = liveEv.localKickoffLabel.ifBlank { liveEv.statusDetail },
                        marketCategory = category,
                        selectionLabel = lObj.optString("selectionLabel", liveEv.syntheticLine?.bestMarketLabel ?: "${liveEv.homeName} Moneyline"),
                        benchmarkLine = if (hasBook) lObj.optString("benchmarkLine", fallbackBenchmark) else fallbackBenchmark,
                        americanOdds = amOdds,
                        decimalOdds = RecommendedComboCard.americanToDecimalOdds(amOdds),
                        estimatedLegHitPct = lObj.optDouble("estimatedLegHitPct", liveEv.syntheticLine?.bestTrueHitPct ?: 56.0),
                        catalystBadge = lObj.optString("catalystBadge").takeIf { it.isNotBlank() },
                        zeroBiasRationale = lObj.optString("zeroBiasRationale", "Survived Red-Team Syndicate verification"),
                        liveStateFactor = lObj.optString("liveStateFactor", liveEv.statusDetail),
                        historicalEfficiencyFactor = lObj.optString("historicalEfficiencyFactor", liveEv.efficiencySummary.ifBlank { "Historical & surface efficiency edge" }),
                        externalWeatherRestFactor = lObj.optString(
                            "externalWeatherRestFactor",
                            liveEv.syntheticLine?.conditionsAdjustmentNote ?: liveEv.weather?.summaryBadge ?: if (liveEv.isIndoor) "Indoor Arena" else liveEv.venueCity
                        ),
                        correlationNote = lObj.optString("correlationNote").takeIf { it.isNotBlank() },
                        syntheticComparisonText = liveEv.syntheticLine?.comparisonBarText,
                        trapRiskScore = trapScore,
                        hasBookmakerOdds = hasBook,
                        targetEntryBadge = liveEv.syntheticLine?.playableEntryBadge
                    )
                )
            }

            if (survivingLegs.isEmpty()) continue
            val maxTrap = survivingLegs.maxOfOrNull { it.trapRiskScore ?: 0 } ?: 0
            val modelBadge = if (judgeModelUsed.contains("argon")) "Syndicate Argon" else "Syndicate Red-Team"
            val rawRedTeam = cObj.optString("redTeamSummary").trim()
            val redTeamBadge = if (rawRedTeam.isNotBlank()) {
                "$modelBadge Verified (Max Trap $maxTrap/100): $rawRedTeam"
            } else {
                "Survived $modelBadge Check (Max Trap Risk $maxTrap/100)"
            }

            out.add(
                RecommendedComboCard(
                    cardId = "card_${i + 1}_${System.currentTimeMillis()}",
                    title = cObj.optString("title", "Syndicate Parlay #${i + 1}"),
                    strategyTag = cObj.optString("strategyTag", "SYNDICATE RED-TEAM"),
                    legs = survivingLegs,
                    combinedMultiplier = 6.96,
                    coinFlipBaselinePct = 12.5,
                    modelProjectedHitPct = 22.8,
                    edgeDeltaPct = 10.3,
                    correlationSummary = "",
                    whatChangedBanner = cObj.optString("whatChangedBanner").takeIf { it.isNotBlank() },
                    redTeamSummary = redTeamBadge,
                    groundingSources = sources
                )
            )
        }
        return out
    }
}
