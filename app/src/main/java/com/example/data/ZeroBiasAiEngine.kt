package com.example.data

import android.util.Log
import com.example.data.local.GroundingCacheEntity
import com.example.data.local.SyncMetadataEntity
import com.example.data.local.ZeroBiasDao
import com.example.domain.ComboValidator
import com.example.domain.TokenGovernor
import com.example.model.AiDriveMode
import com.example.model.ComboLeg
import com.example.model.EngineMode
import com.example.model.GameState
import com.example.model.GroundingSource
import com.example.model.LiveGameEvent
import com.example.model.MarketCategory
import com.example.model.RecommendedComboCard
import com.example.model.SessionSplitConfig
import com.example.util.LenientJson
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class AiQuotaCoolingException(message: String = "All free-tier model buckets cooling down") :
    IllegalStateException(message)

data class GroundedSlateIntel(
    val situationalSummary: String,
    val sources: List<GroundingSource>
)

data class SniperVerificationResult(
    val updatedCard: RecommendedComboCard,
    val mergedSources: List<GroundingSource>,
    val xRequestsRemaining: Int? = null,
    val xRequestsLastCost: Int? = null,
    val xRequestsUsed: Int? = null
)

data class UnsettledMatchQuery(
    val legHash: String,
    val eventId: String,
    val sportBadge: String,
    val matchup: String,
    val homeTeamFull: String,
    val awayTeamFull: String,
    val commenceTimeIso: String,
    val marketGroup: String,
    val selectionLabel: String,
    val participantName: String
)

data class GroundedMatchResolution(
    val legHash: String,
    val eventId: String,
    val isCompleted: Boolean,
    val isWalkoverOrVoid: Boolean,
    val homeScore: Double?,
    val awayScore: Double?,
    val totalGamesOrPoints: Double?,
    val playerStatValue: Double?,
    val summaryNote: String
)

class ZeroBiasAiEngine(
    private val dao: ZeroBiasDao? = null,
    private val tokenGovernor: TokenGovernor = TokenGovernor(dao),
    private val fanDuelClient: FanDuelOddsClient = FanDuelOddsClient(),
    private val syndicatePipeline: SyndicateAiPipeline = SyndicateAiPipeline(tokenGovernor)
) {

    companion object {
        private const val TAG = "ZeroBiasAiEngine"
        private const val PREGAME_GROUNDING_TTL_MS = 6L * 3600_000L // 6-hour pre-game TTL
        private const val PREGAME_COMBO_CACHE_TTL_MS = 60L * 60_000L // 60-minute pre-game slate line-hash cache
        private const val LIVE_COMBO_CACHE_TTL_MS = 3L * 60_000L // 3-minute live unchanged-score cache
        private const val MAX_BATCHED_CANDIDATES = 8
    }

    suspend fun generateWithQuotaCascade(
        isHeavyDriveMode: Boolean,
        invokeModel: suspend (modelName: String) -> String
    ): Result<String> = tokenGovernor.generateWithQuotaCascade(isHeavyDriveMode, invokeModel)

    @Volatile
    private var cachedSlateFingerprint: String = ""

    @Volatile
    private var cachedComboAtMs: Long = 0L

    @Volatile
    private var cachedValidatedCards: List<RecommendedComboCard> = emptyList()

    private val legSchema = Schema.obj(
        properties = mapOf(
            "eventId" to Schema.string(description = "Exact ESPN eventId from the provided candidate slate"),
            "marketCategory" to Schema.enumeration(
                values = listOf(
                    "MARGIN_SPREAD",
                    "TOTAL_OVER_UNDER",
                    "MATCH_WINNER",
                    "PRO_PLAYER_BENCHMARK"
                ),
                description = "Market category. For NCAAB and NCAAF college games, NEVER use PRO_PLAYER_BENCHMARK."
            ),
            "selectionLabel" to Schema.string(description = "Full readable pick label using FULL team or player names (NEVER raw abbreviations), e.g. 'Philadelphia 76ers -3.5', 'Green Bay Packers Moneyline', 'Over 224.5', or 'Nikola Jokić Over 26.5 Points'"),
            "benchmarkLine" to Schema.string(description = "Posted bookmaker American odds between -380 and +450, or Model Fair playable target entry when unpriced"),
            "americanOdds" to Schema.integer(description = "Integer American odds between -380 and 450"),
            "estimatedLegHitPct" to Schema.double(description = "Model zero-bias true hit probability percentage between 24.0 and 82.0"),
            "catalystBadge" to Schema.string(description = "If americanOdds >= 180, MUST be one of: 'Rest / B2B Fatigue Advantage', 'Opponent Key Starter Out', 'High 3PT-Volume Variance Matchup', 'Outdoor NFL Wind/Weather Total Compression', 'Live Q1 Cold-Shooting Overreaction'; else empty string"),
            "zeroBiasRationale" to Schema.string(description = "Concise 1-line plain sportsbook English rationale citing recent form, matchup pace, rest, surface, or weather without backend jargon"),
            "liveStateFactor" to Schema.string(description = "Live clock/score/pace or pre-game matchup pace factor in plain English"),
            "historicalEfficiencyFactor" to Schema.string(description = "Season & recent scoring/defensive/ranking trend in plain English"),
            "externalWeatherRestFactor" to Schema.string(description = "Rest/B2B fatigue, travel altitude, injury scratches, ref crew, surface, or outdoor weather"),
            "correlationNote" to Schema.string(description = "If paired in same pro game, explain positive game-script correlation; otherwise state independent +EV edge")
        )
    )

    private val cardSchema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string(description = "Readable sportsbook parlay title"),
            "strategyTag" to Schema.string(description = "Short uppercase tag like 'WIDE-SPECTRUM CORE +EV' or 'APEX CROSS-SPORT +EV'"),
            "whatChangedBanner" to Schema.string(description = "If recalculating from previous cards on live refresh, explain what shifted; else empty string"),
            "legs" to Schema.array(
                items = legSchema,
                description = "3 to 4 legs (or 2 legs if fewer candidate games exist)"
            )
        )
    )

    private val responseSchema = Schema.obj(
        properties = mapOf(
            "cards" to Schema.array(
                items = cardSchema,
                description = "Recommended ZeroBias Wide-Spectrum +EV combo cards"
            )
        )
    )

    private val groundedSearchModelsByName = ConcurrentHashMap<String, GenerativeModel>()
    private val structuredComboModelsByName = ConcurrentHashMap<String, GenerativeModel>()
    private val structuredSniperModelsByName = ConcurrentHashMap<String, GenerativeModel>()
    private val structuredSettlementModelsByName = ConcurrentHashMap<String, GenerativeModel>()

    private val sniperSchema = Schema.obj(
        properties = mapOf(
            "updates" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "eventId" to Schema.string(),
                        "verifiedLine" to Schema.string(description = "Latest verified live/pre-game FanDuel statistical line"),
                        "deltaBadge" to Schema.string(description = "Short movement & edge note, e.g. 'Line shifted -3.5 -> -2.5 | +Edge Boost'"),
                        "updatedHitPct" to Schema.double(description = "Refined zero-bias hit probability between 52.0 and 72.0")
                    )
                )
            )
        )
    )

    private val settlementSchema = Schema.obj(
        properties = mapOf(
            "results" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "legHash" to Schema.string(description = "Exact legHash from input"),
                        "eventId" to Schema.string(description = "Exact eventId from input"),
                        "isCompleted" to Schema.boolean(description = "True ONLY if the official match/game has finished"),
                        "isWalkoverOrVoid" to Schema.boolean(description = "True if match ended by walkover, retirement, cancellation, or player DNP"),
                        "homeScore" to Schema.double(description = "Official final score or total games won for homeTeamFull (0 if unknown)"),
                        "awayScore" to Schema.double(description = "Official final score or total games won for awayTeamFull (0 if unknown)"),
                        "totalGamesOrPoints" to Schema.double(description = "Total match games (e.g. 6-4, 7-5 -> 22.0) or total combined points"),
                        "playerStatValue" to Schema.double(description = "If marketGroup is PLAYER_PROP, official final stat value for participantName; else -1"),
                        "summaryNote" to Schema.string(description = "Short official boxscore summary, e.g. 'Final: 6-4, 6-3 (19 games)'")
                    )
                )
            )
        )
    )

    private fun getOrCreateGroundedSearchModel(modelName: String): GenerativeModel {
        return groundedSearchModelsByName.getOrPut(modelName) {
            Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
                modelName = modelName,
                tools = listOf(Tool.googleSearch())
            )
        }
    }

    private fun getOrCreateStructuredComboModel(modelName: String): GenerativeModel {
        return structuredComboModelsByName.getOrPut(modelName) {
            Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
                modelName = modelName,
                generationConfig = generationConfig {
                    responseMimeType = "application/json"
                    responseSchema = this@ZeroBiasAiEngine.responseSchema
                }
            )
        }
    }

    private fun getOrCreateStructuredSniperModel(modelName: String): GenerativeModel {
        return structuredSniperModelsByName.getOrPut(modelName) {
            Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
                modelName = modelName,
                generationConfig = generationConfig {
                    responseMimeType = "application/json"
                    responseSchema = sniperSchema
                }
            )
        }
    }

    private fun getOrCreateStructuredSettlementModel(modelName: String): GenerativeModel {
        return structuredSettlementModelsByName.getOrPut(modelName) {
            Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
                modelName = modelName,
                generationConfig = generationConfig {
                    responseMimeType = "application/json"
                    responseSchema = settlementSchema
                }
            )
        }
    }

    suspend fun enrichSlateWithGroundedSearch(
        candidates: List<LiveGameEvent>,
        driveMode: AiDriveMode = AiDriveMode.FSD_SYNDICATE,
        manualOverride: Boolean = false
    ): GroundedSlateIntel {
        if (candidates.isEmpty()) {
            return GroundedSlateIntel("", emptyList())
        }

        val nowMs = System.currentTimeMillis()
        val topCandidates = candidates.take(MAX_BATCHED_CANDIDATES)
        val localDao = dao

        val cachedSnippets = mutableListOf<String>()
        val cachedSources = mutableListOf<GroundingSource>()
        val uncachedEvents = mutableListOf<LiveGameEvent>()

        if (localDao != null) {
            localDao.pruneExpiredGroundingCache(nowMs - PREGAME_GROUNDING_TTL_MS * 2)
            for (ev in topCandidates) {
                val marketLineHash = buildEventMarketLineHash(ev)
                val cached = localDao.getGroundingCache(ev.eventId)
                val isValidPreGameCache = ev.state == GameState.PRE &&
                    cached != null &&
                    (nowMs - cached.cachedAtMs < PREGAME_GROUNDING_TTL_MS) &&
                    cached.injuriesHash == marketLineHash

                if (isValidPreGameCache && cached != null) {
                    if (cached.situationalSummary.isNotBlank()) {
                        cachedSnippets.add(cached.situationalSummary)
                    }
                    val parsedSrc = try {
                        LenientJson.decodeFromString<List<GroundingSource>>(cached.sourcesJson)
                    } catch (_: Exception) {
                        emptyList()
                    }
                    cachedSources.addAll(parsedSrc)
                } else {
                    uncachedEvents.add(ev)
                }
            }

            if (uncachedEvents.isEmpty() && cachedSnippets.isNotEmpty()) {
                val meta = localDao.getSyncMetadata("gemini_grounding_saved")
                localDao.upsertSyncMetadata(
                    SyncMetadataEntity(
                        syncKey = "gemini_grounding_saved",
                        lastSyncedMs = nowMs,
                        apiCallsSavedCount = (meta?.apiCallsSavedCount ?: 0) + 1
                    )
                )
                return GroundedSlateIntel(
                    situationalSummary = cachedSnippets.distinct().joinToString("\n").take(3500),
                    sources = cachedSources.distinctBy { it.uri }.take(6)
                )
            }
        } else {
            uncachedEvents.addAll(topCandidates)
        }

        // Respect 429 cooldown, ECO Mode (0 Search Grounding), & 5,000/mo free Search Grounding cap
        if (tokenGovernor.isInRateLimitCooldown() ||
            !tokenGovernor.canUseSearchGrounding(driveMode, manualOverride)
        ) {
            return GroundedSlateIntel(
                situationalSummary = cachedSnippets.distinct().joinToString("\n").take(3500),
                sources = cachedSources.distinctBy { it.uri }.take(6)
            )
        }

        val querySet = uncachedEvents.ifEmpty { topCandidates }.take(MAX_BATCHED_CANDIDATES)
        val topMatchups = querySet.joinToString("\n") { ev ->
            val synNote = ev.syntheticLine?.comparisonBarText?.let { " | $it" }.orEmpty()
            val refNote = if (ev.officialsCrew.isNotEmpty()) " | Officials=${ev.officialsCrew.joinToString(", ")}" else ""
            val lineDesc = if (ev.hasAnyLiveBookmakerOdds) {
                "Spread=${ev.baselineMarginText ?: "N/A"} O/U=${ev.baselineTotalValue ?: "N/A"}"
            } else {
                "UnpricedMarket(FairML=${ev.syntheticLine?.fairHomeMoneyline ?: "N/A"})"
            }
            "- [${ev.sport.shortBadge}] ${ev.awayName} (${ev.awayRecord}) at ${ev.homeName} (${ev.homeRecord}) | State=${ev.state} ${ev.statusDetail} | $lineDesc$synNote$refNote"
        }

        val prompt = """
            Use Google Search to gather concise, factual, zero-hype statistical & beat-writer intel for these active/upcoming matchups:
            $topMatchups

            Focus strictly on objective metrics:
            1. Beat-writer morning shootaround / practice participation notes, late lineup scratches, or minute restrictions.
            2. Assigned referee / officiating crew foul-rate, pace, offensive holding, or pass-interference tendencies (where officials are listed or announced).
            3. Recent 5-10 game offensive/defensive efficiency, surface form, pace ratings, and rest disadvantages.
            Keep the summary factual, compact, and strictly grounded in real reports.
        """.trimIndent()

        val isHeavyDriveMode = (driveMode == AiDriveMode.FSD_SYNDICATE || driveMode == AiDriveMode.LUDICROUS)
        var freshSources: List<GroundingSource> = emptyList()

        val cascadeResult = generateWithQuotaCascade(isHeavyDriveMode = isHeavyDriveMode) { model ->
            val generativeModel = getOrCreateGroundedSearchModel(model)
            val response = withTimeout(45_000L) {
                generativeModel.generateContent(prompt)
            }
            val textOut = runCatching { response.text.orEmpty() }.getOrDefault("").take(3200)
            tokenGovernor.recordResponseUsage(
                response = response,
                modelName = model,
                operationType = "GROUNDING",
                driveMode = driveMode,
                usedSearchGrounding = true,
                promptTextForEstimate = prompt,
                responseTextForEstimate = textOut
            )
            val metadata = response.candidates.firstOrNull()?.groundingMetadata
            freshSources = metadata?.groundingChunks?.mapNotNull { chunk ->
                val title = chunk.web?.title?.takeIf { it.isNotBlank() }
                val uri = chunk.web?.uri?.takeIf { it.isNotBlank() }
                if (title != null && uri != null) GroundingSource(title = title, uri = uri) else null
            }?.distinctBy { it.uri }?.take(6).orEmpty()
            textOut
        }

        val freshText = cascadeResult.getOrElse { err ->
            Log.w(TAG, "Grounded search cascade fallback to direct ESPN + Historical Oddsmaker telemetry: ${err.message}")
            return GroundedSlateIntel(
                situationalSummary = cachedSnippets.distinct().joinToString("\n").take(3500),
                sources = cachedSources.distinctBy { it.uri }.take(6)
            )
        }

        if (localDao != null && freshText.isNotBlank()) {
            val srcJson = LenientJson.encodeToString(freshSources)
            for (ev in querySet) {
                if (ev.state == GameState.PRE) {
                    val lineHash = buildEventMarketLineHash(ev)
                    localDao.upsertGroundingCache(
                        GroundingCacheEntity(
                            eventId = ev.eventId,
                            situationalSummary = freshText,
                            sourcesJson = srcJson,
                            injuriesHash = lineHash,
                            cachedAtMs = nowMs
                        )
                    )
                }
            }
        }

        val combinedText = (cachedSnippets + listOf(freshText))
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("\n")
            .take(3500)
        val combinedSources = (freshSources + cachedSources).distinctBy { it.uri }.take(6)

        return GroundedSlateIntel(
            situationalSummary = combinedText,
            sources = combinedSources
        )
    }

    suspend fun generateZeroBiasCombos(
        candidates: List<LiveGameEvent>,
        groundedIntel: GroundedSlateIntel,
        mode: EngineMode,
        splitConfig: SessionSplitConfig,
        previousCards: List<RecommendedComboCard>,
        driveMode: AiDriveMode = AiDriveMode.FSD_SYNDICATE,
        includeUnpricedModelLeans: Boolean = false
    ): List<RecommendedComboCard> {
        val eligibleEvents = when (mode) {
            EngineMode.LIVE_ONLY -> candidates.filter { it.state == GameState.IN }
            else -> candidates.filter { it.state != GameState.POST }
        }.filter { it.hasAnyLiveBookmakerOdds || includeUnpricedModelLeans }

        if (eligibleEvents.isEmpty()) return emptyList()

        val batchedCandidates = eligibleEvents.take(MAX_BATCHED_CANDIDATES)
        val nowMs = System.currentTimeMillis()
        val hasLiveInPlay = batchedCandidates.any { it.state == GameState.IN }
        val ttlMs = if (hasLiveInPlay) LIVE_COMBO_CACHE_TTL_MS else PREGAME_COMBO_CACHE_TTL_MS
        val slateFingerprint = buildSlateComboFingerprint(
            events = batchedCandidates,
            mode = mode,
            splitConfig = splitConfig,
            driveMode = driveMode,
            includeUnpricedModelLeans = includeUnpricedModelLeans
        )

        if (slateFingerprint == cachedSlateFingerprint &&
            cachedValidatedCards.isNotEmpty() &&
            (nowMs - cachedComboAtMs) < ttlMs
        ) {
            dao?.let { localDao ->
                val meta = localDao.getSyncMetadata("gemini_combo_cache_saved")
                localDao.upsertSyncMetadata(
                    SyncMetadataEntity(
                        syncKey = "gemini_combo_cache_saved",
                        lastSyncedMs = nowMs,
                        apiCallsSavedCount = (meta?.apiCallsSavedCount ?: 0) + 1
                    )
                )
            }
            return cachedValidatedCards
        }

        if (tokenGovernor.isInRateLimitCooldown()) {
            return if (slateFingerprint == cachedSlateFingerprint) cachedValidatedCards else emptyList()
        }

        val eventsById = eligibleEvents.associateBy { it.eventId }
        val targetCardCount = if (mode == EngineMode.APEX_CROSS_SPORT) {
            minOf(splitConfig.cardCount, 2).coerceAtLeast(1)
        } else {
            splitConfig.cardCount
        }

        val serializedSlate = batchedCandidates.joinToString("\n") { ev ->
            buildString {
                append("eventId=\"${ev.eventId}\" | sport=${ev.sport.name} | tier=${ev.sport.priorityTier} | isCollege=${ev.sport.isCollege} ")
                append("| awayTeamFull=\"${ev.awayName}\" homeTeamFull=\"${ev.homeName}\" ")
                append("| state=${ev.state} score=${ev.awayName} ${ev.awayScore}-${ev.homeName} ${ev.homeScore} (${ev.localKickoffLabel.ifBlank { ev.statusDetail }}) ")
                append("| records=${ev.awayRecord} vs ${ev.homeRecord} ")
                if (ev.hasAnyLiveBookmakerOdds) {
                    val spOdds = ev.spreadHomeOdds?.let { RecommendedComboCard.formatAmericanOdds(it) } ?: "-110"
                    val totOdds = ev.overOdds?.let { RecommendedComboCard.formatAmericanOdds(it) } ?: "-110"
                    append("| marketOdds=PRICED bookSpread=${ev.baselineMarginText ?: "N/A"} ($spOdds) bookTotal=${ev.baselineTotalValue ?: "N/A"} ($totOdds) ")
                    if (ev.homeMoneylineOdds != null || ev.awayMoneylineOdds != null) {
                        append("moneyline=${ev.awayName}:${ev.awayMoneylineOdds ?: "N/A"} / ${ev.homeName}:${ev.homeMoneylineOdds ?: "N/A"} ")
                    }
                } else {
                    append("| marketOdds=UNPRICED_BOOKMAKER fairHomeML=${ev.syntheticLine?.fairHomeMoneyline ?: "N/A"} targetEntry=\"${ev.syntheticLine?.playableEntryBadge ?: "Unpriced"}\" ")
                }
                ev.syntheticLine?.let { syn ->
                    append("| model10kSim=[${syn.comparisonBarText}, TopSide=${syn.bestMarketLabel} (${syn.bestTrueHitPct}% Win, ${RecommendedComboCard.formatSignedPct(syn.bestEvPct)} EV)] ")
                }
                if (ev.homeWinPredictorPct != null) append("| espnHomeWinPct=${ev.homeWinPredictorPct}% ")
                if (ev.winProbSwingNote.isNotBlank()) append("| winProbSwing=[${ev.winProbSwingNote}] ")
                if (ev.efficiencySummary.isNotBlank()) append("| boxSplits=[${ev.efficiencySummary}] ")
                if (ev.injuryScratchNotes.isNotEmpty()) append("| scratches=[${ev.injuryScratchNotes.joinToString("; ")}] ")
                if (ev.usageRedistributionNote.isNotBlank()) append("| usageShift=[${ev.usageRedistributionNote}] ")
                if (ev.officialsCrew.isNotEmpty()) append("| refCrew=[${ev.officialsCrew.joinToString(", ")}] ")
                if (ev.weather != null) append("| venueWeather=${ev.weather.summaryBadge} ")
                if (ev.edgeTags.isNotEmpty()) append("| signals=${ev.edgeTags.joinToString(",")}")
            }
        }

        val previousSummary = if (previousCards.isEmpty()) {
            "None (initial load)"
        } else {
            previousCards.joinToString(" || ") { card ->
                "${card.title}: " + card.legs.joinToString(", ") { "${it.eventId}:${it.selectionLabel}" }
            }
        }

        val modeDirective = when (mode) {
            EngineMode.APEX_CROSS_SPORT ->
                "APEX CROSS-SPORT MODE: Build 1-Pick-Per-Sport combo(s). Every leg inside a card MUST come from a DIFFERENT sport league."
            EngineMode.LIVE_ONLY ->
                "LIVE IN-PLAY MODE: Use ONLY live in-progress games (state=IN). Target live pace divergences, red-zone momentum, and cold-shooting bounce-back while avoiding blowout starter benching."
            EngineMode.MIXED_SGC_CROSS ->
                "MIXED SGP + CROSS-GAME MODE: Combine positively correlated Pro Same-Game legs (max 2 legs from same pro game) with high +EV Cross-Game anchors and core lines."
        }

        val isHeavyDriveMode = (driveMode == AiDriveMode.FSD_SYNDICATE || driveMode == AiDriveMode.LUDICROUS)

        // FSD SYNDICATE & LUDICROUS MODES: Single Batched Multi-Persona Syndicate Call via FSD_CASCADE
        if (isHeavyDriveMode) {
            val inlinePbpNotes = syndicatePipeline.buildInlineLivePbpDigest(batchedCandidates)
            val debateRawCards = syndicatePipeline.runThreeAgentArgonDebate(
                serializedSlate = serializedSlate,
                eventsById = eventsById,
                groundedIntel = groundedIntel,
                pbpEyeTestNotes = inlinePbpNotes,
                mode = mode,
                modeDirective = modeDirective,
                targetCardCount = targetCardCount,
                previousSummary = previousSummary,
                driveMode = driveMode
            )

            val validatedSyndicate = ComboValidator.validateAndSanitizeCards(
                rawCards = debateRawCards,
                eventsById = eventsById,
                mode = mode,
                previousCards = previousCards,
                groundingSources = groundedIntel.sources,
                includeUnpricedModelLeans = includeUnpricedModelLeans
            )
            if (validatedSyndicate.isNotEmpty()) {
                cachedSlateFingerprint = slateFingerprint
                cachedComboAtMs = nowMs
                cachedValidatedCards = validatedSyndicate
                return validatedSyndicate
            }
            if (tokenGovernor.isInRateLimitCooldown()) {
                return emptyList()
            }
        }

        // ECO & AUTOPILOT MODES (or non-quota schema fallback): Structured Pass via generateWithQuotaCascade
        val prompt = """
            You are the ZeroBias Wide-Spectrum +EV Sportsbook Engine calibrated to real posted bookmaker American odds.
            CORE RULES (MANDATORY):
            1. FULL READABLE NAMES ONLY: Always write FULL team names (e.g. 'Philadelphia 76ers -3.5', 'St. Bonaventure Bonnies +4.5', 'Green Bay Packers Moneyline') and FULL player names ('Nikola Jokić'). NEVER output raw 2-4 letter abbreviations ('PHI', 'SBU', 'SELA', 'HOU'). Use plain sportsbook English—never write 'EWMA' or 'sigma'.
            2. STRICT BOOKMAKER HONESTY & WIDE-SPECTRUM +EV (-380 TO +450):
               - NEVER invent 'FanDuel -110' on events marked marketOdds=UNPRICED_BOOKMAKER.
               - Block -500+ chalk traps and >+450 lottery shots.
               - Archetype A Anchors (-380 to -175): trueWinProb >= impliedProb + 2.5%
               - Archetype B Core Value (-174 to +179): positive +EV >= +1.5%
               - Archetype C Reasonable Suspicion (+180 to +450): +EV >= +4.0% AND a verified game-script catalystBadge.
            3. LEAGUE PRIORITY & COLLEGE HARD RULE: Prioritize NFL & NBA first, then NHL/NCAAB/NCAAF. When isCollege=true (NCAAB or NCAAF), ONLY output MARGIN_SPREAD, TOTAL_OVER_UNDER, or MATCH_WINNER—strictly NEVER output PRO_PLAYER_BENCHMARK or any player prop.
            4. EXACT EVENT IDs: Every leg MUST use an exact eventId from the candidate slate below.
            5. SESSION PORTFOLIO: Generate $targetCardCount complementary parlay slip(s) of 3 to 4 legs (2 legs ONLY if < 3 games exist).
            6. $modeDirective

            PREVIOUS CARDS SNAPSHOT (for whatChangedBanner diff on live refresh):
            $previousSummary

            GROUNDED BEAT-WRITER & REFEREE INTEL:
            ${groundedIntel.situationalSummary.ifBlank { "Use ESPN live telemetry, posted bookmaker lines, 10,000-simulation fair lines, scratches, and Open-Meteo weather signals below." }}

            CANDIDATE SLATE (Batched Top $MAX_BATCHED_CANDIDATES Edges):
            $serializedSlate
        """.trimIndent()

        val comboCascadeRes = generateWithQuotaCascade(isHeavyDriveMode = isHeavyDriveMode) { model ->
            val generativeModel = getOrCreateStructuredComboModel(model)
            val response = withTimeout(60_000L) {
                generativeModel.generateContent(prompt)
            }
            val outText = response.text?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Gemini returned an empty structured response.")
            tokenGovernor.recordResponseUsage(
                response = response,
                modelName = model,
                operationType = "COMBO_GEN",
                driveMode = driveMode,
                usedSearchGrounding = false,
                promptTextForEstimate = prompt,
                responseTextForEstimate = outText
            )
            outText
        }

        val jsonText = comboCascadeRes.getOrElse { err ->
            Log.w(TAG, "Combo cascade exhausted (${err.message}); keeping local Historical + Conditions Monte Carlo picks.")
            return emptyList()
        }

        val rawCards = parseCardsJson(jsonText, eventsById, groundedIntel.sources)
        val validated = ComboValidator.validateAndSanitizeCards(
            rawCards = rawCards,
            eventsById = eventsById,
            mode = mode,
            previousCards = previousCards,
            groundingSources = groundedIntel.sources,
            includeUnpricedModelLeans = includeUnpricedModelLeans
        )
        if (validated.isNotEmpty()) {
            cachedSlateFingerprint = slateFingerprint
            cachedComboAtMs = nowMs
            cachedValidatedCards = validated
        }
        return validated
    }

    suspend fun snipeCardBenchmarks(
        card: RecommendedComboCard,
        eventsById: Map<String, LiveGameEvent>,
        overrideApiKey: String = "",
        driveMode: AiDriveMode = AiDriveMode.FSD_SYNDICATE,
        manualOverride: Boolean = false
    ): SniperVerificationResult {
        val targetEvents = card.legs.mapNotNull { eventsById[it.eventId] }
        val legContext = card.legs.joinToString("\n") { leg ->
            val ev = eventsById[leg.eventId]
            "- eventId=${leg.eventId} | ${leg.sport.shortBadge} ${leg.matchup} | CurrentPick=${leg.selectionLabel} (${leg.benchmarkLine}) | LiveScore=${ev?.awayScore ?: 0}-${ev?.homeScore ?: 0} ${ev?.statusDetail.orEmpty()}"
        }

        // Step A: Targeted 1-3 Credit Single-Event FanDuel Check via The Odds API v4 (only when Sniping!)
        val snipeBatch = if (FanDuelOddsClient.isConfigured(overrideApiKey)) {
            fanDuelClient.snipeTargetedEvents(
                targetEvents = targetEvents,
                overrideApiKey = overrideApiKey
            )
        } else {
            FanDuelSnipeBatchResult(emptyMap(), null, null)
        }

        val fdDirectContext = snipeBatch.quotesByEspnEventId.entries.joinToString("\n") { (eid, quote) ->
            val ev = eventsById[eid]
            "Direct Odds API v4 FanDuel Quote (eventId=$eid): ${quote.formattedSummary(ev?.homeAbbr ?: quote.homeTeam, ev?.awayAbbr ?: quote.awayTeam)}"
        }

        // If all Gemini buckets are currently cooling down, still succeed if direct Odds API v4 quotes exist;
        // otherwise signal AiQuotaCoolingException so the caller refunds the credit and shows the compact muted pill.
        if (tokenGovernor.isInRateLimitCooldown()) {
            if (snipeBatch.quotesByEspnEventId.isNotEmpty()) {
                return buildDirectOddsApiSniperResult(card, eventsById, snipeBatch)
            }
            throw AiQuotaCoolingException()
        }

        val isHeavyDriveMode = (driveMode == AiDriveMode.FSD_SYNDICATE || driveMode == AiDriveMode.LUDICROUS)
        var searchNotes = fdDirectContext
        var newSources = emptyList<GroundingSource>()

        if (tokenGovernor.canUseSearchGrounding(driveMode, manualOverride)) {
            val searchPrompt = """
                Use Google Search to check the very latest posted FanDuel Sportsbook American odds (spreads, totals, moneylines, -110/-112 juice), late scratch updates, and live pace shifts right now for these exact matchups:
                $legContext
                ${if (fdDirectContext.isNotBlank()) "Direct FanDuel API Feed:\n$fdDirectContext" else ""}
                Report exact FanDuel American odds movement compared to baseline lines and whether the Zero-Bias edge strengthened or shifted.
            """.trimIndent()

            val searchCascadeRes = generateWithQuotaCascade(isHeavyDriveMode = isHeavyDriveMode) { model ->
                val generativeModel = getOrCreateGroundedSearchModel(model)
                val searchResponse = withTimeout(45_000L) {
                    generativeModel.generateContent(searchPrompt)
                }
                val sText = runCatching { searchResponse.text.orEmpty() }.getOrDefault("")
                tokenGovernor.recordResponseUsage(
                    response = searchResponse,
                    modelName = model,
                    operationType = "SNIPER",
                    driveMode = driveMode,
                    usedSearchGrounding = true,
                    promptTextForEstimate = searchPrompt,
                    responseTextForEstimate = sText
                )
                newSources = searchResponse.candidates.firstOrNull()?.groundingMetadata?.groundingChunks
                    ?.mapNotNull { chunk ->
                        val t = chunk.web?.title?.takeIf { it.isNotBlank() }
                        val u = chunk.web?.uri?.takeIf { it.isNotBlank() }
                        if (t != null && u != null) GroundingSource(t, u) else null
                    }?.distinctBy { it.uri }.orEmpty()
                sText
            }

            val sText = searchCascadeRes.getOrElse { err ->
                if (snipeBatch.quotesByEspnEventId.isNotEmpty()) {
                    return buildDirectOddsApiSniperResult(card, eventsById, snipeBatch)
                }
                if (tokenGovernor.isQuotaOrRateLimitError(err) || TokenGovernor.shouldCascadeModelError(err)) {
                    throw AiQuotaCoolingException(err.message ?: "All free-tier model buckets cooling down")
                }
                throw err
            }
            searchNotes = listOf(fdDirectContext, sText)
                .filter { it.isNotBlank() }
                .joinToString("\n")
        }

        // Step B: Structured sniper delta extraction via generateWithQuotaCascade
        val structPrompt = """
            Based on these live FanDuel & grounded findings:
            ${searchNotes.ifBlank { "Confirm posted bookmaker lines against current live game scores." }}

            Produce exact sniper verification updates for each leg in:
            $legContext
        """.trimIndent()

        val structCascadeRes = generateWithQuotaCascade(isHeavyDriveMode = isHeavyDriveMode) { model ->
            val generativeModel = getOrCreateStructuredSniperModel(model)
            val structResponse = withTimeout(40_000L) {
                generativeModel.generateContent(structPrompt)
            }
            val sOut = runCatching { structResponse.text.orEmpty() }.getOrDefault("")
            tokenGovernor.recordResponseUsage(
                response = structResponse,
                modelName = model,
                operationType = "SNIPER",
                driveMode = driveMode,
                usedSearchGrounding = false,
                promptTextForEstimate = structPrompt,
                responseTextForEstimate = sOut
            )
            sOut
        }

        val structText = structCascadeRes.getOrElse { err ->
            if (snipeBatch.quotesByEspnEventId.isNotEmpty()) {
                return buildDirectOddsApiSniperResult(card, eventsById, snipeBatch)
            }
            if (tokenGovernor.isQuotaOrRateLimitError(err) || TokenGovernor.shouldCascadeModelError(err)) {
                throw AiQuotaCoolingException(err.message ?: "All free-tier model buckets cooling down")
            }
            throw err
        }

        val structJson = JSONObject(structText.ifBlank { "{\"updates\":[]}" })
        val updatesArr = structJson.optJSONArray("updates") ?: JSONArray()
        val updatesByEvent = mutableMapOf<String, Triple<String, String, Double>>()
        for (i in 0 until updatesArr.length()) {
            val u = updatesArr.optJSONObject(i) ?: continue
            val eid = u.optString("eventId")
            val vLine = u.optString("verifiedLine")
            val dBadge = u.optString("deltaBadge")
            val pct = u.optDouble("updatedHitPct", 58.0)
            if (eid.isNotBlank()) {
                updatesByEvent[eid] = Triple(vLine, dBadge, pct)
            }
        }

        val updatedLegs = card.legs.map { leg ->
            val directQuote = snipeBatch.quotesByEspnEventId[leg.eventId]
            val ev = eventsById[leg.eventId]
            val directLineLabel = if (directQuote != null && ev != null) {
                directQuote.formattedSummary(ev.homeName, ev.awayName)
            } else null
            val upd = updatesByEvent[leg.eventId]
            if (upd != null) {
                leg.copy(
                    benchmarkLine = directLineLabel ?: upd.first.ifBlank { leg.benchmarkLine },
                    hasBookmakerOdds = directLineLabel != null || leg.hasBookmakerOdds,
                    isSniperVerified = true,
                    sniperDeltaBadge = upd.second.ifBlank { "Live FanDuel Odds Sniped" },
                    estimatedLegHitPct = upd.third.coerceIn(22.0, 82.0)
                )
            } else {
                leg.copy(
                    benchmarkLine = directLineLabel ?: leg.benchmarkLine,
                    hasBookmakerOdds = directLineLabel != null || leg.hasBookmakerOdds,
                    isSniperVerified = true,
                    sniperDeltaBadge = if (directLineLabel != null) "Direct FanDuel API Quote Verified" else "Live Line Checked"
                )
            }
        }

        val mergedSources = (newSources + card.groundingSources).distinctBy { it.uri }.take(6)
        val updatedCard = card.copy(
            legs = updatedLegs,
            groundingSources = mergedSources,
            isSniping = false
        )
        return SniperVerificationResult(
            updatedCard = updatedCard,
            mergedSources = mergedSources,
            xRequestsRemaining = snipeBatch.xRequestsRemaining,
            xRequestsLastCost = snipeBatch.xRequestsLastCost,
            xRequestsUsed = snipeBatch.xRequestsUsed
        )
    }

    /**
     * Tier-3 Grounded Flash JSON Resolver:
     * Invoked strictly when Tier 1 (ESPN) and Tier 2 (Odds API `/scores`) could not resolve granular
     * set/game/prop totals (e.g., WTA 125 Challenger match games or missing boxscore stat > 4h past start).
     * Batches all unresolved items into one grounded `gemini-3.8-flash` search + structured JSON pass.
     */
    suspend fun resolveUnsettledMatchesGroundedJson(
        queries: List<UnsettledMatchQuery>,
        driveMode: AiDriveMode = AiDriveMode.AUTOPILOT
    ): List<GroundedMatchResolution> {
        if (queries.isEmpty() || tokenGovernor.isInRateLimitCooldown()) return emptyList()
        val batch = queries.take(8)
        val queryLines = batch.joinToString("\n") { q ->
            "- legHash=\"${q.legHash}\" | eventId=\"${q.eventId}\" | [${q.sportBadge}] ${q.awayTeamFull} vs ${q.homeTeamFull} | date=${q.commenceTimeIso} | market=${q.marketGroup} | pick=\"${q.selectionLabel}\" | participant=\"${q.participantName}\""
        }

        val searchPrompt = """
            Use Google Search to look up the official final scores, set-by-set game counts (for Tennis), walkover/retirement status, and player boxscore stats for these completed sports events:
            $queryLines
            Report ONLY verified official results. If an event has not finished or cannot be verified with certainty, state NOT_COMPLETED.
        """.trimIndent()

        val groundedFacts = generateWithQuotaCascade(isHeavyDriveMode = false) { model ->
            val gm = getOrCreateGroundedSearchModel(model)
            val resp = withTimeout(45_000L) { gm.generateContent(searchPrompt) }
            val txt = runCatching { resp.text.orEmpty() }.getOrDefault("")
            tokenGovernor.recordResponseUsage(
                response = resp,
                modelName = model,
                operationType = "TIER3_SETTLE_SEARCH",
                driveMode = driveMode,
                usedSearchGrounding = true,
                promptTextForEstimate = searchPrompt,
                responseTextForEstimate = txt
            )
            txt
        }.getOrElse { err ->
            Log.w(TAG, "Tier-3 grounded score search skipped: ${err.message}")
            return emptyList()
        }

        if (groundedFacts.isBlank()) return emptyList()

        val structPrompt = """
            Convert these verified official match & boxscore results into structured settlement records.
            Set isCompleted=true ONLY when the official final score or walkover/retirement is confirmed.
            For Tennis matches, set homeScore = total games won by homeTeamFull across all sets, awayScore = total games won by awayTeamFull across all sets, and totalGamesOrPoints = homeScore + awayScore (unless walkover/retirement, in which case set isWalkoverOrVoid=true).

            VERIFIED GROUNDED FACTS:
            $groundedFacts

            QUERIES TO RESOLVE:
            $queryLines
        """.trimIndent()

        val jsonText = generateWithQuotaCascade(isHeavyDriveMode = false) { model ->
            val sm = getOrCreateStructuredSettlementModel(model)
            val resp = withTimeout(35_000L) { sm.generateContent(structPrompt) }
            val txt = resp.text?.takeIf { it.isNotBlank() } ?: "{\"results\":[]}"
            tokenGovernor.recordResponseUsage(
                response = resp,
                modelName = model,
                operationType = "TIER3_SETTLE_JSON",
                driveMode = driveMode,
                usedSearchGrounding = false,
                promptTextForEstimate = structPrompt,
                responseTextForEstimate = txt
            )
            txt
        }.getOrElse { return emptyList() }

        return runCatching {
            val arr = JSONObject(jsonText).optJSONArray("results") ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val legHash = obj.optString("legHash")
                    val eid = obj.optString("eventId")
                    if (legHash.isBlank()) continue
                    val pStat = obj.optDouble("playerStatValue", -1.0)
                    add(
                        GroundedMatchResolution(
                            legHash = legHash,
                            eventId = eid,
                            isCompleted = obj.optBoolean("isCompleted", false),
                            isWalkoverOrVoid = obj.optBoolean("isWalkoverOrVoid", false),
                            homeScore = obj.optDouble("homeScore").takeIf { !it.isNaN() },
                            awayScore = obj.optDouble("awayScore").takeIf { !it.isNaN() },
                            totalGamesOrPoints = obj.optDouble("totalGamesOrPoints").takeIf { !it.isNaN() && it > 0.0 },
                            playerStatValue = pStat.takeIf { it >= 0.0 },
                            summaryNote = obj.optString("summaryNote", "Grounded Flash Verified")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun buildDirectOddsApiSniperResult(
        card: RecommendedComboCard,
        eventsById: Map<String, LiveGameEvent>,
        snipeBatch: FanDuelSnipeBatchResult
    ): SniperVerificationResult {
        val updatedLegs = card.legs.map { leg ->
            val directQuote = snipeBatch.quotesByEspnEventId[leg.eventId]
            val ev = eventsById[leg.eventId]
            if (directQuote != null && ev != null) {
                leg.copy(
                    benchmarkLine = directQuote.formattedSummary(ev.homeName, ev.awayName),
                    hasBookmakerOdds = true,
                    isSniperVerified = true,
                    sniperDeltaBadge = "Direct 10-Book v4 API Quote Verified"
                )
            } else {
                leg
            }
        }
        return SniperVerificationResult(
            updatedCard = card.copy(legs = updatedLegs, isSniping = false),
            mergedSources = card.groundingSources,
            xRequestsRemaining = snipeBatch.xRequestsRemaining,
            xRequestsLastCost = snipeBatch.xRequestsLastCost,
            xRequestsUsed = snipeBatch.xRequestsUsed
        )
    }

    private fun buildEventMarketLineHash(ev: LiveGameEvent): String {
        val raw = listOf(
            ev.injuryScratchNotes.sorted().joinToString("|"),
            ev.baselineMarginValue?.toString() ?: "no_sp",
            ev.baselineTotalValue?.toString() ?: "no_tot",
            ev.homeMoneylineOdds?.toString() ?: "no_hml",
            ev.awayMoneylineOdds?.toString() ?: "no_aml"
        ).joinToString("::")
        return raw.hashCode().toString()
    }

    private fun buildSlateComboFingerprint(
        events: List<LiveGameEvent>,
        mode: EngineMode,
        splitConfig: SessionSplitConfig,
        driveMode: AiDriveMode,
        includeUnpricedModelLeans: Boolean
    ): String {
        val eventPart = events.joinToString("|") { ev ->
            "${ev.eventId}:${ev.state}:${ev.awayScore}-${ev.homeScore}:" +
                "${ev.baselineMarginValue}:${ev.baselineTotalValue}:${ev.homeMoneylineOdds}:${ev.injuryScratchNotes.size}"
        }
        return "${mode.name}_${splitConfig.name}_${driveMode.name}_${includeUnpricedModelLeans}_$eventPart"
    }

    private fun parseCardsJson(
        jsonString: String,
        eventsById: Map<String, LiveGameEvent>,
        sources: List<GroundingSource>
    ): List<RecommendedComboCard> {
        val root = JSONObject(jsonString)
        val cardsArray = root.optJSONArray("cards") ?: return emptyList()
        val cards = mutableListOf<RecommendedComboCard>()

        for (i in 0 until cardsArray.length()) {
            val cObj = cardsArray.optJSONObject(i) ?: continue
            val legsArr = cObj.optJSONArray("legs") ?: continue
            val legs = mutableListOf<ComboLeg>()

            for (j in 0 until legsArr.length()) {
                val lObj = legsArr.optJSONObject(j) ?: continue
                val eid = lObj.optString("eventId").trim()
                val liveEv = eventsById[eid] ?: continue
                val catStr = lObj.optString("marketCategory", "MARGIN_SPREAD")
                val category = MarketCategory.entries.firstOrNull { it.name == catStr }
                    ?: MarketCategory.MARGIN_SPREAD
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

                legs.add(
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
                        zeroBiasRationale = lObj.optString("zeroBiasRationale", "Historical form & conditions edge"),
                        isSniperVerified = false,
                        sniperDeltaBadge = null,
                        liveStateFactor = lObj.optString("liveStateFactor", liveEv.statusDetail),
                        historicalEfficiencyFactor = lObj.optString("historicalEfficiencyFactor", liveEv.efficiencySummary.ifBlank { "Historical efficiency & ranking edge" }),
                        externalWeatherRestFactor = lObj.optString(
                            "externalWeatherRestFactor",
                            liveEv.syntheticLine?.conditionsAdjustmentNote ?: liveEv.weather?.summaryBadge ?: if (liveEv.isIndoor) "Indoor Arena" else liveEv.venueCity
                        ),
                        correlationNote = lObj.optString("correlationNote").takeIf { it.isNotBlank() },
                        syntheticComparisonText = liveEv.syntheticLine?.comparisonBarText,
                        trapRiskScore = liveEv.syntheticLine?.dynamicTrapRiskScore,
                        hasBookmakerOdds = hasBook,
                        targetEntryBadge = liveEv.syntheticLine?.playableEntryBadge
                    )
                )
            }

            cards.add(
                RecommendedComboCard(
                    cardId = "card_${i + 1}_${System.currentTimeMillis()}",
                    title = cObj.optString("title", "Core Parlay #${i + 1}"),
                    strategyTag = cObj.optString("strategyTag", "WIDE-SPECTRUM CORE"),
                    legs = legs,
                    combinedMultiplier = 6.96,
                    coinFlipBaselinePct = 12.5,
                    modelProjectedHitPct = 22.8,
                    edgeDeltaPct = 10.3,
                    correlationSummary = "",
                    whatChangedBanner = cObj.optString("whatChangedBanner").takeIf { it.isNotBlank() },
                    groundingSources = sources
                )
            )
        }
        return cards
    }
}
