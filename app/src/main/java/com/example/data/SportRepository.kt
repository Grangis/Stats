package com.example.data

import android.content.Context
import android.util.Log
import com.example.data.local.HistoricalGameEntity
import com.example.data.local.SyncMetadataEntity
import com.example.data.local.ZeroBiasDao
import com.example.model.GameState
import com.example.model.LiveGameEvent
import com.example.model.SportLeague
import com.example.model.StadiumWeather
import com.example.util.LocalTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt

import com.example.domain.CopulaAndKellyEngine
import com.example.domain.SharpConsensusEngine
import java.time.Instant

data class SlateFetchResult(
    val events: List<LiveGameEvent>,
    val syncedTimestampMs: Long,
    val activeFeedCount: Int,
    val errorNotes: List<String>,
    val isOffHoursLookaheadMode: Boolean = false,
    val xRequestsRemaining: Int? = null,
    val xRequestsUsed: Int? = null,
    val xRequestsLastCost: Int? = null
)

interface SportRepository {
    suspend fun fetchMultiSportSlate(
        leagues: Set<SportLeague>,
        forceRefresh: Boolean = false,
        collegeDateYmd: String? = null,
        includeCollegeWhenUnfiltered: Boolean = true,
        includeAthleteGamelogUsage: Boolean = false,
        oddsApiKeyOverride: String = ""
    ): SlateFetchResult
}

private data class CachedLeagueSlate(
    val events: List<LiveGameEvent>,
    val fetchedAtMs: Long,
    val hasLiveGames: Boolean,
    val dateKey: String
)

class EspnSportRepository(
    context: Context? = null,
    private val dao: ZeroBiasDao? = null,
    private val httpClient: OkHttpClient = if (context != null) {
        HttpCacheFactory.getClient(context)
    } else {
        OkHttpClient.Builder().build()
    },
    private val fanDuelClient: FanDuelOddsClient = FanDuelOddsClient(context, httpClient)
) : SportRepository {

    companion object {
        private const val TAG = "EspnSportRepo"
        private const val LIVE_TTL_MS = 20_000L       // 20s TTL for live slates
        private const val PREGAME_TTL_MS = 300_000L   // 5m TTL for pre-game slates
    }

    private val cacheMutex = Mutex()
    private val slateCache = mutableMapOf<SportLeague, CachedLeagueSlate>()
    private val weatherCache = mutableMapOf<String, Pair<Long, StadiumWeather>>()
    private val geocodedCityCache = mutableMapOf<String, GeoPoint?>()

    override suspend fun fetchMultiSportSlate(
        leagues: Set<SportLeague>,
        forceRefresh: Boolean,
        collegeDateYmd: String?,
        includeCollegeWhenUnfiltered: Boolean,
        includeAthleteGamelogUsage: Boolean,
        oddsApiKeyOverride: String
    ): SlateFetchResult = withContext(Dispatchers.IO) {
        val errorNotes = mutableListOf<String>()
        var successfulFeeds = 0
        val effectiveLeagues = if (includeCollegeWhenUnfiltered) {
            leagues
        } else {
            leagues.filterNot { it.isCollege }.toSet().ifEmpty { leagues }
        }

        val leagueResults = coroutineScope {
            effectiveLeagues.map { league ->
                async {
                    try {
                        val events = fetchSingleLeague(league, forceRefresh, collegeDateYmd)
                        successfulFeeds++
                        events
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed fetching ${league.displayName}", e)
                        synchronized(errorNotes) {
                            errorNotes.add("${league.shortBadge}: ${e.localizedMessage ?: "Feed unavailable"}")
                        }
                        emptyList()
                    }
                }
            }.awaitAll()
        }

        val mergedFromNetwork = leagueResults.flatten()
        val mergedRaw = if (mergedFromNetwork.isNotEmpty()) {
            mergedFromNetwork
        } else {
            rehydrateOfflineSlateFromRoom(effectiveLeagues)
        }

        // Sort priority: Live IN_PROGRESS first, then Tier 1 (NFL & NBA) pinned above Tier 2/3, then kickoff time
        val prioritized = mergedRaw.sortedWith(
            compareBy<LiveGameEvent> {
                when (it.state) {
                    GameState.IN -> 0
                    GameState.PRE -> 1
                    GameState.POST -> 2
                }
            }.thenBy { it.sport.priorityTier }
                .thenBy { it.startTimeIso }
        )

        // Enrich top candidate live & upcoming games concurrently with ESPN /summary box score + Open-Meteo weather.
        // Reserve dedicated slots for Tier-1 (NFL & NBA) and Tier-2 (NCAAB, NCAAF, NHL) so live Tennis matches never starve Pro/College slates!
        val activeCandidates = prioritized.filter { it.state != GameState.POST }
        val idsForSummary = if (successfulFeeds > 0) {
            val tier1Ids = activeCandidates.filter { it.sport.priorityTier == 1 }.take(10).map { it.eventId }
            val tier2Ids = activeCandidates.filter { it.sport.priorityTier == 2 }.take(6).map { it.eventId }
            val tier3Ids = activeCandidates.filter { it.sport.priorityTier >= 3 }.take(4).map { it.eventId }
            (tier1Ids + tier2Ids + tier3Ids).toSet()
        } else {
            emptySet()
        }

        val enrichedEvents = coroutineScope {
            prioritized.mapIndexed { index, event ->
                async {
                    val profileCode = "G${String.format(Locale.US, "%02d", index + 1)}"
                    var updated = event.copy(anonymousProfileCode = profileCode)

                    // 1. Outdoor weather check via Open-Meteo (never invent fallback GPS coordinates)
                    if (updated.isIndoor) {
                        updated = updated.copy(
                            weather = StadiumWeather(isIndoor = true, summaryBadge = "Indoor Arena")
                        )
                    } else if (successfulFeeds > 0 && updated.state != GameState.POST) {
                        val weather = fetchVenueWeatherIfOutdoor(updated)
                        if (weather != null) {
                            updated = updated.copy(weather = weather)
                        }
                    } else if (updated.weather == null) {
                        updated = updated.copy(
                            weather = StadiumWeather(
                                isIndoor = false,
                                summaryBadge = updated.venueCity.ifBlank { "Outdoor Venue" }
                            )
                        )
                    }

                    // 2. Detailed ESPN /summary fetch for live/top upcoming candidate games
                    if (updated.eventId in idsForSummary) {
                        updated = enrichFromEspnSummary(updated, includeAthleteGamelogUsage)
                    }

                    // 3. Compute Zero-Bias objective edge tags & High-Alert Sniper flags
                    computeObjectiveSignals(updated)
                }
            }.awaitAll()
        }

        // V7 10-Book Sharp + Colorado Retail Hydration (respecting 45m / 15m / 5m / 90s kickoff-proximity TTLs)
        val nowFetchMs = System.currentTimeMillis()
        val oddsBatch = if (FanDuelOddsClient.isConfigured(oddsApiKeyOverride)) {
            fanDuelClient.fetchSlateMultiBookQuotes(
                events = enrichedEvents,
                overrideApiKey = oddsApiKeyOverride
            )
        } else {
            FanDuelSnipeBatchResult(emptyMap(), null, null, null)
        }

        val finalEvents = enrichedEvents.map { ev ->
            val multiQuote = oddsBatch.quotesByEspnEventId[ev.eventId]
            val multiObj = multiQuote?.multiBookQuotes
            val fetchedAtMs = multiObj?.fetchedAtEpochMs ?: 0L
            val hasFreshLiveOdds = fetchedAtMs > 0L &&
                (nowFetchMs - fetchedAtMs) <= SharpConsensusEngine.LIVE_ODDS_FRESHNESS_MAX_AGE_MS

            // V7 Hard Gate #3: Live Stale-Line Lockout — when ESPN marks GameState.IN, lock out
            // cached pre-game spreads/totals unless live odds were fetched within <= 90 seconds!
            val lockLivePreGame = ev.state == GameState.IN && !hasFreshLiveOdds

            val mergedMarginVal = (multiQuote?.homeSpreadPoint ?: ev.baselineMarginValue)
                ?.takeIf { CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(it) }
            val mergedTotalVal = (multiQuote?.totalPoint ?: ev.baselineTotalValue)
                ?.takeIf { CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(it) }
            val mergedHomeMl = multiQuote?.homeMoneyline ?: ev.homeMoneylineOdds
            val mergedAwayMl = multiQuote?.awayMoneyline ?: ev.awayMoneylineOdds
            val mergedSpHomeOdds = multiQuote?.homeSpreadPrice ?: ev.spreadHomeOdds
            val mergedSpAwayOdds = multiQuote?.awaySpreadPrice ?: ev.spreadAwayOdds
            val mergedOverOdds = multiQuote?.overPrice ?: ev.overOdds
            val mergedUnderOdds = multiQuote?.underPrice ?: ev.underOdds
            val mergedMarginText = if (multiQuote?.homeSpreadPoint != null) {
                val pt = multiQuote.homeSpreadPoint
                if (abs(pt) < 1e-6) "${ev.homeName} Pick'em"
                else if (pt < 0.0) "${ev.homeName} $pt"
                else "${ev.awayName} ${-pt}"
            } else {
                ev.baselineMarginText
            }

            val updatedTags = if (lockLivePreGame) {
                (listOf("LIVE — PRE-GAME ODDS LOCKED") + ev.edgeTags).distinct().take(5)
            } else {
                ev.edgeTags
            }

            ev.copy(
                baselineMarginText = mergedMarginText,
                baselineMarginValue = mergedMarginVal,
                baselineTotalValue = mergedTotalVal,
                homeMoneylineOdds = mergedHomeMl,
                awayMoneylineOdds = mergedAwayMl,
                spreadHomeOdds = mergedSpHomeOdds,
                spreadAwayOdds = mergedSpAwayOdds,
                overOdds = mergedOverOdds,
                underOdds = mergedUnderOdds,
                hasLiveBookmakerSpread = !lockLivePreGame && mergedMarginVal != null,
                hasLiveBookmakerTotal = !lockLivePreGame && mergedTotalVal != null,
                hasLiveBookmakerMoneyline = !lockLivePreGame && (mergedHomeMl != null || mergedAwayMl != null),
                oddsSportKey = multiObj?.sportKey ?: ev.sport.defaultOddsSportKey,
                oddsApiEventId = multiObj?.oddsEventId.orEmpty(),
                oddsFetchedAtEpochMs = fetchedAtMs,
                isLivePreGameOddsLocked = lockLivePreGame,
                multiBookQuotes = multiObj,
                edgeTags = updatedTags
            )
        }

        val hasAnyLive = finalEvents.any { it.state == GameState.IN }

        SlateFetchResult(
            events = finalEvents,
            syncedTimestampMs = System.currentTimeMillis(),
            activeFeedCount = successfulFeeds,
            errorNotes = errorNotes,
            isOffHoursLookaheadMode = !hasAnyLive,
            xRequestsRemaining = oddsBatch.xRequestsRemaining,
            xRequestsUsed = oddsBatch.xRequestsUsed,
            xRequestsLastCost = oddsBatch.xRequestsLastCost
        )
    }

    /**
     * Strict Zero-Mock Offline Rehydration:
     * Reconstructs upcoming pre-game events and recent completed finals strictly from real ESPN
     * rows previously persisted in Room (`prediction_snapshots` + `historical_games`).
     * Returns emptyList() if Room has no previously synced records.
     */
    private suspend fun rehydrateOfflineSlateFromRoom(leagues: Set<SportLeague>): List<LiveGameEvent> {
        val localDao = dao ?: return emptyList()
        val nowMs = System.currentTimeMillis()
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val detailFmt = SimpleDateFormat("EEE h:mm a", Locale.US)

        val upcomingSnaps = localDao.getUpcomingPendingSnapshots(nowMs, limit = 30)
            .filter { snap -> leagues.any { it.name == snap.sport } }

        val upcomingEvents = upcomingSnaps.mapNotNull { snap ->
            val league = SportLeague.entries.firstOrNull { it.name == snap.sport } ?: return@mapNotNull null
            val homeProfile = localDao.getTeamProfile("${snap.sport}_${snap.homeAbbr}")
            val awayProfile = localDao.getTeamProfile("${snap.sport}_${snap.awayAbbr}")
            val awayFull = awayProfile?.teamName?.takeIf { it.isNotBlank() } ?: snap.awayAbbr
            val homeFull = homeProfile?.teamName?.takeIf { it.isNotBlank() } ?: snap.homeAbbr
            val spread = snap.marketSpreadAtLock ?: snap.syntheticSpread
            val total = snap.marketTotalAtLock ?: snap.syntheticTotal
            val spreadSign = if (spread > 0f) "+$spread" else "$spread"
            val localKick = LocalTimeFormatter.formatEpochLocal(snap.gameStartEpochMs, nowMs)

            val hasLockedSpread = snap.marketSpreadAtLock != null
            val hasLockedTotal = snap.marketTotalAtLock != null

            LiveGameEvent(
                eventId = snap.eventId,
                anonymousProfileCode = "G00",
                sport = league,
                awayName = awayFull,
                awayAbbr = snap.awayAbbr,
                awayScore = 0,
                awayRecord = "",
                homeName = homeFull,
                homeAbbr = snap.homeAbbr,
                homeScore = 0,
                homeRecord = "",
                state = GameState.PRE,
                period = 0,
                displayClock = "",
                statusDetail = "$localKick (Cached)",
                startTimeIso = isoFmt.format(java.util.Date(snap.gameStartEpochMs)),
                localKickoffLabel = localKick,
                scoreDiff = 0,
                baselineMarginText = if (hasLockedSpread) "$homeFull $spreadSign" else null,
                baselineMarginValue = snap.marketSpreadAtLock?.toDouble(),
                baselineTotalValue = snap.marketTotalAtLock?.toDouble(),
                spreadHomeOdds = if (hasLockedSpread) -110 else null,
                spreadAwayOdds = if (hasLockedSpread) -110 else null,
                overOdds = if (hasLockedTotal) -110 else null,
                underOdds = if (hasLockedTotal) -110 else null,
                hasLiveBookmakerSpread = hasLockedSpread,
                hasLiveBookmakerTotal = hasLockedTotal,
                homeWinPredictorPct = (snap.simHomeWinProb * 100f).toDouble(),
                venueName = "Cached Lookahead Slate",
                venueCity = "",
                isIndoor = !league.defaultOutdoor,
                weather = StadiumWeather(
                    isIndoor = !league.defaultOutdoor,
                    summaryBadge = if (!league.defaultOutdoor) "Indoor Arena" else "Outdoor Venue"
                ),
                edgeTags = listOf("OFFLINE CACHE")
            )
        }

        val recentFinals = localDao.getFinalProGamesSince(nowMs - 48L * 3600_000L)
            .filter { g -> leagues.any { it.name == g.sport } }
            .take(12)
            .mapNotNull { g ->
                val league = SportLeague.entries.firstOrNull { it.name == g.sport } ?: return@mapNotNull null
                val homeProfile = localDao.getTeamProfile("${g.sport}_${g.homeAbbr}")
                val awayProfile = localDao.getTeamProfile("${g.sport}_${g.awayAbbr}")
                LiveGameEvent(
                    eventId = g.eventId,
                    anonymousProfileCode = "G00",
                    sport = league,
                    awayName = awayProfile?.teamName?.takeIf { it.isNotBlank() } ?: g.awayAbbr,
                    awayAbbr = g.awayAbbr,
                    awayScore = g.awayPts,
                    awayRecord = "",
                    homeName = homeProfile?.teamName?.takeIf { it.isNotBlank() } ?: g.homeAbbr,
                    homeAbbr = g.homeAbbr,
                    homeScore = g.homePts,
                    homeRecord = "",
                    state = GameState.POST,
                    period = 4,
                    displayClock = "0:00",
                    statusDetail = "Final",
                    startTimeIso = g.gameDateYmd,
                    scoreDiff = g.homePts - g.awayPts,
                    baselineMarginValue = g.closingSpread?.toDouble(),
                    baselineTotalValue = g.closingTotal?.toDouble(),
                    venueName = "Cached Final",
                    venueCity = "",
                    isIndoor = g.isIndoor
                )
            }

        return upcomingEvents + recentFinals
    }

    private suspend fun fetchSingleLeague(
        league: SportLeague,
        forceRefresh: Boolean,
        collegeDateYmd: String?
    ): List<LiveGameEvent> {
        val now = System.currentTimeMillis()
        val todayEasternYmd = buildSingleDateParam(daysOffset = 0)
        val hasExplicitCollegeOffset = league.isCollege &&
            !collegeDateYmd.isNullOrBlank() &&
            collegeDateYmd != todayEasternYmd
        val dateKey = if (hasExplicitCollegeOffset) "college_$collegeDateYmd" else "default_lookahead"

        if (!forceRefresh) {
            cacheMutex.withLock {
                val cached = slateCache[league]
                if (cached != null && cached.dateKey == dateKey && cached.events.isNotEmpty()) {
                    val ttl = if (cached.hasLiveGames) LIVE_TTL_MS else PREGAME_TTL_MS
                    if (now - cached.fetchedAtMs < ttl) {
                        incrementCallsSaved()
                        return cached.events
                    }
                }
            }
        }

        val parsed: List<LiveGameEvent> = when {
            hasExplicitCollegeOffset -> {
                val specificRaw = executeGet(league.scoreboardUrl(collegeDateYmd))
                val specificEvents = specificRaw?.let { parseScoreboardEvents(JSONObject(it), league) }.orEmpty()
                if (specificEvents.isNotEmpty()) {
                    specificEvents
                } else {
                    val fallbackRaw = executeGet(league.scoreboardUrl(null))
                    fallbackRaw?.let { parseScoreboardEvents(JSONObject(it), league) }.orEmpty()
                }
            }

            league == SportLeague.NBA || league == SportLeague.NHL -> {
                // Always fetch canonical default /scoreboard (guaranteed active today slate) FIRST,
                // then merge -1d (recent finals for Buy-Low) and +1d / +2d lookahead anchored to ESPN's own calendar day.
                val defaultRaw = executeGet(league.scoreboardUrl(null))
                val defaultRoot = defaultRaw?.let { JSONObject(it) }
                val defaultEvents = defaultRoot?.let { parseScoreboardEvents(it, league) }.orEmpty()
                val anchorYmd = extractEspnServerYmd(defaultRoot) ?: todayEasternYmd
                val extraOffsets = if (league == SportLeague.NBA) listOf(-1, 1, 2) else listOf(-1, 1)
                val extraLists = coroutineScope {
                    extraOffsets.map { delta ->
                        async {
                            val ymd = offsetYmd(anchorYmd, delta)
                            try {
                                executeGet(league.scoreboardUrl(ymd))
                                    ?.let { parseScoreboardEvents(JSONObject(it), league) }
                                    .orEmpty()
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                    }.awaitAll()
                }
                mergeEventsById(defaultEvents + extraLists.flatten())
            }

            league == SportLeague.NFL -> {
                // ESPN /football/nfl/scoreboard (no dates param) returns the entire active NFL week (~14-16 games across Thu/Fri/Sun/Mon)!
                val defaultRaw = executeGet(league.scoreboardUrl(null))
                val defaultRoot = defaultRaw?.let { JSONObject(it) }
                val defaultEvents = defaultRoot?.let { parseScoreboardEvents(it, league) }.orEmpty()
                if (defaultEvents.count { it.state != GameState.POST } >= 2) {
                    defaultEvents
                } else {
                    val rangeRaw = try {
                        executeGet(league.scoreboardUrl(buildDateRangeParam(daysBack = 2, daysAhead = 6)))
                    } catch (_: Exception) {
                        null
                    }
                    val rangeEvents = rangeRaw?.let { parseScoreboardEvents(JSONObject(it), league) }.orEmpty()
                    mergeEventsById(defaultEvents + rangeEvents)
                }
            }

            league == SportLeague.NCAAB -> {
                // Default /scoreboard?groups=50&limit=500 returns today's full D1 slate; also check +1d if today is light
                val defaultRaw = executeGet(league.scoreboardUrl(null))
                val defaultRoot = defaultRaw?.let { JSONObject(it) }
                val defaultEvents = defaultRoot?.let { parseScoreboardEvents(it, league) }.orEmpty()
                if (defaultEvents.count { it.state != GameState.POST } >= 4) {
                    defaultEvents
                } else {
                    val anchorYmd = extractEspnServerYmd(defaultRoot) ?: todayEasternYmd
                    val nextDayRaw = try {
                        executeGet(league.scoreboardUrl(offsetYmd(anchorYmd, 1)))
                    } catch (_: Exception) {
                        null
                    }
                    val nextEvents = nextDayRaw?.let { parseScoreboardEvents(JSONObject(it), league) }.orEmpty()
                    mergeEventsById(defaultEvents + nextEvents)
                }
            }

            else -> {
                // NCAAF (default returns full active CFB week including Saturday!), MLB, ATP, WTA
                val rawJson = executeGet(league.scoreboardUrl(null)) ?: return emptyList()
                parseScoreboardEvents(JSONObject(rawJson), league)
            }
        }

        // Immutable Final Game Rule: persist any newly completed STATUS_FINAL games to Room once and forever
        persistImmutableFinals(parsed, league)

        cacheMutex.withLock {
            slateCache[league] = CachedLeagueSlate(
                events = parsed,
                fetchedAtMs = now,
                hasLiveGames = parsed.any { it.state == GameState.IN },
                dateKey = dateKey
            )
        }
        return parsed
    }

    private fun extractEspnServerYmd(root: JSONObject?): String? {
        if (root == null) return null
        val dayStr = root.optJSONObject("day")?.optString("date", "").orEmpty()
        if (dayStr.length >= 10) {
            val digits = dayStr.take(10).replace("-", "")
            if (digits.length == 8 && digits.all { it.isDigit() }) return digits
        }
        val firstEvDate = root.optJSONArray("events")?.optJSONObject(0)?.optString("date", "").orEmpty()
        if (firstEvDate.length >= 10) {
            val digits = firstEvDate.take(10).replace("-", "")
            if (digits.length == 8 && digits.all { it.isDigit() }) return digits
        }
        return null
    }

    private fun offsetYmd(baseYmd: String, daysDelta: Int): String {
        if (daysDelta == 0 || baseYmd.length != 8) return baseYmd
        return try {
            val sdf = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("America/New_York")
            }
            val parsedDate = sdf.parse(baseYmd) ?: return buildSingleDateParam(daysDelta)
            val cal = Calendar.getInstance(TimeZone.getTimeZone("America/New_York")).apply {
                time = parsedDate
                add(Calendar.DAY_OF_YEAR, daysDelta)
            }
            sdf.format(cal.time)
        } catch (_: Exception) {
            buildSingleDateParam(daysDelta)
        }
    }

    private fun mergeEventsById(events: List<LiveGameEvent>): List<LiveGameEvent> {
        val byId = LinkedHashMap<String, LiveGameEvent>()
        for (ev in events) {
            val existing = byId[ev.eventId]
            if (existing == null || (!existing.hasAnyLiveBookmakerOdds && ev.hasAnyLiveBookmakerOdds) ||
                (existing.state == GameState.PRE && ev.state != GameState.PRE)
            ) {
                byId[ev.eventId] = ev
            }
        }
        return byId.values.toList()
    }

    private suspend fun persistImmutableFinals(events: List<LiveGameEvent>, league: SportLeague) {
        val localDao = dao ?: return
        val finals = events.filter { it.state == GameState.POST }.map { ev ->
            val ymd = ev.startTimeIso.take(10).replace("-", "").ifBlank { buildSingleDateParam(0) }
            HistoricalGameEntity(
                eventId = ev.eventId,
                sport = league.name,
                seasonYear = ymd.take(4).toIntOrNull() ?: 2026,
                gameDateYmd = ymd,
                homeAbbr = ev.homeAbbr.uppercase(Locale.US),
                awayAbbr = ev.awayAbbr.uppercase(Locale.US),
                homePts = ev.homeScore,
                awayPts = ev.awayScore,
                closingSpread = ev.baselineMarginValue?.toFloat(),
                closingTotal = ev.baselineTotalValue?.toFloat(),
                isIndoor = ev.isIndoor,
                isFinal = true
            )
        }
        if (finals.isNotEmpty()) {
            localDao.insertFinalGamesIgnoreExisting(finals)
        }
    }

    private suspend fun incrementCallsSaved() {
        val localDao = dao ?: return
        val meta = localDao.getSyncMetadata("scoreboard_cache_hits")
        localDao.upsertSyncMetadata(
            SyncMetadataEntity(
                syncKey = "scoreboard_cache_hits",
                lastSyncedMs = System.currentTimeMillis(),
                apiCallsSavedCount = (meta?.apiCallsSavedCount ?: 0) + 1
            )
        )
    }

    private fun buildSingleDateParam(daysOffset: Int): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("America/New_York"))
        if (daysOffset != 0) cal.add(Calendar.DAY_OF_YEAR, daysOffset)
        val sdf = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("America/New_York")
        }
        return sdf.format(cal.time)
    }

    private fun buildDateRangeParam(daysBack: Int = 2, daysAhead: Int = 5): String {
        val start = buildSingleDateParam(-daysBack)
        val end = buildSingleDateParam(daysAhead)
        return "$start-$end"
    }

    private fun parseScoreboardEvents(root: JSONObject, league: SportLeague): List<LiveGameEvent> {
        val eventsArray = root.optJSONArray("events") ?: return emptyList()
        val results = mutableListOf<LiveGameEvent>()

        for (i in 0 until eventsArray.length()) {
            val eventObj = eventsArray.optJSONObject(i) ?: continue
            val topLevelEventId = eventObj.optString("id", "")
            val topLevelDate = eventObj.optString("date", "")

            val topLevelName = eventObj.optString("name", "")
            // Tennis ATP & WTA nest competitions inside events[].groupings[].competitions[]
            val groupings = eventObj.optJSONArray("groupings")
            if (league.isNestedGrouping && groupings != null && groupings.length() > 0) {
                for (g in 0 until groupings.length()) {
                    val groupObj = groupings.optJSONObject(g) ?: continue
                    val groupComps = groupObj.optJSONArray("competitions") ?: continue
                    for (c in 0 until groupComps.length()) {
                        val compObj = groupComps.optJSONObject(c) ?: continue
                        parseSingleCompetition(
                            compObj = compObj,
                            fallbackEventId = topLevelEventId,
                            fallbackDate = topLevelDate,
                            tournamentContext = topLevelName,
                            league = league
                        )?.let { results.add(it) }
                    }
                }
            } else {
                val competitions = eventObj.optJSONArray("competitions") ?: continue
                for (c in 0 until competitions.length()) {
                    val compObj = competitions.optJSONObject(c) ?: continue
                    parseSingleCompetition(
                        compObj = compObj,
                        fallbackEventId = topLevelEventId,
                        fallbackDate = topLevelDate,
                        tournamentContext = topLevelName,
                        league = league
                    )?.let { results.add(it) }
                }
            }
        }

        // Keep active & today's relevant slate manageable (e.g., for huge 150-game D1 NCAAB slates, prioritize live + tight/lined games)
        return if (results.size > 40) {
            results.sortedWith(
                compareBy<LiveGameEvent> {
                    when (it.state) {
                        GameState.IN -> 0
                        GameState.PRE -> 1
                        GameState.POST -> 2
                    }
                }.thenBy { if (it.baselineMarginValue != null || it.baselineTotalValue != null) 0 else 1 }
                    .thenBy { abs(it.baselineMarginValue ?: 9.5) }
            ).take(40)
        } else {
            results
        }
    }

    private fun parseSingleCompetition(
        compObj: JSONObject,
        fallbackEventId: String,
        fallbackDate: String,
        tournamentContext: String,
        league: SportLeague
    ): LiveGameEvent? {
        val eventId = compObj.optString("id").ifBlank { fallbackEventId }
        if (eventId.isBlank()) return null

        val competitors = compObj.optJSONArray("competitors") ?: return null
        if (competitors.length() < 2) return null

        var homeObj: JSONObject? = null
        var awayObj: JSONObject? = null
        for (idx in 0 until competitors.length()) {
            val item = competitors.optJSONObject(idx) ?: continue
            when (item.optString("homeAway")) {
                "home" -> homeObj = item
                "away" -> awayObj = item
            }
        }
        if (homeObj == null || awayObj == null) {
            awayObj = competitors.optJSONObject(0)
            homeObj = competitors.optJSONObject(1)
        }
        val safeAway = awayObj ?: return null
        val safeHome = homeObj ?: return null

        val awayIdentity = extractCompetitorIdentity(safeAway)
        val homeIdentity = extractCompetitorIdentity(safeHome)
        val awayName = awayIdentity.fullName
        val awayAbbr = awayIdentity.abbr
        val awayLogoUrl = awayIdentity.logoUrl
        val homeName = homeIdentity.fullName
        val homeAbbr = homeIdentity.abbr
        val homeLogoUrl = homeIdentity.logoUrl

        if (isInvalidPlaceholderCompetitor(awayName, awayAbbr) ||
            isInvalidPlaceholderCompetitor(homeName, homeAbbr)
        ) {
            return null
        }

        val awayScore = safeAway.optString("score", "0").toIntOrNull() ?: 0
        val homeScore = safeHome.optString("score", "0").toIntOrNull() ?: 0
        val awayRecord = extractRecordSummary(safeAway.optJSONArray("records"))
        val homeRecord = extractRecordSummary(safeHome.optJSONArray("records"))

        val statusObj = compObj.optJSONObject("status")
        val statusType = statusObj?.optJSONObject("type")
        val stateStr = statusType?.optString("state", "pre") ?: "pre"
        val gameState = when (stateStr.lowercase()) {
            "in" -> GameState.IN
            "post" -> GameState.POST
            else -> GameState.PRE
        }
        val period = statusObj?.optInt("period", 0) ?: 0
        val displayClock = statusObj?.optString("displayClock", "") ?: ""
        val rawStatusDetail = statusType?.optString("shortDetail")
            ?.ifBlank { statusType.optString("detail", "") } ?: ""
        val startTimeIso = compObj.optString("date").ifBlank { fallbackDate }
        val localKickoffLabel = LocalTimeFormatter.formatKickoffLocal(startTimeIso)
        val statusDetail = LocalTimeFormatter.formatCleanGameStatus(
            state = gameState,
            rawStatusDetail = rawStatusDetail,
            startTimeIso = startTimeIso,
            period = period,
            displayClock = displayClock
        )

        // Venue & surface info
        val venueObj = compObj.optJSONObject("venue")
        val venueName = venueObj?.optString("fullName", "")?.takeIf { it.isNotBlank() }
            ?: tournamentContext.ifBlank { "Arena / Stadium" }
        val addressObj = venueObj?.optJSONObject("address")
        val venueCity = addressObj?.optString("city", "") ?: ""
        val isIndoor = if (venueObj != null && venueObj.has("indoor")) {
            venueObj.optBoolean("indoor", !league.defaultOutdoor)
        } else {
            !league.defaultOutdoor
        }
        val notesText = compObj.optJSONArray("notes")?.optJSONObject(0)?.optString("headline").orEmpty()
        val surfaceHint = listOf(tournamentContext, venueName, notesText)
            .filter { it.isNotBlank() }
            .joinToString(" ")

        // Strictly real bookmaker odds ONLY — never invent -110 when ESPN/bookmakers have not priced a match!
        var baselineMarginText: String? = null
        var baselineMarginValue: Double? = null
        var baselineTotalValue: Double? = null
        var homeMoneylineOdds: Int? = null
        var awayMoneylineOdds: Int? = null
        var spreadHomeOdds: Int? = null
        var spreadAwayOdds: Int? = null
        var overOdds: Int? = null
        var underOdds: Int? = null
        var hasBookSpread = false
        var hasBookTotal = false
        var hasBookMl = false

        val oddsArr = compObj.optJSONArray("odds")
        if (oddsArr != null && oddsArr.length() > 0) {
            val primaryOdds = oddsArr.optJSONObject(0)
            if (primaryOdds != null) {
                val details = primaryOdds.optString("details", "").trim()
                if (details.isNotBlank() && !details.equals("null", ignoreCase = true)) {
                    baselineMarginText = expandTeamAbbrInMarginText(details, awayAbbr, awayName, homeAbbr, homeName)
                }
                if (primaryOdds.has("spread") && !primaryOdds.isNull("spread")) {
                    baselineMarginValue = primaryOdds.optDouble("spread")
                        .takeIf { !it.isNaN() && CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(it) }
                }
                if (primaryOdds.has("overUnder") && !primaryOdds.isNull("overUnder")) {
                    baselineTotalValue = primaryOdds.optDouble("overUnder")
                        .takeIf { !it.isNaN() && CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(it) }
                }

                val homeOddsObj = primaryOdds.optJSONObject("homeTeamOdds")
                val awayOddsObj = primaryOdds.optJSONObject("awayTeamOdds")
                parseAmericanInt(homeOddsObj?.opt("moneyLine"))?.let { homeMoneylineOdds = it }
                parseAmericanInt(awayOddsObj?.opt("moneyLine"))?.let { awayMoneylineOdds = it }
                parseAmericanInt(homeOddsObj?.opt("spreadOdds"))?.let { spreadHomeOdds = it }
                parseAmericanInt(awayOddsObj?.opt("spreadOdds"))?.let { spreadAwayOdds = it }
                parseAmericanInt(primaryOdds.opt("overOdds"))?.let { overOdds = it }
                parseAmericanInt(primaryOdds.opt("underOdds"))?.let { underOdds = it }

                if (baselineMarginValue != null) {
                    hasBookSpread = true
                    if (spreadHomeOdds == null) spreadHomeOdds = -110
                    if (spreadAwayOdds == null) spreadAwayOdds = -110
                }
                if (baselineTotalValue != null) {
                    hasBookTotal = true
                    if (overOdds == null) overOdds = -110
                    if (underOdds == null) underOdds = -110
                }
                if (homeMoneylineOdds != null || awayMoneylineOdds != null) {
                    hasBookMl = true
                }
            }
        }

        // Live situation (possession, red zone, down & distance)
        val situationObj = compObj.optJSONObject("situation")
        val isRedZone = situationObj?.optBoolean("isRedZone", false) ?: false
        val downDistanceText = situationObj?.optString("shortDownDistanceText")
            ?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
        val possessionId = situationObj?.optString("possession", "") ?: ""
        val possessionTeam = when {
            possessionId.isNotBlank() && possessionId == safeAway.optString("id") -> awayName
            possessionId.isNotBlank() && possessionId == safeHome.optString("id") -> homeName
            else -> null
        }

        // Inline team statistics if present on scoreboard
        val awayStats = summarizeInlineStats(safeAway.optJSONArray("statistics"), awayName)
        val homeStats = summarizeInlineStats(safeHome.optJSONArray("statistics"), homeName)
        val combinedEfficiency = listOf(awayStats, homeStats).filter { it.isNotBlank() }.joinToString(" | ")

        return LiveGameEvent(
            eventId = eventId,
            anonymousProfileCode = "G00",
            sport = league,
            awayName = awayName,
            awayAbbr = awayAbbr,
            awayCompetitorId = awayIdentity.competitorId,
            awayRank = awayIdentity.rank,
            awayLogoUrl = awayLogoUrl,
            awayScore = awayScore,
            awayRecord = awayRecord,
            homeName = homeName,
            homeAbbr = homeAbbr,
            homeCompetitorId = homeIdentity.competitorId,
            homeRank = homeIdentity.rank,
            homeLogoUrl = homeLogoUrl,
            homeScore = homeScore,
            homeRecord = homeRecord,
            state = gameState,
            period = period,
            displayClock = displayClock,
            statusDetail = statusDetail,
            startTimeIso = startTimeIso,
            localKickoffLabel = localKickoffLabel,
            scoreDiff = homeScore - awayScore,
            possessionTeam = possessionTeam,
            isRedZone = isRedZone,
            downDistanceText = downDistanceText,
            baselineMarginText = baselineMarginText,
            baselineMarginValue = baselineMarginValue,
            baselineTotalValue = baselineTotalValue,
            homeMoneylineOdds = homeMoneylineOdds,
            awayMoneylineOdds = awayMoneylineOdds,
            spreadHomeOdds = spreadHomeOdds,
            spreadAwayOdds = spreadAwayOdds,
            overOdds = overOdds,
            underOdds = underOdds,
            hasLiveBookmakerSpread = hasBookSpread,
            hasLiveBookmakerTotal = hasBookTotal,
            hasLiveBookmakerMoneyline = hasBookMl,
            surfaceType = surfaceHint,
            venueName = venueName,
            venueCity = venueCity,
            isIndoor = isIndoor,
            efficiencySummary = combinedEfficiency
        )
    }

    private fun isInvalidPlaceholderCompetitor(name: String, abbr: String): Boolean {
        val cleanName = name.trim()
        val cleanAbbr = abbr.trim()
        if (cleanName.isBlank() || cleanAbbr.isBlank()) return true
        val blocked = setOf("tbd", "cmp", "competitor", "team", "player", "unknown", "tba")
        return cleanName.lowercase(Locale.US) in blocked || cleanAbbr.lowercase(Locale.US) in blocked
    }

    private fun parseAmericanInt(raw: Any?): Int? {
        if (raw == null || raw == JSONObject.NULL) return null
        val parsed = when (raw) {
            is Number -> raw.toDouble().roundToInt()
            is String -> raw.trim().removePrefix("+").toDoubleOrNull()?.roundToInt()
            else -> null
        } ?: return null
        return if (abs(parsed) >= 100) parsed else null
    }

    private fun expandTeamAbbrInMarginText(
        rawDetails: String,
        awayAbbr: String,
        awayName: String,
        homeAbbr: String,
        homeName: String
    ): String {
        val trimmed = rawDetails.trim()
        return when {
            awayAbbr.isNotBlank() && trimmed.startsWith("$awayAbbr ", ignoreCase = true) ->
                "$awayName ${trimmed.substring(awayAbbr.length).trim()}"
            homeAbbr.isNotBlank() && trimmed.startsWith("$homeAbbr ", ignoreCase = true) ->
                "$homeName ${trimmed.substring(homeAbbr.length).trim()}"
            trimmed.equals("EVEN", ignoreCase = true) -> "Pick'em (-110)"
            else -> trimmed
        }
    }

    private data class CompetitorIdentity(
        val fullName: String,
        val abbr: String,
        val logoUrl: String,
        val competitorId: String,
        val rank: Int?
    )

    private fun extractCompetitorIdentity(competitorObj: JSONObject): CompetitorIdentity {
        val rawRank = competitorObj.optJSONObject("curatedRank")?.optInt("current", 99)
            ?.takeIf { it in 1..98 }
            ?: competitorObj.optInt("rank", 0).takeIf { it in 1..1500 }

        val teamObj = competitorObj.optJSONObject("team")
        if (teamObj != null) {
            val cid = teamObj.optString("id").ifBlank { competitorObj.optString("id") }.trim()
            val fullName = teamObj.optString("displayName")
                .ifBlank { teamObj.optString("shortDisplayName") }
                .ifBlank { teamObj.optString("name") }
                .trim()
            val abbr = teamObj.optString("abbreviation")
                .ifBlank { fullName.take(3).uppercase(Locale.US) }
                .trim()
            val logo = teamObj.optString("logo").ifBlank {
                teamObj.optJSONArray("logos")?.optJSONObject(0)?.optString("href").orEmpty()
            }.trim()
            return CompetitorIdentity(fullName, abbr, logo, cid, rawRank)
        }
        val athleteObj = competitorObj.optJSONObject("athlete")
        if (athleteObj != null) {
            val cid = athleteObj.optString("id").ifBlank { competitorObj.optString("id") }.trim()
            val fullName = athleteObj.optString("displayName")
                .ifBlank { athleteObj.optString("fullName") }
                .ifBlank { athleteObj.optString("shortName") }
                .trim()
            val abbr = fullName.split(" ").lastOrNull()?.take(4)?.uppercase(Locale.US)
                ?: fullName.take(4).uppercase(Locale.US)
            val logo = athleteObj.optJSONObject("headshot")?.optString("href").orEmpty().ifBlank {
                athleteObj.optJSONObject("flag")?.optString("href").orEmpty()
            }.trim()
            return CompetitorIdentity(fullName, abbr, logo, cid, rawRank)
        }
        return CompetitorIdentity("", "", "", "", null)
    }

    private fun extractRecordSummary(records: JSONArray?): String {
        if (records == null || records.length() == 0) return ""
        var firstFallback = ""
        for (i in 0 until records.length()) {
            val recObj = records.optJSONObject(i) ?: continue
            val text = recObj.optString("summary", "")
                .ifBlank { recObj.optString("displayValue", "") }
                .trim()
            if (text.isBlank()) continue
            if (firstFallback.isEmpty()) firstFallback = text
            val type = recObj.optString("type", "").lowercase(Locale.US)
            val name = recObj.optString("name", "").lowercase(Locale.US)
            if (type == "total" || name == "overall" || name == "ytd") {
                return text
            }
        }
        return firstFallback
    }

    private fun summarizeInlineStats(statsArr: JSONArray?, abbr: String): String {
        if (statsArr == null || statsArr.length() == 0) return ""
        val wanted = setOf("fieldGoalPct", "threePointFieldGoalPct", "rebounds", "assists", "totalYards")
        val picked = mutableListOf<String>()
        for (i in 0 until statsArr.length()) {
            val stat = statsArr.optJSONObject(i) ?: continue
            val name = stat.optString("name")
            if (name in wanted) {
                val label = stat.optString("abbreviation").ifBlank { name }
                val value = stat.optString("displayValue")
                if (value.isNotBlank()) picked.add("$label $value")
            }
            if (picked.size >= 3) break
        }
        return if (picked.isEmpty()) "" else "$abbr: ${picked.joinToString(", ")}"
    }

    private suspend fun enrichFromEspnSummary(
        event: LiveGameEvent,
        includeAthleteGamelogUsage: Boolean = false
    ): LiveGameEvent {
        // Immutable Final Game Rule: never re-fetch /summary over network if STATUS_FINAL is already in Room
        if (event.state == GameState.POST && dao?.getHistoricalGame(event.eventId)?.isFinal == true) {
            incrementCallsSaved()
            return event
        }
        // Tennis grouped competition IDs sometimes differ from summary format; wrap safely
        val rawSummary = try {
            executeGet(event.sport.summaryUrl(event.eventId))
        } catch (_: Exception) {
            null
        } ?: return event

        return try {
            val root = JSONObject(rawSummary)

            // 1. Predictor win probability
            var homeWinPct: Double? = event.homeWinPredictorPct
            val predictor = root.optJSONObject("predictor")
            val homeTeamPred = predictor?.optJSONObject("homeTeam")
            if (homeTeamPred != null && homeTeamPred.has("gameProjection")) {
                homeWinPct = homeTeamPred.optString("gameProjection").toDoubleOrNull()
            }

            // 2. Pickcenter baseline fallback if scoreboard lacked baseline margin/total/moneyline
            var marginText = event.baselineMarginText
            var marginVal = event.baselineMarginValue
            var totalVal = event.baselineTotalValue
            var homeMl = event.homeMoneylineOdds
            var awayMl = event.awayMoneylineOdds
            var spHomeOdds = event.spreadHomeOdds
            var spAwayOdds = event.spreadAwayOdds
            var ovOdds = event.overOdds
            var unOdds = event.underOdds
            var hasBookSpread = event.hasLiveBookmakerSpread
            var hasBookTotal = event.hasLiveBookmakerTotal
            var hasBookMl = event.hasLiveBookmakerMoneyline
            val pickcenter = root.optJSONArray("pickcenter")
            if (pickcenter != null && pickcenter.length() > 0) {
                val pc = pickcenter.optJSONObject(0)
                if (pc != null) {
                    if (marginText == null) {
                        val det = pc.optString("details", "").trim()
                        if (det.isNotBlank() && !det.equals("null", ignoreCase = true)) {
                            marginText = expandTeamAbbrInMarginText(
                                det, event.awayAbbr, event.awayName, event.homeAbbr, event.homeName
                            )
                        }
                    }
                    if (marginVal == null && pc.has("spread") && !pc.isNull("spread")) {
                        marginVal = pc.optDouble("spread")
                            .takeIf { !it.isNaN() && CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(it) }
                    }
                    if (totalVal == null && pc.has("overUnder") && !pc.isNull("overUnder")) {
                        totalVal = pc.optDouble("overUnder")
                            .takeIf { !it.isNaN() && CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(it) }
                    }
                    if (homeMl == null) {
                        homeMl = parseAmericanInt(pc.optJSONObject("homeTeamOdds")?.opt("moneyLine"))
                    }
                    if (awayMl == null) {
                        awayMl = parseAmericanInt(pc.optJSONObject("awayTeamOdds")?.opt("moneyLine"))
                    }
                    parseAmericanInt(pc.optJSONObject("homeTeamOdds")?.opt("spreadOdds"))?.let { spHomeOdds = it }
                    parseAmericanInt(pc.optJSONObject("awayTeamOdds")?.opt("spreadOdds"))?.let { spAwayOdds = it }
                    parseAmericanInt(pc.opt("overOdds"))?.let { ovOdds = it }
                    parseAmericanInt(pc.opt("underOdds"))?.let { unOdds = it }

                    if (marginVal != null) {
                        hasBookSpread = true
                        if (spHomeOdds == null) spHomeOdds = -110
                        if (spAwayOdds == null) spAwayOdds = -110
                    }
                    if (totalVal != null) {
                        hasBookTotal = true
                        if (ovOdds == null) ovOdds = -110
                        if (unOdds == null) underOddsFallback(unOdds)?.let { unOdds = it } ?: run { unOdds = -110 }
                    }
                    if (homeMl != null || awayMl != null) {
                        hasBookMl = true
                    }
                }
            }

            // 3. Official Injury / Scratch List + Teams with Out/Doubtful Starters (V7 Injury Shock Gate)
            val injuryNotes = mutableListOf<String>()
            val ruledOutShockList = mutableListOf<String>()
            val teamsWithOutStarter = mutableSetOf<String>()
            val injuriesArr = root.optJSONArray("injuries")
            if (injuriesArr != null) {
                for (t in 0 until injuriesArr.length()) {
                    val teamInjObj = injuriesArr.optJSONObject(t) ?: continue
                    val tObj = teamInjObj.optJSONObject("team")
                    val teamAbbr = tObj?.optString("abbreviation").orEmpty()
                    val teamFull = tObj?.optString("displayName")
                        ?.ifBlank { teamAbbr }
                        ?: teamAbbr
                    val list = teamInjObj.optJSONArray("injuries") ?: continue
                    for (j in 0 until minOf(list.length(), 5)) {
                        val item = list.optJSONObject(j) ?: continue
                        val status = item.optString("status", "")
                        val athObj = item.optJSONObject("athlete") ?: continue
                        val athlete = athObj.optString("displayName")
                            .ifBlank { athObj.optString("fullName") }
                            .ifBlank { athObj.optString("shortName") }
                        if (athlete.isBlank()) continue
                        val isOutOrDoubtful = status.contains("Out", ignoreCase = true) ||
                            status.contains("Doubtful", ignoreCase = true)
                        if (isOutOrDoubtful || status.contains("Questionable", ignoreCase = true)) {
                            injuryNotes.add("$teamFull: $athlete ($status)")
                            if (isOutOrDoubtful) {
                                // First 2 listed injuries per team on ESPN summary are highest-impact rotation starters
                                if (j <= 1) {
                                    ruledOutShockList.add("$teamAbbr|$teamFull|$athlete|$status")
                                }
                                if (status.contains("Out", ignoreCase = true) && teamAbbr.isNotBlank()) {
                                    teamsWithOutStarter.add(teamAbbr)
                                }
                            }
                        }
                    }
                }
            }

            // 4. Referee / Officials Crew (for NBA foul / NFL holding & DPI tendency checks)
            val officialsList = mutableListOf<String>()
            val officialsArr = root.optJSONObject("gameInfo")?.optJSONArray("officials")
            if (officialsArr != null) {
                for (o in 0 until minOf(officialsArr.length(), 4)) {
                    val offName = officialsArr.optJSONObject(o)?.optString("displayName").orEmpty().trim()
                    if (offName.isNotBlank()) officialsList.add(offName)
                }
            }

            // 5. Last 50 Raw Plays + WinProbability Swings (for Live PBP "Eye Test")
            var playsDigest = ""
            var wpSwing = ""
            if (event.state == GameState.IN) {
                playsDigest = extractLast50PlaysDigest(root)
                wpSwing = extractWinProbSwing(root, event.homeName)
            }

            // 6. Active Leader Athlete IDs + Pro SGP Usage Redistribution via ESPN /gamelog when starters sit
            val leaderAthletes = extractLeaderAthletes(root)
            var usageShift = ""
            if (includeAthleteGamelogUsage &&
                !event.sport.isCollege &&
                (event.sport == SportLeague.NBA || event.sport == SportLeague.NFL) &&
                teamsWithOutStarter.isNotEmpty() &&
                leaderAthletes.isNotEmpty()
            ) {
                val targetLeader = leaderAthletes.firstOrNull { (teamAbbr, _, _) -> teamAbbr in teamsWithOutStarter }
                    ?: leaderAthletes.first()
                val fullTeamForLeader = when (targetLeader.first) {
                    event.homeAbbr -> event.homeName
                    event.awayAbbr -> event.awayName
                    else -> targetLeader.first
                }
                usageShift = fetchAthleteGamelogUsageNote(
                    league = event.sport,
                    teamName = fullTeamForLeader,
                    athleteId = targetLeader.second,
                    athleteName = targetLeader.third
                )
            }

            // 7. Boxscore efficiency splits if live
            var effSummary = event.efficiencySummary
            if (effSummary.isBlank()) {
                val boxTeams = root.optJSONObject("boxscore")?.optJSONArray("teams")
                if (boxTeams != null && boxTeams.length() >= 2) {
                    val snippets = mutableListOf<String>()
                    for (b in 0 until minOf(boxTeams.length(), 2)) {
                        val bt = boxTeams.optJSONObject(b) ?: continue
                        val btTeam = bt.optJSONObject("team")
                        val tFull = btTeam?.optString("displayName")
                            ?.ifBlank { btTeam.optString("abbreviation") }.orEmpty()
                        val stats = bt.optJSONArray("statistics") ?: continue
                        val statPairs = mutableListOf<String>()
                        for (s in 0 until stats.length()) {
                            val st = stats.optJSONObject(s) ?: continue
                            val label = st.optString("label").ifBlank { st.optString("abbreviation") }
                            val valStr = st.optString("displayValue")
                            if (label in listOf("FG%", "3PT%", "Total Yards", "Turnovers", "Yards Per Play") &&
                                valStr.isNotBlank()
                            ) {
                                statPairs.add("$label $valStr")
                            }
                            if (statPairs.size >= 2) break
                        }
                        if (statPairs.isNotEmpty()) snippets.add("$tFull ${statPairs.joinToString(", ")}")
                    }
                    effSummary = snippets.joinToString(" | ")
                }
            }

            event.copy(
                homeWinPredictorPct = homeWinPct,
                baselineMarginText = marginText,
                baselineMarginValue = marginVal,
                baselineTotalValue = totalVal,
                homeMoneylineOdds = homeMl,
                awayMoneylineOdds = awayMl,
                spreadHomeOdds = spHomeOdds,
                spreadAwayOdds = spAwayOdds,
                overOdds = ovOdds,
                underOdds = unOdds,
                hasLiveBookmakerSpread = hasBookSpread,
                hasLiveBookmakerTotal = hasBookTotal,
                hasLiveBookmakerMoneyline = hasBookMl,
                ruledOutKeyPlayers = ruledOutShockList.distinct(),
                injuryScratchNotes = injuryNotes.take(6),
                efficiencySummary = effSummary,
                officialsCrew = officialsList,
                recentPlaysDigest = playsDigest,
                winProbSwingNote = wpSwing,
                usageRedistributionNote = usageShift,
                activeLeaderAthleteIds = leaderAthletes.map { "${it.first}:${it.second}:${it.third}" }
            )
        } catch (e: Exception) {
            Log.w(TAG, "Summary parse partial skip for ${event.eventId}: ${e.message}")
            event
        }
    }

    private fun underOddsFallback(existing: Int?): Int? = existing

    private fun extractLast50PlaysDigest(root: JSONObject): String {
        val rawTexts = mutableListOf<String>()
        val topPlays = root.optJSONArray("plays")
        if (topPlays != null && topPlays.length() > 0) {
            val start = (topPlays.length() - 50).coerceAtLeast(0)
            for (i in start until topPlays.length()) {
                val p = topPlays.optJSONObject(i) ?: continue
                val clk = p.optJSONObject("clock")?.optString("displayValue").orEmpty()
                val txt = p.optString("text", "").trim()
                if (txt.isNotBlank()) rawTexts.add("[$clk] $txt")
            }
        } else {
            // NFL / NCAAF drives fallback
            val drives = root.optJSONObject("drives")
            val prev = drives?.optJSONArray("previous")
            if (prev != null) {
                val startDrive = (prev.length() - 4).coerceAtLeast(0)
                for (d in startDrive until prev.length()) {
                    val dPlays = prev.optJSONObject(d)?.optJSONArray("plays") ?: continue
                    for (pIdx in 0 until dPlays.length()) {
                        val p = dPlays.optJSONObject(pIdx) ?: continue
                        val txt = p.optString("text", "").trim()
                        if (txt.isNotBlank()) rawTexts.add(txt)
                    }
                }
            }
            val curPlays = drives?.optJSONObject("current")?.optJSONArray("plays")
            if (curPlays != null) {
                for (pIdx in 0 until curPlays.length()) {
                    val p = curPlays.optJSONObject(pIdx) ?: continue
                    val txt = p.optString("text", "").trim()
                    if (txt.isNotBlank()) rawTexts.add(txt)
                }
            }
        }
        return rawTexts.takeLast(50).joinToString(" ; ").take(2400)
    }

    private fun extractWinProbSwing(root: JSONObject, homeAbbr: String): String {
        val wpArr = root.optJSONArray("winprobability") ?: return ""
        if (wpArr.length() < 2) return ""
        val firstWp = wpArr.optJSONObject(0)?.optDouble("homeWinPercentage", Double.NaN) ?: Double.NaN
        val recentIdx = (wpArr.length() - 12).coerceAtLeast(0)
        val recentWp = wpArr.optJSONObject(recentIdx)?.optDouble("homeWinPercentage", Double.NaN) ?: Double.NaN
        val latestWp = wpArr.optJSONObject(wpArr.length() - 1)?.optDouble("homeWinPercentage", Double.NaN) ?: Double.NaN
        if (firstWp.isNaN() || latestWp.isNaN()) return ""
        val totalSwing = ((latestWp - firstWp) * 100.0).roundToInt()
        val recentSwing = if (!recentWp.isNaN()) ((latestWp - recentWp) * 100.0).roundToInt() else 0
        return "$homeAbbr Live WinProb ${(latestWp * 100.0).roundToInt()}% (${if (totalSwing >= 0) "+" else ""}$totalSwing% vs open, ${if (recentSwing >= 0) "+" else ""}$recentSwing% L12 plays)"
    }

    private fun extractLeaderAthletes(root: JSONObject): List<Triple<String, String, String>> {
        val out = mutableListOf<Triple<String, String, String>>()
        val leadersArr = root.optJSONArray("leaders") ?: return out
        for (t in 0 until leadersArr.length()) {
            val teamNode = leadersArr.optJSONObject(t) ?: continue
            val teamAbbr = teamNode.optJSONObject("team")?.optString("abbreviation").orEmpty()
            val cats = teamNode.optJSONArray("leaders") ?: continue
            val firstCat = cats.optJSONObject(0) ?: continue
            val topLeader = firstCat.optJSONArray("leaders")?.optJSONObject(0) ?: continue
            val athlete = topLeader.optJSONObject("athlete") ?: continue
            val aid = athlete.optString("id").trim()
            val aName = athlete.optString("displayName")
                .ifBlank { athlete.optString("fullName") }
                .ifBlank { athlete.optString("shortName") }
            if (teamAbbr.isNotBlank() && aid.isNotBlank() && aName.isNotBlank()) {
                out.add(Triple(teamAbbr, aid, aName))
            }
        }
        return out
    }

    private fun fetchAthleteGamelogUsageNote(
        league: SportLeague,
        teamName: String,
        athleteId: String,
        athleteName: String
    ): String {
        val url = "https://site.web.api.espn.com/apis/common/v3/sports/${league.sportPath}/${league.leaguePath}/athletes/$athleteId/gamelog"
        val raw = executeGet(url) ?: return ""
        return try {
            val root = JSONObject(raw)
            val labels = root.optJSONArray("labels")
            var ptsIdx = -1
            if (labels != null) {
                for (i in 0 until labels.length()) {
                    val lbl = labels.optString(i)
                    if (lbl.equals("PTS", ignoreCase = true) || lbl.equals("YDS", ignoreCase = true)) {
                        ptsIdx = i
                        break
                    }
                }
            }
            val seasonTypes = root.optJSONArray("seasonTypes") ?: return ""
            val vals = mutableListOf<Double>()
            for (s in 0 until seasonTypes.length()) {
                val cats = seasonTypes.optJSONObject(s)?.optJSONArray("categories") ?: continue
                for (c in 0 until cats.length()) {
                    val evs = cats.optJSONObject(c)?.optJSONArray("events") ?: continue
                    for (e in 0 until minOf(evs.length(), 5)) {
                        val stats = evs.optJSONObject(e)?.optJSONArray("stats") ?: continue
                        if (ptsIdx in 0 until stats.length()) {
                            stats.optString(ptsIdx).replace(",", "").toDoubleOrNull()?.let { vals.add(it) }
                        }
                    }
                }
                if (vals.isNotEmpty()) break
            }
            if (vals.isEmpty()) return ""
            val l5Avg = (vals.average() * 10.0).roundToInt() / 10.0
            val metricName = if (league == SportLeague.NBA) "PPG" else "YPG"
            "$teamName — $athleteName Usage Boost: Last 5 avg $l5Avg $metricName with starter out"
        } catch (_: Exception) {
            ""
        }
    }

    private suspend fun fetchVenueWeatherIfOutdoor(event: LiveGameEvent): StadiumWeather? {
        if (event.isIndoor) {
            return StadiumWeather(isIndoor = true, summaryBadge = "Indoor Arena")
        }
        val fallbackVenueBadge = event.venueCity.ifBlank { "Outdoor Venue" }
        val geo = resolveVenueGeoOrGeocode(event.venueCity)
            ?: return StadiumWeather(isIndoor = false, summaryBadge = fallbackVenueBadge)
        if (geo.forceIndoor) {
            return StadiumWeather(isIndoor = true, summaryBadge = "Indoor Arena")
        }

        val cacheKey = "${geo.latitude},${geo.longitude}"
        val now = System.currentTimeMillis()
        cacheMutex.withLock {
            val cached = weatherCache[cacheKey]
            if (cached != null && now - cached.first < PREGAME_TTL_MS) {
                return cached.second
            }
        }

        val url = "https://api.open-meteo.com/v1/forecast" +
            "?latitude=${geo.latitude}&longitude=${geo.longitude}" +
            "&current=temperature_2m,precipitation,wind_speed_10m,wind_gusts_10m" +
            "&temperature_unit=fahrenheit&wind_speed_unit=mph&precipitation_unit=inch"

        val jsonStr = executeGet(url) ?: return null
        return try {
            val current = JSONObject(jsonStr).optJSONObject("current") ?: return null
            val tempF = current.optDouble("temperature_2m").takeIf { !it.isNaN() }
            val windMph = current.optDouble("wind_speed_10m").takeIf { !it.isNaN() }
            val gustsMph = current.optDouble("wind_gusts_10m").takeIf { !it.isNaN() }
            val precipIn = current.optDouble("precipitation").takeIf { !it.isNaN() }

            val badge = buildString {
                if (tempF != null) append("${tempF.roundToInt()}°F")
                if (windMph != null) {
                    if (isNotEmpty()) append(" • ")
                    append("${windMph.roundToInt()} MPH WIND")
                }
                if (precipIn != null && precipIn > 0.01) {
                    append(" • PRECIP")
                }
            }.ifBlank { "OUTDOOR" }

            val weather = StadiumWeather(
                isIndoor = false,
                temperatureF = tempF,
                windSpeedMph = windMph,
                windGustsMph = gustsMph,
                precipitationIn = precipIn,
                summaryBadge = badge
            )
            cacheMutex.withLock {
                weatherCache[cacheKey] = now to weather
            }
            weather
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun resolveVenueGeoOrGeocode(city: String): GeoPoint? {
        StadiumCoordinates.resolve(city)?.let { return it }
        val clean = city.trim()
        if (clean.length < 3) return null
        val norm = clean.lowercase(Locale.US)
        cacheMutex.withLock {
            if (geocodedCityCache.containsKey(norm)) return geocodedCityCache[norm]
        }
        val encoded = java.net.URLEncoder.encode(clean, "UTF-8")
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json"
        val resolved = try {
            val body = executeGet(url) ?: return null
            val first = JSONObject(body).optJSONArray("results")?.optJSONObject(0) ?: return null
            val lat = first.optDouble("latitude", Double.NaN)
            val lon = first.optDouble("longitude", Double.NaN)
            val elevM = first.optDouble("elevation", 0.0).takeIf { !it.isNaN() } ?: 0.0
            if (lat.isNaN() || lon.isNaN()) null
            else GeoPoint(latitude = lat, longitude = lon, altitudeFeet = (elevM * 3.28084).roundToInt())
        } catch (_: Exception) {
            null
        }
        cacheMutex.withLock {
            geocodedCityCache[norm] = resolved
        }
        return resolved
    }

    private fun computeObjectiveSignals(event: LiveGameEvent): LiveGameEvent {
        val tags = mutableListOf<String>()
        var highAlert = false

        // Weather edge flags
        val wind = event.weather?.windSpeedMph ?: 0.0
        val gusts = event.weather?.windGustsMph ?: 0.0
        val precip = event.weather?.precipitationIn ?: 0.0
        if (!event.isIndoor && (wind >= 15.0 || gusts >= 22.0)) {
            tags.add("${maxOf(wind, gusts).roundToInt()} MPH WIND")
            highAlert = true
        }
        if (!event.isIndoor && precip > 0.02) {
            tags.add("WET TURF")
            highAlert = true
        }

        // Red zone & tight late-game flags
        if (event.isRedZone) {
            tags.add("RED ZONE")
        }
        if (event.state == GameState.IN) {
            val combinedScore = event.awayScore + event.homeScore
            val baseTotal = event.baselineTotalValue
            if (baseTotal != null && event.period >= 2) {
                val gameFraction = when (event.sport) {
                    SportLeague.NBA -> (event.period.coerceAtMost(4) / 4.0)
                    SportLeague.NCAAB -> (event.period.coerceAtMost(2) / 2.0)
                    SportLeague.NFL, SportLeague.NCAAF -> (event.period.coerceAtMost(4) / 4.0)
                    else -> 0.5
                }
                val projectedPaceTotal = if (gameFraction > 0.25) combinedScore / gameFraction else baseTotal
                if (projectedPaceTotal - baseTotal >= 14.0) {
                    tags.add("PACE SPIKE")
                    highAlert = true
                } else if (baseTotal - projectedPaceTotal >= 14.0) {
                    tags.add("PACE DRAG")
                    highAlert = true
                }
            }
            if (abs(event.scoreDiff) <= 5 && event.period >= 3) {
                tags.add("TIGHT CLUTCH")
            }
        }

        // Balanced 50/50 baseline margin tag
        val spreadAbs = event.baselineMarginValue?.let { abs(it) }
        if (spreadAbs != null && spreadAbs <= 3.5) {
            tags.add("TRUE 50/50 SPREAD")
        }

        // Official scratch / Out cluster
        val outCount = event.injuryScratchNotes.count { it.contains("Out", ignoreCase = true) }
        if (outCount >= 2) {
            tags.add("$outCount OUT SCRATCHES")
            if (event.state == GameState.PRE) highAlert = true
        }

        if (highAlert) {
            tags.add("SNIPER ALERT")
        }

        return event.copy(
            edgeTags = tags.distinct().take(4),
            isHighAlertEdge = highAlert
        )
    }

    private fun executeGet(url: String): String? {
        val res = HttpCacheFactory.executeGzipGet(httpClient, url)
        if (res.statusCode !in 200..299) {
            Log.w(TAG, "HTTP ${res.statusCode} for $url")
            return null
        }
        return res.bodyText
    }
}
