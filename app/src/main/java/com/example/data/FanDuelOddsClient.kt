package com.example.data

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.example.domain.CopulaAndKellyEngine
import com.example.domain.SharpConsensusEngine
import com.example.model.BookmakerMarketPrice
import com.example.model.DepressedFutureProfile
import com.example.model.GameState
import com.example.model.LiveGameEvent
import com.example.model.MultiBookEventQuotes
import com.example.model.SportLeague
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class FanDuelMarketQuote(
    val oddsEventId: String,
    val homeTeam: String,
    val awayTeam: String,
    val homeSpreadPoint: Double?,
    val homeSpreadPrice: Int?,
    val awaySpreadPoint: Double?,
    val awaySpreadPrice: Int?,
    val totalPoint: Double?,
    val overPrice: Int?,
    val underPrice: Int?,
    val homeMoneyline: Int?,
    val awayMoneyline: Int?,
    val multiBookQuotes: MultiBookEventQuotes? = null
) {
    fun formattedSummary(homeAbbr: String, awayAbbr: String): String {
        val parts = mutableListOf<String>()
        if (homeSpreadPoint != null) {
            val hP = homeSpreadPrice ?: -110
            val aPt = awaySpreadPoint ?: -homeSpreadPoint
            val aP = awaySpreadPrice ?: -110
            if (homeSpreadPoint <= 0.0) {
                parts.add("$homeAbbr $homeSpreadPoint (${formatAmerican(hP)})")
            } else {
                parts.add("$awayAbbr $aPt (${formatAmerican(aP)})")
            }
        }
        if (totalPoint != null) {
            parts.add("O/U $totalPoint (${formatAmerican(overPrice ?: -110)}/${formatAmerican(underPrice ?: -110)})")
        }
        if (homeMoneyline != null && awayMoneyline != null) {
            parts.add("ML $awayAbbr ${formatAmerican(awayMoneyline)} / $homeAbbr ${formatAmerican(homeMoneyline)}")
        }
        return parts.joinToString(" • ").ifBlank { "Verified Market Quote" }
    }

    companion object {
        fun formatAmerican(odds: Int): String = if (odds > 0) "+$odds" else odds.toString()
    }
}

data class FanDuelSnipeBatchResult(
    val quotesByEspnEventId: Map<String, FanDuelMarketQuote>,
    val xRequestsRemaining: Int?,
    val xRequestsLastCost: Int?,
    val xRequestsUsed: Int? = null
)

data class FanDuelFuturesSnipeResult(
    val updatedProfiles: List<DepressedFutureProfile>,
    val xRequestsRemaining: Int?,
    val xRequestsLastCost: Int?,
    val xRequestsUsed: Int? = null
)

data class OddsApiCompletedScore(
    val oddsEventId: String,
    val sportKey: String,
    val homeTeam: String,
    val awayTeam: String,
    val homeScore: Double,
    val awayScore: Double,
    val completed: Boolean
)

data class OddsApiScoresBatchResult(
    val scores: List<OddsApiCompletedScore>,
    val xRequestsRemaining: Int?,
    val xRequestsUsed: Int?,
    val xRequestsLastCost: Int?
)

/**
 * V7 10-Book Sharp-Anchor & Legal Colorado Retail Client (The Odds API v4).
 *
 * Key V7 Upgrades:
 * 1. Queries exact 10 bookmakers (`fanduel,draftkings,betmgm,betrivers,ballybet,espnbet,hardrockbet,pinnacle,lowvig,kalshi`)
 *    WITHOUT `regions=us`, billing strictly 1 region-equivalent credit per market (`ceil(10/10) = 1`).
 * 2. Dynamically discovers active ATP/WTA tournament `sport_key`s (`tennis_atp_*`, `tennis_wta_*`)
 *    via 0-credit `/v4/sports`.
 * 3. Enforces kickoff-proximity cache TTLs (`45m` if >6h away, `15m` for 1–6h, `5m` inside 60m, `90s` live in-play).
 * 4. Provides Tier-2 `/v4/sports/{sportKey}/scores?daysFrom=3&eventIds=...` batch score resolution.
 */
class FanDuelOddsClient(
    context: Context? = null,
    private val httpClient: OkHttpClient = if (context != null) {
        HttpCacheFactory.getClient(context)
    } else {
        OkHttpClient.Builder().build()
    }
) {
    private data class CachedSportOddsPayload(
        val fetchedAtMs: Long,
        val rawEventsJson: String,
        val xRemaining: Int?,
        val xUsed: Int?,
        val xLast: Int?
    )

    companion object {
        private const val TAG = "FanDuelOddsClient"
        private const val PLACEHOLDER_KEY = "ODDS_API_KEY_DEFAULT_VALUE"
        private const val ACTIVE_SPORTS_TTL_MS = 6L * 3_600_000L

        private val sportOddsCache = ConcurrentHashMap<String, CachedSportOddsPayload>()

        @Volatile
        private var cachedActiveSportKeysAtMs: Long = 0L

        @Volatile
        private var cachedActiveTennisKeys: Map<SportLeague, List<String>> = emptyMap()

        fun resolveApiKey(overrideKey: String = ""): String {
            val trimmedOverride = overrideKey.trim()
            if (trimmedOverride.isNotBlank() && trimmedOverride != PLACEHOLDER_KEY && !trimmedOverride.startsWith("YOUR_")) {
                return trimmedOverride
            }
            val buildKey = BuildConfig.ODDS_API_KEY.trim()
            return if (buildKey.isNotBlank() && buildKey != PLACEHOLDER_KEY && !buildKey.startsWith("YOUR_")) {
                buildKey
            } else {
                ""
            }
        }

        fun isConfigured(overrideKey: String = ""): Boolean = resolveApiKey(overrideKey).isNotBlank()

        fun oddsSportKeyFor(league: SportLeague): String? = when (league) {
            SportLeague.NBA -> "basketball_nba"
            SportLeague.NFL -> "americanfootball_nfl"
            SportLeague.NCAAB -> "basketball_ncaab"
            SportLeague.NCAAF -> "americanfootball_ncaaf"
            SportLeague.MLB -> "baseball_mlb"
            SportLeague.NHL -> "icehockey_nhl"
            SportLeague.TENNIS_ATP, SportLeague.TENNIS_WTA -> null
        }

        fun championshipSportKeyFor(league: SportLeague): String? = when (league) {
            SportLeague.NBA -> "basketball_nba_championship_winner"
            SportLeague.NFL -> "americanfootball_nfl_super_bowl_winner"
            else -> null
        }

        fun teamsMatchStatic(
            espnHome: String,
            espnAway: String,
            apiHome: String,
            apiAway: String
        ): Boolean {
            fun normTokens(name: String): List<String> = name.lowercase(Locale.US)
                .replace(Regex("[^a-z0-9 ]"), " ")
                .split(Regex("\\s+"))
                .filter { it.length >= 3 && it !in setOf("the", "state", "university", "city", "club") }

            fun sideMatches(a: String, b: String): Boolean {
                val al = a.lowercase(Locale.US).trim()
                val bl = b.lowercase(Locale.US).trim()
                if (al.isBlank() || bl.isBlank()) return false
                if (al == bl || al.contains(bl) || bl.contains(al)) return true
                val aLast = al.substringAfterLast(" ")
                val bLast = bl.substringAfterLast(" ")
                if (aLast.length >= 4 && aLast == bLast) return true
                val tA = normTokens(a)
                val tB = normTokens(b)
                return tA.isNotEmpty() && tB.isNotEmpty() && tA.intersect(tB.toSet()).isNotEmpty()
            }

            return (sideMatches(espnHome, apiHome) && sideMatches(espnAway, apiAway))
        }
    }

    /**
     * Resolves active Odds API sport keys for a `SportLeague`, including dynamic ATP/WTA tournament
     * keys (`tennis_atp_*`, `tennis_wta_*`) via the 0-credit `/v4/sports` directory.
     */
    suspend fun resolveActiveSportKeys(
        league: SportLeague,
        apiKey: String
    ): List<String> = withContext(Dispatchers.IO) {
        oddsSportKeyFor(league)?.let { return@withContext listOf(it) }
        if (apiKey.isBlank()) return@withContext emptyList()

        val nowMs = System.currentTimeMillis()
        if (nowMs - cachedActiveSportKeysAtMs < ACTIVE_SPORTS_TTL_MS && cachedActiveTennisKeys.isNotEmpty()) {
            return@withContext cachedActiveTennisKeys[league].orEmpty()
        }

        try {
            val url = "https://api.the-odds-api.com/v4/sports?apiKey=$apiKey"
            val res = HttpCacheFactory.executeGzipGet(httpClient, url)
            val arr = res.bodyText?.let { JSONArray(it) } ?: return@withContext emptyList()
            val atpKeys = mutableListOf<String>()
            val wtaKeys = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (!obj.optBoolean("active", false)) continue
                if (obj.optBoolean("has_outrights", false)) continue
                val key = obj.optString("key")
                when {
                    key.startsWith("tennis_atp") -> atpKeys += key
                    key.startsWith("tennis_wta") -> wtaKeys += key
                }
            }
            val map = mapOf(
                SportLeague.TENNIS_ATP to atpKeys.take(4),
                SportLeague.TENNIS_WTA to wtaKeys.take(4)
            )
            cachedActiveTennisKeys = map
            cachedActiveSportKeysAtMs = nowMs
            map[league].orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "0-credit /v4/sports lookup skipped: ${e.message}")
            emptyList()
        }
    }

    /**
     * Fetches 10-book Sharp + Colorado Retail quotes across the active slate while strictly
     * honoring kickoff-proximity TTLs (`45m` >6h, `15m` 1–6h, `5m` <60m, `90s` live `GameState.IN`).
     */
    suspend fun fetchSlateMultiBookQuotes(
        events: List<LiveGameEvent>,
        overrideApiKey: String = ""
    ): FanDuelSnipeBatchResult = withContext(Dispatchers.IO) {
        val apiKey = resolveApiKey(overrideApiKey)
        if (apiKey.isBlank() || events.isEmpty()) {
            return@withContext FanDuelSnipeBatchResult(emptyMap(), null, null, null)
        }

        val nowMs = System.currentTimeMillis()
        val quotesOut = mutableMapOf<String, FanDuelMarketQuote>()
        var latestRemaining: Int? = null
        var latestUsed: Int? = null
        var totalCost = 0

        val byLeague = events.filter { it.state != GameState.POST }.groupBy { it.sport }
        for ((league, leagueEvents) in byLeague) {
            val sportKeys = resolveActiveSportKeys(league, apiKey)
            if (sportKeys.isEmpty()) continue

            val hasInPlay = leagueEvents.any { it.state == GameState.IN }
            val earliestCommenceMs = leagueEvents.mapNotNull { parseIsoMs(it.startTimeIso) }.minOrNull()
            val requiredTtlMs = SharpConsensusEngine.computeKickoffProximityTtlMs(
                earliestCommenceMs = earliestCommenceMs,
                hasInProgressEvent = hasInPlay,
                nowMs = nowMs
            )

            val marketsParam = if (league == SportLeague.TENNIS_ATP || league == SportLeague.TENNIS_WTA) {
                "h2h,spreads,totals"
            } else {
                "h2h,spreads,totals"
            }

            for (sportKey in sportKeys) {
                val cached = sportOddsCache[sportKey]
                val payloadJson: String?
                val payloadFetchedAtMs: Long

                if (cached != null && (nowMs - cached.fetchedAtMs) <= requiredTtlMs) {
                    payloadJson = cached.rawEventsJson
                    payloadFetchedAtMs = cached.fetchedAtMs
                    if (cached.xRemaining != null) latestRemaining = cached.xRemaining
                    if (cached.xUsed != null) latestUsed = cached.xUsed
                } else {
                    // Omit `regions=us` so exact 10 `bookmakers=...` costs strictly 1 region unit
                    val oddsUrl = "https://api.the-odds-api.com/v4/sports/$sportKey/odds" +
                        "?apiKey=$apiKey&bookmakers=${SharpConsensusEngine.TEN_BOOKMAKERS_CSV}" +
                        "&oddsFormat=american&markets=$marketsParam"
                    val res = try {
                        HttpCacheFactory.executeGzipGet(httpClient, oddsUrl)
                    } catch (e: Exception) {
                        Log.w(TAG, "10-book slate fetch failed for $sportKey: ${e.message}")
                        null
                    }
                    if (res?.xRequestsRemaining != null) latestRemaining = res.xRequestsRemaining
                    if (res?.xRequestsUsed != null) latestUsed = res.xRequestsUsed
                    if (res?.xRequestsLast != null && !res.servedFromCache) totalCost += res.xRequestsLast
                    val body = res?.bodyText
                    if (!body.isNullOrBlank() && body.trimStart().startsWith("[")) {
                        val freshTs = System.currentTimeMillis()
                        sportOddsCache[sportKey] = CachedSportOddsPayload(
                            fetchedAtMs = freshTs,
                            rawEventsJson = body,
                            xRemaining = res.xRequestsRemaining,
                            xUsed = res.xRequestsUsed,
                            xLast = res.xRequestsLast
                        )
                        payloadJson = body
                        payloadFetchedAtMs = freshTs
                    } else {
                        payloadJson = cached?.rawEventsJson
                        payloadFetchedAtMs = cached?.fetchedAtMs ?: 0L
                    }
                }

                if (payloadJson.isNullOrBlank()) continue
                val arr = runCatching { JSONArray(payloadJson) }.getOrNull() ?: continue

                for (espnEv in leagueEvents) {
                    if (quotesOut.containsKey(espnEv.eventId)) continue
                    for (i in 0 until arr.length()) {
                        val gameObj = arr.optJSONObject(i) ?: continue
                        val apiHome = gameObj.optString("home_team")
                        val apiAway = gameObj.optString("away_team")
                        val swapped = teamsMatchStatic(espnEv.homeName, espnEv.awayName, apiAway, apiHome)
                        val direct = teamsMatchStatic(espnEv.homeName, espnEv.awayName, apiHome, apiAway)
                        if (!direct && !swapped) continue

                        parseMultiBookEventQuote(
                            game = gameObj,
                            sportKey = sportKey,
                            fetchedAtMs = payloadFetchedAtMs,
                            swapHomeAway = swapped
                        )?.let { parsed ->
                            quotesOut[espnEv.eventId] = parsed
                        }
                        break
                    }
                }
            }
        }

        FanDuelSnipeBatchResult(
            quotesByEspnEventId = quotesOut,
            xRequestsRemaining = latestRemaining,
            xRequestsLastCost = totalCost.takeIf { it > 0 },
            xRequestsUsed = latestUsed
        )
    }

    /**
     * Targeted Single-Event 10-Book Sniper Check:
     * Queries `/v4/sports/{sportKey}/events` (0 credits) then `/events/{id}/odds` across all 10 books
     * (omitting `regions=us` -> 1 region unit).
     */
    suspend fun snipeTargetedEvents(
        targetEvents: List<LiveGameEvent>,
        overrideApiKey: String = ""
    ): FanDuelSnipeBatchResult = withContext(Dispatchers.IO) {
        val apiKey = resolveApiKey(overrideApiKey)
        if (apiKey.isBlank() || targetEvents.isEmpty()) {
            return@withContext FanDuelSnipeBatchResult(emptyMap(), null, null, null)
        }

        val quotesOut = mutableMapOf<String, FanDuelMarketQuote>()
        var latestRemaining: Int? = null
        var latestUsed: Int? = null
        var totalCost = 0
        val nowMs = System.currentTimeMillis()

        val byLeague = targetEvents.distinctBy { it.eventId }.groupBy { it.sport }
        for ((league, leagueEvents) in byLeague) {
            val sportKeys = resolveActiveSportKeys(league, apiKey)
            for (sportKey in sportKeys) {
                val eventsUrl = "https://api.the-odds-api.com/v4/sports/$sportKey/events?apiKey=$apiKey"
                val eventsRes = try {
                    HttpCacheFactory.executeGzipGet(httpClient, eventsUrl)
                } catch (e: Exception) {
                    Log.w(TAG, "Odds API event directory lookup failed for $sportKey: ${e.message}")
                    null
                }
                if (eventsRes?.xRequestsRemaining != null) latestRemaining = eventsRes.xRequestsRemaining
                if (eventsRes?.xRequestsUsed != null) latestUsed = eventsRes.xRequestsUsed
                val eventsArr = eventsRes?.bodyText?.let { runCatching { JSONArray(it) }.getOrNull() } ?: JSONArray()

                for (espnEv in leagueEvents.take(3)) {
                    if (quotesOut.containsKey(espnEv.eventId)) continue
                    var matchedOddsId: String? = null
                    var swapped = false
                    for (i in 0 until eventsArr.length()) {
                        val item = eventsArr.optJSONObject(i) ?: continue
                        val hTeam = item.optString("home_team")
                        val aTeam = item.optString("away_team")
                        if (teamsMatchStatic(espnEv.homeName, espnEv.awayName, hTeam, aTeam)) {
                            matchedOddsId = item.optString("id").takeIf { it.isNotBlank() }
                            swapped = false
                            break
                        } else if (teamsMatchStatic(espnEv.homeName, espnEv.awayName, aTeam, hTeam)) {
                            matchedOddsId = item.optString("id").takeIf { it.isNotBlank() }
                            swapped = true
                            break
                        }
                    }
                    if (matchedOddsId == null) continue

                    val singleOddsUrl = "https://api.the-odds-api.com/v4/sports/$sportKey/events/$matchedOddsId/odds" +
                        "?apiKey=$apiKey&bookmakers=${SharpConsensusEngine.TEN_BOOKMAKERS_CSV}" +
                        "&oddsFormat=american&markets=h2h,spreads,totals"
                    try {
                        val res = HttpCacheFactory.executeGzipGet(httpClient, singleOddsUrl)
                        if (res.xRequestsRemaining != null) latestRemaining = res.xRequestsRemaining
                        if (res.xRequestsUsed != null) latestUsed = res.xRequestsUsed
                        if (res.xRequestsLast != null) totalCost += res.xRequestsLast
                        val body = res.bodyText
                        if (!body.isNullOrBlank()) {
                            parseMultiBookEventQuote(
                                game = JSONObject(body),
                                sportKey = sportKey,
                                fetchedAtMs = nowMs,
                                swapHomeAway = swapped
                            )?.let { quote ->
                                quotesOut[espnEv.eventId] = quote
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Single-event 10-book snipe failed for $matchedOddsId: ${e.message}")
                    }
                }
            }
        }

        FanDuelSnipeBatchResult(
            quotesByEspnEventId = quotesOut,
            xRequestsRemaining = latestRemaining,
            xRequestsLastCost = totalCost.takeIf { it > 0 },
            xRequestsUsed = latestUsed
        )
    }

    /**
     * Tier-2 Quota-Safe Batch Score Resolver (2 Credits per sportKey batch):
     * Calls `/v4/sports/{sportKey}/scores?apiKey=...&daysFrom=3&eventIds={commaSeparatedIds}`
     * (omitting `eventIds` only if caller holds ESPN IDs rather than Odds API UUIDs so a single
     * 2-credit sport batch resolves all completed matches for that sport).
     */
    suspend fun fetchCompletedScoresBatch(
        sportKey: String,
        oddsApiEventIds: List<String> = emptyList(),
        overrideApiKey: String = ""
    ): OddsApiScoresBatchResult = withContext(Dispatchers.IO) {
        val apiKey = resolveApiKey(overrideApiKey)
        if (apiKey.isBlank() || sportKey.isBlank()) {
            return@withContext OddsApiScoresBatchResult(emptyList(), null, null, null)
        }

        // Odds API event IDs are 32-char hex strings; ESPN IDs are numeric
        val validOddsIds = oddsApiEventIds.filter { id ->
            id.length >= 16 && id.any { ch -> ch in 'a'..'f' || ch in 'A'..'F' }
        }.distinct()

        val idsQuery = if (validOddsIds.isNotEmpty()) {
            "&eventIds=${validOddsIds.joinToString(",")}"
        } else {
            ""
        }
        val url = "https://api.the-odds-api.com/v4/sports/$sportKey/scores?apiKey=$apiKey&daysFrom=3$idsQuery"
        try {
            val res = HttpCacheFactory.executeGzipGet(httpClient, url)
            val arr = res.bodyText?.let { runCatching { JSONArray(it) }.getOrNull() } ?: JSONArray()
            val out = mutableListOf<OddsApiCompletedScore>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val completed = item.optBoolean("completed", false)
                if (!completed) continue
                val id = item.optString("id")
                val hTeam = item.optString("home_team")
                val aTeam = item.optString("away_team")
                val scoresArr = item.optJSONArray("scores") ?: continue
                var hScore: Double? = null
                var aScore: Double? = null
                for (s in 0 until scoresArr.length()) {
                    val sObj = scoresArr.optJSONObject(s) ?: continue
                    val sName = sObj.optString("name")
                    val sVal = sObj.optString("score").toDoubleOrNull() ?: continue
                    if (sName.equals(hTeam, ignoreCase = true)) hScore = sVal
                    else if (sName.equals(aTeam, ignoreCase = true)) aScore = sVal
                }
                if (hScore != null && aScore != null) {
                    out += OddsApiCompletedScore(
                        oddsEventId = id,
                        sportKey = sportKey,
                        homeTeam = hTeam,
                        awayTeam = aTeam,
                        homeScore = hScore,
                        awayScore = aScore,
                        completed = true
                    )
                }
            }
            OddsApiScoresBatchResult(
                scores = out,
                xRequestsRemaining = res.xRequestsRemaining,
                xRequestsUsed = res.xRequestsUsed,
                xRequestsLastCost = res.xRequestsLast
            )
        } catch (e: Exception) {
            Log.w(TAG, "Tier-2 Odds API scores batch failed for $sportKey: ${e.message}")
            OddsApiScoresBatchResult(emptyList(), null, null, null)
        }
    }

    /**
     * Manual 1-Credit FanDuel Futures Check (`outrights` market on NBA/NFL Championship).
     */
    suspend fun snipeDepressedFuturesOdds(
        profiles: List<DepressedFutureProfile>,
        overrideApiKey: String = ""
    ): FanDuelFuturesSnipeResult = withContext(Dispatchers.IO) {
        val apiKey = resolveApiKey(overrideApiKey)
        if (apiKey.isBlank() || profiles.isEmpty()) {
            return@withContext FanDuelFuturesSnipeResult(profiles, null, null, null)
        }

        val outrightPrices = mutableMapOf<String, Int>()
        var latestRemaining: Int? = null
        var latestUsed: Int? = null
        var totalCost = 0

        for (league in profiles.map { it.sport }.distinct()) {
            val outrightKey = championshipSportKeyFor(league) ?: continue
            val url = "https://api.the-odds-api.com/v4/sports/$outrightKey/odds" +
                "?apiKey=$apiKey&bookmakers=fanduel&oddsFormat=american&markets=outrights"
            try {
                val res = HttpCacheFactory.executeGzipGet(httpClient, url)
                if (res.xRequestsRemaining != null) latestRemaining = res.xRequestsRemaining
                if (res.xRequestsUsed != null) latestUsed = res.xRequestsUsed
                if (res.xRequestsLast != null) totalCost += res.xRequestsLast
                val arr = res.bodyText?.let { JSONArray(it) } ?: continue
                for (i in 0 until arr.length()) {
                    val ev = arr.optJSONObject(i) ?: continue
                    val bks = ev.optJSONArray("bookmakers") ?: continue
                    for (b in 0 until bks.length()) {
                        val bk = bks.optJSONObject(b) ?: continue
                        if (!bk.optString("key").equals("fanduel", ignoreCase = true)) continue
                        val mkts = bk.optJSONArray("markets") ?: continue
                        for (m in 0 until mkts.length()) {
                            val outcomes = mkts.optJSONObject(m)?.optJSONArray("outcomes") ?: continue
                            for (o in 0 until outcomes.length()) {
                                val out = outcomes.optJSONObject(o) ?: continue
                                val tName = out.optString("name").lowercase(Locale.US)
                                val price = out.optInt("price", 0)
                                if (tName.isNotBlank() && price != 0) {
                                    outrightPrices["${league.name}_$tName"] = price
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Futures outright snipe skipped for ${league.name}: ${e.message}")
            }
        }

        val enriched = profiles.map { prof ->
            val matchEntry = outrightPrices.entries.firstOrNull { (k, _) ->
                k.startsWith("${prof.sport.name}_") &&
                    (k.contains(prof.teamName.lowercase(Locale.US)) ||
                        prof.teamName.lowercase(Locale.US).contains(k.substringAfter("_").substringAfterLast(" ")))
            }
            if (matchEntry != null) {
                prof.copy(sniperVerifiedOdds = "FanDuel Title Odds: ${FanDuelMarketQuote.formatAmerican(matchEntry.value)}")
            } else {
                prof
            }
        }

        FanDuelFuturesSnipeResult(
            updatedProfiles = enriched,
            xRequestsRemaining = latestRemaining,
            xRequestsLastCost = totalCost.takeIf { it > 0 },
            xRequestsUsed = latestUsed
        )
    }

    internal fun parseMultiBookEventQuote(
        game: JSONObject,
        sportKey: String,
        fetchedAtMs: Long,
        swapHomeAway: Boolean = false
    ): FanDuelMarketQuote? {
        val id = game.optString("id", "")
        val rawHome = game.optString("home_team", "")
        val rawAway = game.optString("away_team", "")
        if (rawHome.isBlank() || rawAway.isBlank()) return null

        val homeTeam = if (swapHomeAway) rawAway else rawHome
        val awayTeam = if (swapHomeAway) rawHome else rawAway

        val bookmakers = game.optJSONArray("bookmakers") ?: return null
        if (bookmakers.length() == 0) return null

        val parsedBooks = LinkedHashMap<String, BookmakerMarketPrice>()

        for (b in 0 until bookmakers.length()) {
            val bkObj = bookmakers.optJSONObject(b) ?: continue
            val bkKey = bkObj.optString("key").lowercase(Locale.US).trim()
            if (bkKey.isBlank()) continue
            val bkTitle = bkObj.optString("title").ifBlank { SharpConsensusEngine.displayBookName(bkKey) }
            val markets = bkObj.optJSONArray("markets") ?: continue

            var hSpreadPt: Double? = null
            var hSpreadPrice: Int? = null
            var aSpreadPt: Double? = null
            var aSpreadPrice: Int? = null
            var totalPt: Double? = null
            var overPrice: Int? = null
            var underPrice: Int? = null
            var homeMl: Int? = null
            var awayMl: Int? = null

            for (m in 0 until markets.length()) {
                val mkt = markets.optJSONObject(m) ?: continue
                val mKey = mkt.optString("key")
                val outcomes = mkt.optJSONArray("outcomes") ?: continue
                for (o in 0 until outcomes.length()) {
                    val out = outcomes.optJSONObject(o) ?: continue
                    val name = out.optString("name")
                    val price = out.optInt("price", 0)
                    if (price == 0) continue
                    val point = if (out.has("point") && !out.isNull("point")) out.optDouble("point") else null
                    when (mKey) {
                        "spreads" -> {
                            if (point != null && CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(point) && abs(point) < 60.0) {
                                if (name.equals(homeTeam, ignoreCase = true)) {
                                    hSpreadPt = point
                                    hSpreadPrice = price
                                } else if (name.equals(awayTeam, ignoreCase = true)) {
                                    aSpreadPt = point
                                    aSpreadPrice = price
                                }
                            }
                        }
                        "totals" -> {
                            if (point != null && CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(point) && point > 0.5) {
                                if (name.equals("Over", ignoreCase = true)) {
                                    totalPt = point
                                    overPrice = price
                                } else if (name.equals("Under", ignoreCase = true)) {
                                    if (totalPt == null) totalPt = point
                                    underPrice = price
                                }
                            }
                        }
                        "h2h" -> {
                            if (name.equals(homeTeam, ignoreCase = true)) homeMl = price
                            else if (name.equals(awayTeam, ignoreCase = true)) awayMl = price
                        }
                    }
                }
            }

            parsedBooks[bkKey] = BookmakerMarketPrice(
                bookmakerKey = bkKey,
                bookmakerTitle = bkTitle,
                homeMoneylineOdds = homeMl,
                awayMoneylineOdds = awayMl,
                homeSpreadPoint = hSpreadPt,
                homeSpreadOdds = hSpreadPrice,
                awaySpreadPoint = aSpreadPt,
                awaySpreadOdds = aSpreadPrice,
                totalPoint = totalPt,
                overOdds = overPrice,
                underOdds = underPrice
            )
        }

        if (parsedBooks.isEmpty()) return null

        // Default slip anchor is FanDuel when available; otherwise first Colorado legal book, then sharpest available
        val primaryBook = parsedBooks["fanduel"]
            ?: SharpConsensusEngine.COLORADO_LEGAL_BOOKS.firstNotNullOfOrNull { parsedBooks[it] }
            ?: parsedBooks.values.first()

        val multiQuotes = MultiBookEventQuotes(
            sportKey = sportKey,
            oddsEventId = id,
            fetchedAtEpochMs = fetchedAtMs,
            books = parsedBooks
        )

        return FanDuelMarketQuote(
            oddsEventId = id,
            homeTeam = homeTeam,
            awayTeam = awayTeam,
            homeSpreadPoint = primaryBook.homeSpreadPoint,
            homeSpreadPrice = primaryBook.homeSpreadOdds,
            awaySpreadPoint = primaryBook.awaySpreadPoint,
            awaySpreadPrice = primaryBook.awaySpreadOdds,
            totalPoint = primaryBook.totalPoint,
            overPrice = primaryBook.overOdds,
            underPrice = primaryBook.underOdds,
            homeMoneyline = primaryBook.homeMoneylineOdds,
            awayMoneyline = primaryBook.awayMoneylineOdds,
            multiBookQuotes = multiQuotes
        )
    }

    private fun parseIsoMs(iso: String): Long? {
        if (iso.isBlank()) return null
        return runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()
    }
}
