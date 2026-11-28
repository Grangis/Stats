package com.example.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.example.data.local.HistoricalGameEntity
import com.example.data.local.SyncMetadataEntity
import com.example.data.local.TeamSeasonProfileEntity
import com.example.data.local.ZeroBiasDao
import com.example.model.SportLeague
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

object HttpCacheFactory {
    private const val DISK_CACHE_BYTES = 25L * 1024L * 1024L // 25 MB HTTP disk cache

    @Volatile
    private var sharedClient: OkHttpClient? = null

    fun getClient(context: Context): OkHttpClient {
        return sharedClient ?: synchronized(this) {
            sharedClient ?: run {
                val cacheDir = File(context.applicationContext.cacheDir, "zerobias_http_cache")
                OkHttpClient.Builder()
                    .cache(Cache(cacheDir, DISK_CACHE_BYTES))
                    .connectTimeout(12, TimeUnit.SECONDS)
                    .readTimeout(18, TimeUnit.SECONDS)
                    .build()
                    .also { sharedClient = it }
            }
        }
    }

    fun executeGzipGet(
        client: OkHttpClient,
        url: String,
        etag: String? = null,
        lastModified: String? = null
    ): GzipHttpResult {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/csv, */*")
            .header("Accept-Encoding", "gzip")
            .header("User-Agent", "ZeroBiasEdgeAndroid/2.0")
            .get()

        if (!etag.isNullOrBlank()) {
            reqBuilder.header("If-None-Match", etag)
        }
        if (!lastModified.isNullOrBlank()) {
            reqBuilder.header("If-Modified-Since", lastModified)
        }

        val primaryRequest = reqBuilder.build()
        return try {
            executeAndDecode(client, primaryRequest, etag, lastModified)
        } catch (netEx: IOException) {
            // Offline mode fallback: attempt to serve from 25 MB OkHttp disk cache
            val offlineCacheRequest = primaryRequest.newBuilder()
                .cacheControl(CacheControl.FORCE_CACHE)
                .build()
            try {
                executeAndDecode(client, offlineCacheRequest, etag, lastModified)
            } catch (_: Exception) {
                throw netEx
            }
        }
    }

    private fun executeAndDecode(
        client: OkHttpClient,
        request: Request,
        etag: String?,
        lastModified: String?
    ): GzipHttpResult {
        client.newCall(request).execute().use { response ->
            val fromCache = response.cacheResponse != null && response.networkResponse == null
            val remainingHdr = response.header("x-requests-remaining")?.toIntOrNull()
            val usedHdr = response.header("x-requests-used")?.toIntOrNull()
            val lastHdr = response.header("x-requests-last")?.toIntOrNull()
            if (response.code == 304) {
                return GzipHttpResult(
                    statusCode = 304,
                    bodyText = null,
                    etag = response.header("ETag") ?: etag,
                    lastModified = response.header("Last-Modified") ?: lastModified,
                    servedFromCache = true,
                    xRequestsRemaining = remainingHdr,
                    xRequestsUsed = usedHdr,
                    xRequestsLast = lastHdr
                )
            }
            if (!response.isSuccessful) {
                return GzipHttpResult(
                    statusCode = response.code,
                    bodyText = null,
                    etag = etag,
                    lastModified = lastModified,
                    servedFromCache = fromCache,
                    xRequestsRemaining = remainingHdr,
                    xRequestsUsed = usedHdr,
                    xRequestsLast = lastHdr
                )
            }
            val body = response.body ?: return GzipHttpResult(
                statusCode = response.code,
                bodyText = null,
                etag = etag,
                lastModified = lastModified,
                servedFromCache = fromCache,
                xRequestsRemaining = remainingHdr,
                xRequestsUsed = usedHdr,
                xRequestsLast = lastHdr
            )
            val isGzipped = response.header("Content-Encoding")?.equals("gzip", ignoreCase = true) == true
            val text = if (isGzipped) {
                GZIPInputStream(body.byteStream()).bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                body.string()
            }
            return GzipHttpResult(
                statusCode = response.code,
                bodyText = text,
                etag = response.header("ETag"),
                lastModified = response.header("Last-Modified"),
                servedFromCache = fromCache,
                xRequestsRemaining = remainingHdr,
                xRequestsUsed = usedHdr,
                xRequestsLast = lastHdr
            )
        }
    }

    fun isOnUnmeteredWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }
}

data class GzipHttpResult(
    val statusCode: Int,
    val bodyText: String?,
    val etag: String?,
    val lastModified: String?,
    val servedFromCache: Boolean,
    val xRequestsRemaining: Int? = null,
    val xRequestsUsed: Int? = null,
    val xRequestsLast: Int? = null
)

/**
 * Modular Historical Stats interface implemented first for NBA and NFL,
 * structured so NCAAB, NCAAF, MLB, NHL, and Tennis plug into the exact same contract.
 */
interface HistoricalStatsProvider {
    val supportedLeagues: Set<SportLeague>

    suspend fun ensureDeltaSynced(
        league: SportLeague,
        allowWifiArchiveCsv: Boolean = false,
        forceSync: Boolean = false
    )

    suspend fun getTeamProfile(league: SportLeague, teamAbbr: String): TeamSeasonProfileEntity?

    suspend fun getHeadToHeadMarginAdjust(
        league: SportLeague,
        homeAbbr: String,
        awayAbbr: String
    ): Pair<Float, Float> // (homeMarginAdj, totalAdj)
}

class EspnHistoricalStatsAggregator(
    private val context: Context,
    private val dao: ZeroBiasDao,
    private val httpClient: OkHttpClient = HttpCacheFactory.getClient(context)
) : HistoricalStatsProvider {

    companion object {
        private const val TAG = "HistStatsAggregator"
        private const val STANDINGS_TTL_MS = 12L * 3600_000L // 12-hour delta sync
        private const val INJURIES_TTL_MS = 30L * 60_000L    // 30-minute injury hash check
        private const val NFLVERSE_GAMES_CSV_URL =
            "https://raw.githubusercontent.com/nflverse/nfldata/master/data/games.csv"

        private val HIGH_ALTITUDE_TEAMS = mapOf(
            "NBA_DEN" to 2.1f,
            "NBA_UTA" to 1.6f,
            "NFL_DEN" to 1.4f
        )
    }

    override val supportedLeagues: Set<SportLeague> = setOf(SportLeague.NBA, SportLeague.NFL)

    private val syncMutex = Mutex()

    override suspend fun ensureDeltaSynced(
        league: SportLeague,
        allowWifiArchiveCsv: Boolean,
        forceSync: Boolean
    ) = withContext(Dispatchers.IO) {
        if (league !in supportedLeagues) return@withContext

        syncMutex.withLock {
            val now = System.currentTimeMillis()
            val standingsKey = "standings_${league.name}"
            val injuriesKey = "injuries_${league.name}"

            val standingsMeta = dao.getSyncMetadata(standingsKey)
            val injuriesMeta = dao.getSyncMetadata(injuriesKey)

            val needStandings = forceSync ||
                standingsMeta == null ||
                (now - standingsMeta.lastSyncedMs >= STANDINGS_TTL_MS)

            val needInjuries = forceSync ||
                injuriesMeta == null ||
                (now - injuriesMeta.lastSyncedMs >= INJURIES_TTL_MS)

            var injuryMap: Map<String, Pair<String, Float>> = emptyMap()
            if (needInjuries) {
                injuryMap = fetchLeagueInjuryHashes(league)
                dao.upsertSyncMetadata(
                    SyncMetadataEntity(
                        syncKey = injuriesKey,
                        lastSyncedMs = now,
                        apiCallsSavedCount = (injuriesMeta?.apiCallsSavedCount ?: 0)
                    )
                )
            } else {
                dao.upsertSyncMetadata(
                    injuriesMeta!!.copy(apiCallsSavedCount = injuriesMeta.apiCallsSavedCount + 1)
                )
            }

            if (needStandings) {
                syncStandingsAndSchedules(league, injuryMap, now, standingsMeta)
            } else {
                dao.upsertSyncMetadata(
                    standingsMeta!!.copy(apiCallsSavedCount = standingsMeta.apiCallsSavedCount + 1)
                )
                if (injuryMap.isNotEmpty()) {
                    applyInjuryUpdatesOnly(league, injuryMap)
                }
            }

            if (league == SportLeague.NFL && allowWifiArchiveCsv && HttpCacheFactory.isOnUnmeteredWifi(context)) {
                syncNflverseCsvOnWifi(now)
            }
        }
    }

    override suspend fun getTeamProfile(
        league: SportLeague,
        teamAbbr: String
    ): TeamSeasonProfileEntity? = withContext(Dispatchers.IO) {
        dao.getTeamProfile("${league.name}_${teamAbbr.uppercase(Locale.US)}")
    }

    override suspend fun getHeadToHeadMarginAdjust(
        league: SportLeague,
        homeAbbr: String,
        awayAbbr: String
    ): Pair<Float, Float> = withContext(Dispatchers.IO) {
        val h2h = dao.getHeadToHeadGames(league.name, homeAbbr, awayAbbr)
        if (h2h.isEmpty()) return@withContext 0f to 0f

        var marginSum = 0f
        var totalSum = 0f
        h2h.forEach { g ->
            val signedMargin = if (g.homeAbbr.equals(homeAbbr, ignoreCase = true)) {
                (g.homePts - g.awayPts).toFloat()
            } else {
                (g.awayPts - g.homePts).toFloat()
            }
            marginSum += signedMargin
            totalSum += (g.homePts + g.awayPts).toFloat()
        }
        val avgMargin = (marginSum / h2h.size) * 0.12f // Gentle 12% weight on H2H residual
        val baseTotal = if (league == SportLeague.NBA) 225f else 44.5f
        val avgTotalDelta = ((totalSum / h2h.size) - baseTotal) * 0.10f
        avgMargin.coerceIn(-2.5f, 2.5f) to avgTotalDelta.coerceIn(-4.0f, 4.0f)
    }

    private suspend fun syncStandingsAndSchedules(
        league: SportLeague,
        injuryMap: Map<String, Pair<String, Float>>,
        nowMs: Long,
        prevMeta: SyncMetadataEntity?
    ) {
        val standingsUrl = "https://site.api.espn.com/apis/v2/sports/${league.sportPath}/${league.leaguePath}/standings"
        try {
            val res = HttpCacheFactory.executeGzipGet(
                client = httpClient,
                url = standingsUrl,
                etag = prevMeta?.etag,
                lastModified = prevMeta?.lastModified
            )
            if (res.statusCode == 304) {
                dao.upsertSyncMetadata(
                    prevMeta!!.copy(
                        lastSyncedMs = nowMs,
                        apiCallsSavedCount = prevMeta.apiCallsSavedCount + 1
                    )
                )
                return
            }
            val raw = res.bodyText ?: return
            val root = JSONObject(raw)
            val parsedTeams = extractStandingsEntries(root, league)
            if (parsedTeams.isEmpty()) return

            // Cap per-sync team schedule backfill to at most 4 teams so initial slate load stays sub-second
            val currentYear = Calendar.getInstance().get(Calendar.YEAR)
            val teamsNeedingBackfill = parsedTeams.filter { team ->
                team.teamId.isNotBlank() && dao.getTeamFinalGames(league.name, team.abbr, limit = 8).size < 6
            }.take(4)
            for (team in teamsNeedingBackfill) {
                syncTeamScheduleFinals(league, team.teamId, seasonYear = null, fallbackSeasonYear = currentYear)
            }

            // Compute League-Wide Average Points for Opponent-Adjusted Efficiency
            val leagueDefaultPts = if (league == SportLeague.NBA) 113.5f else 22.4f
            val leagueAvgPts = parsedTeams.map { it.avgPointsFor }.filter { it > 1f }
                .takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: leagueDefaultPts

            // Rank net efficiency for Top-Half Buy-Low qualification
            val sortedByNet = parsedTeams.sortedByDescending { it.avgPointsFor - it.avgPointsAgainst }
            val topHalfAbbrs = sortedByNet.take(max(1, sortedByNet.size / 2)).map { it.abbr }.toSet()

            val priorSeasonYear = currentYear - 1
            val profiles = mutableListOf<TeamSeasonProfileEntity>()
            for (team in parsedTeams) {
                val allTeamGames = dao.getTeamFinalGames(league.name, team.abbr, limit = 40)
                val recentGames = allTeamGames.filter { it.seasonYear >= currentYear - 1 }.take(17).ifEmpty { allTeamGames.take(16) }
                val priorGames = allTeamGames.filter { it.seasonYear < currentYear - 1 }

                val scoredList = recentGames.map { g ->
                    if (g.homeAbbr.equals(team.abbr, ignoreCase = true)) g.homePts.toFloat() else g.awayPts.toFloat()
                }
                val allowedList = recentGames.map { g ->
                    if (g.homeAbbr.equals(team.abbr, ignoreCase = true)) g.awayPts.toFloat() else g.homePts.toFloat()
                }
                val priorScoredList = priorGames.map { g ->
                    if (g.homeAbbr.equals(team.abbr, ignoreCase = true)) g.homePts.toFloat() else g.awayPts.toFloat()
                }
                val priorAllowedList = priorGames.map { g ->
                    if (g.homeAbbr.equals(team.abbr, ignoreCase = true)) g.awayPts.toFloat() else g.homePts.toFloat()
                }

                val existing = dao.getTeamProfile("${league.name}_${team.abbr}")
                val seasonScoredRaw = if (team.avgPointsFor > 1f) team.avgPointsFor else {
                    scoredList.takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: leagueAvgPts
                }
                val seasonAllowedRaw = if (team.avgPointsAgainst > 1f) team.avgPointsAgainst else {
                    allowedList.takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: leagueAvgPts
                }

                val priorScored = priorScoredList.takeIf { it.isNotEmpty() }?.average()?.toFloat()
                    ?: existing?.priorSeasonPtsScored ?: seasonScoredRaw
                val priorAllowed = priorAllowedList.takeIf { it.isNotEmpty() }?.average()?.toFloat()
                    ?: existing?.priorSeasonPtsAllowed ?: seasonAllowedRaw

                // Decaying prior-season blend when current season sample is small (< 18 games)
                val sampledCount = max(team.gamesPlayed, recentGames.size)
                val priorDecayWeight = ((18 - sampledCount).coerceAtLeast(0) / 40f).coerceIn(0f, 0.38f)
                val seasonScored = seasonScoredRaw * (1f - priorDecayWeight) + priorScored * priorDecayWeight
                val seasonAllowed = seasonAllowedRaw * (1f - priorDecayWeight) + priorAllowed * priorDecayWeight

                val ewma3S = computeEwma(scoredList.take(3), fallback = seasonScored, alpha = 0.50f)
                val ewma5S = computeEwma(scoredList.take(5), fallback = seasonScored, alpha = 0.38f)
                val ewma10S = computeEwma(scoredList.take(10), fallback = seasonScored, alpha = 0.24f)

                val ewma3A = computeEwma(allowedList.take(3), fallback = seasonAllowed, alpha = 0.50f)
                val ewma5A = computeEwma(allowedList.take(5), fallback = seasonAllowed, alpha = 0.38f)
                val ewma10A = computeEwma(allowedList.take(10), fallback = seasonAllowed, alpha = 0.24f)

                val defaultSigma = if (league == SportLeague.NBA) 11.8f else 9.8f
                val sigma = computeStdDev(scoredList, seasonScored, defaultSigma)
                    .coerceIn(if (league == SportLeague.NBA) 7.5f else 6.5f, if (league == SportLeague.NBA) 17.5f else 15.5f)

                // Opponent-adjusted offensive & defensive rating relative to league mean
                val oppAdjOff = seasonScored - leagueAvgPts
                val oppAdjDef = leagueAvgPts - seasonAllowed // positive = strong defense (allows fewer than avg)

                val baseHomeEdge = if (league == SportLeague.NBA) 2.3f else 1.9f
                val splitDelta = (team.homeWinPct - team.awayWinPct) * (if (league == SportLeague.NBA) 3.0f else 2.4f)
                val homeDelta = (baseHomeEdge + splitDelta).coerceIn(0.5f, 4.5f)
                val altitude = HIGH_ALTITUDE_TEAMS["${league.name}_${team.abbr}"] ?: 0f
                val restPenalty = if (league == SportLeague.NBA) 2.2f else 1.5f

                val inj = injuryMap[team.abbr]

                profiles.add(
                    TeamSeasonProfileEntity(
                        profileKey = "${league.name}_${team.abbr}",
                        sport = league.name,
                        teamId = team.teamId,
                        teamAbbr = team.abbr,
                        teamName = team.name,
                        ewmaL3Scored = ewma3S,
                        ewmaL5Scored = ewma5S,
                        ewmaL10Scored = ewma10S,
                        seasonPtsScored = seasonScored,
                        priorSeasonPtsScored = priorScored,
                        ewmaL3Allowed = ewma3A,
                        ewmaL5Allowed = ewma5A,
                        ewmaL10Allowed = ewma10A,
                        seasonPtsAllowed = seasonAllowed,
                        priorSeasonPtsAllowed = priorAllowed,
                        oppAdjOffEff = oppAdjOff,
                        oppAdjDefEff = oppAdjDef,
                        homeCourtDelta = homeDelta,
                        altitudeBonus = altitude,
                        restPenaltyCurve = restPenalty,
                        scoringSigma = sigma,
                        injuriesHash = inj?.first ?: existing?.injuriesHash.orEmpty(),
                        starterOutPenaltyPts = inj?.second ?: existing?.starterOutPenaltyPts ?: 0f,
                        gamesSampled = sampledCount,
                        isTopHalfEfficiency = team.abbr in topHalfAbbrs,
                        updatedAtMs = nowMs
                    )
                )
            }

            dao.upsertTeamProfiles(profiles)
            dao.upsertSyncMetadata(
                SyncMetadataEntity(
                    syncKey = "standings_${league.name}",
                    etag = res.etag,
                    lastModified = res.lastModified,
                    lastSyncedMs = nowMs,
                    bytesSavedEstimate = (prevMeta?.bytesSavedEstimate ?: 0L) + (if (res.servedFromCache) raw.length.toLong() else 0L),
                    apiCallsSavedCount = (prevMeta?.apiCallsSavedCount ?: 0) + (if (res.servedFromCache) 1 else 0)
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Standings delta sync skipped for ${league.name}: ${e.message}")
        }
    }

    private suspend fun syncTeamScheduleFinals(
        league: SportLeague,
        teamId: String,
        seasonYear: Int?,
        fallbackSeasonYear: Int = Calendar.getInstance().get(Calendar.YEAR)
    ) {
        val baseUrl = "https://site.api.espn.com/apis/site/v2/sports/${league.sportPath}/${league.leaguePath}/teams/$teamId/schedule"
        val url = if (seasonYear != null) "$baseUrl?season=$seasonYear" else baseUrl
        try {
            val res = HttpCacheFactory.executeGzipGet(httpClient, url)
            val raw = res.bodyText ?: return
            val root = JSONObject(raw)
            val events = root.optJSONArray("events") ?: return
            val finals = mutableListOf<HistoricalGameEntity>()

            for (i in 0 until events.length()) {
                val ev = events.optJSONObject(i) ?: continue
                val eid = ev.optString("id")
                if (eid.isBlank()) continue
                // Immutable Final Game Rule: skip if already stored in Room
                if (dao.getHistoricalGame(eid)?.isFinal == true) continue

                val comps = ev.optJSONArray("competitions") ?: continue
                val comp = comps.optJSONObject(0) ?: continue
                val state = comp.optJSONObject("status")?.optJSONObject("type")?.optString("state", "") ?: ""
                if (!state.equals("post", ignoreCase = true)) continue

                val competitors = comp.optJSONArray("competitors") ?: continue
                if (competitors.length() < 2) continue
                var homeAbbr = ""
                var awayAbbr = ""
                var homePts = 0
                var awayPts = 0
                for (c in 0 until competitors.length()) {
                    val item = competitors.optJSONObject(c) ?: continue
                    val abbr = item.optJSONObject("team")?.optString("abbreviation").orEmpty()
                    val scoreObj = item.optJSONObject("score")
                    val pts = scoreObj?.optDouble("value")?.toInt()
                        ?: item.optString("score", "0").toIntOrNull() ?: 0
                    if (item.optString("homeAway") == "home") {
                        homeAbbr = abbr
                        homePts = pts
                    } else {
                        awayAbbr = abbr
                        awayPts = pts
                    }
                }
                if (homeAbbr.isNotBlank() && awayAbbr.isNotBlank() && (homePts > 0 || awayPts > 0)) {
                    val dateIso = ev.optString("date", "")
                    val ymd = dateIso.take(10).replace("-", "")
                    val parsedYear = ymd.take(4).toIntOrNull() ?: seasonYear ?: fallbackSeasonYear
                    val indoor = comp.optJSONObject("venue")?.optBoolean("indoor", !league.defaultOutdoor) ?: !league.defaultOutdoor
                    finals.add(
                        HistoricalGameEntity(
                            eventId = eid,
                            sport = league.name,
                            seasonYear = parsedYear,
                            gameDateYmd = ymd,
                            homeAbbr = homeAbbr.uppercase(Locale.US),
                            awayAbbr = awayAbbr.uppercase(Locale.US),
                            homePts = homePts,
                            awayPts = awayPts,
                            isIndoor = indoor,
                            isFinal = true
                        )
                    )
                }
            }
            if (finals.isNotEmpty()) {
                dao.insertFinalGamesIgnoreExisting(finals)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Schedule delta partial skip team=$teamId: ${e.message}")
        }
    }

    private fun fetchLeagueInjuryHashes(league: SportLeague): Map<String, Pair<String, Float>> {
        val url = "https://site.api.espn.com/apis/site/v2/sports/${league.sportPath}/${league.leaguePath}/injuries"
        return try {
            val res = HttpCacheFactory.executeGzipGet(httpClient, url)
            val raw = res.bodyText ?: return emptyMap()
            val root = JSONObject(raw)
            val teamsArr = root.optJSONArray("injuries") ?: return emptyMap()
            val out = mutableMapOf<String, Pair<String, Float>>()

            for (i in 0 until teamsArr.length()) {
                val tObj = teamsArr.optJSONObject(i) ?: continue
                val abbr = (tObj.optJSONObject("team")?.optString("abbreviation")
                    ?: tObj.optString("displayName").take(3)).uppercase(Locale.US)
                if (abbr.isBlank()) continue
                val list = tObj.optJSONArray("injuries") ?: JSONArray()
                val sb = StringBuilder()
                var outCount = 0
                var doubtfulCount = 0
                for (j in 0 until list.length()) {
                    val item = list.optJSONObject(j) ?: continue
                    val status = item.optString("status", "")
                    val name = item.optJSONObject("athlete")?.optString("shortName").orEmpty()
                    sb.append(name).append(':').append(status).append(';')
                    if (status.contains("Out", ignoreCase = true) || status.contains("Injured Reserve", ignoreCase = true)) {
                        outCount++
                    } else if (status.contains("Doubtful", ignoreCase = true)) {
                        doubtfulCount++
                    }
                }
                val perOutWeight = if (league == SportLeague.NBA) 1.35f else 0.95f
                val penalty = (outCount * perOutWeight + doubtfulCount * 0.65f).coerceAtMost(5.5f)
                out[abbr] = sha1Short(sb.toString()) to penalty
            }
            out
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private suspend fun applyInjuryUpdatesOnly(
        league: SportLeague,
        injuryMap: Map<String, Pair<String, Float>>
    ) {
        val existing = dao.getProfilesBySport(league.name)
        if (existing.isEmpty()) return
        val updated = existing.map { prof ->
            val inj = injuryMap[prof.teamAbbr]
            if (inj != null) {
                prof.copy(
                    injuriesHash = inj.first,
                    starterOutPenaltyPts = inj.second,
                    updatedAtMs = System.currentTimeMillis()
                )
            } else {
                prof
            }
        }
        dao.upsertTeamProfiles(updated)
    }

    /**
     * Optional Wi-Fi-Only NFL Open Historical Archive Sync (nflverse games.csv)
     * Uses ETag / If-Modified-Since and streams line-by-line for the last 3 seasons.
     */
    suspend fun syncNflverseCsvOnWifi(nowMs: Long = System.currentTimeMillis()): Int = withContext(Dispatchers.IO) {
        val syncKey = "nflverse_games_csv"
        val prev = dao.getSyncMetadata(syncKey)
        if (prev != null && nowMs - prev.lastSyncedMs < 24L * 3600_000L) {
            return@withContext 0
        }

        val reqBuilder = Request.Builder()
            .url(NFLVERSE_GAMES_CSV_URL)
            .header("Accept-Encoding", "gzip")
            .header("User-Agent", "ZeroBiasEdgeAndroid/2.0")
            .get()
        prev?.etag?.takeIf { it.isNotBlank() }?.let { reqBuilder.header("If-None-Match", it) }
        prev?.lastModified?.takeIf { it.isNotBlank() }?.let { reqBuilder.header("If-Modified-Since", it) }

        try {
            httpClient.newCall(reqBuilder.build()).execute().use { response ->
                if (response.code == 304) {
                    dao.upsertSyncMetadata(
                        prev!!.copy(
                            lastSyncedMs = nowMs,
                            apiCallsSavedCount = prev.apiCallsSavedCount + 1
                        )
                    )
                    return@withContext 0
                }
                if (!response.isSuccessful) return@withContext 0
                val body = response.body ?: return@withContext 0
                val isGzipped = response.header("Content-Encoding")?.equals("gzip", ignoreCase = true) == true
                val stream = if (isGzipped) GZIPInputStream(body.byteStream()) else body.byteStream()

                val minSeason = Calendar.getInstance().get(Calendar.YEAR) - 3
                val batch = mutableListOf<HistoricalGameEntity>()
                var insertedCount = 0

                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                    val headerLine = reader.readLine() ?: return@use
                    val cols = headerLine.split(",")
                    val idxGameId = cols.indexOf("game_id")
                    val idxSeason = cols.indexOf("season")
                    val idxGameday = cols.indexOf("gameday")
                    val idxAwayTeam = cols.indexOf("away_team")
                    val idxAwayScore = cols.indexOf("away_score")
                    val idxHomeTeam = cols.indexOf("home_team")
                    val idxHomeScore = cols.indexOf("home_score")
                    val idxSpread = cols.indexOf("spread_line")
                    val idxTotal = cols.indexOf("total_line")
                    val idxRoof = cols.indexOf("roof")
                    val idxAwayRest = cols.indexOf("away_rest")
                    val idxHomeRest = cols.indexOf("home_rest")

                    if (idxGameId < 0 || idxSeason < 0 || idxHomeScore < 0 || idxAwayScore < 0) return@use

                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val parts = line!!.split(",")
                        if (parts.size <= maxOf(idxHomeScore, idxAwayScore)) continue
                        val season = parts.getOrNull(idxSeason)?.toIntOrNull() ?: continue
                        if (season < minSeason) continue
                        val homePts = parts.getOrNull(idxHomeScore)?.toIntOrNull() ?: continue
                        val awayPts = parts.getOrNull(idxAwayScore)?.toIntOrNull() ?: continue
                        val gid = "nflv_${parts[idxGameId]}"
                        val roof = parts.getOrNull(idxRoof).orEmpty().lowercase(Locale.US)
                        val indoor = roof == "dome" || roof == "closed"

                        batch.add(
                            HistoricalGameEntity(
                                eventId = gid,
                                sport = SportLeague.NFL.name,
                                seasonYear = season,
                                gameDateYmd = parts.getOrNull(idxGameday).orEmpty().replace("-", ""),
                                homeAbbr = normalizeNflAbbr(parts.getOrNull(idxHomeTeam).orEmpty()),
                                awayAbbr = normalizeNflAbbr(parts.getOrNull(idxAwayTeam).orEmpty()),
                                homePts = homePts,
                                awayPts = awayPts,
                                closingSpread = parts.getOrNull(idxSpread)?.toFloatOrNull(),
                                closingTotal = parts.getOrNull(idxTotal)?.toFloatOrNull(),
                                isIndoor = indoor,
                                restDaysHome = parts.getOrNull(idxHomeRest)?.toIntOrNull() ?: 7,
                                restDaysAway = parts.getOrNull(idxAwayRest)?.toIntOrNull() ?: 7,
                                isFinal = true
                            )
                        )
                        if (batch.size >= 150) {
                            dao.insertFinalGamesIgnoreExisting(batch)
                            insertedCount += batch.size
                            batch.clear()
                        }
                    }
                    if (batch.isNotEmpty()) {
                        dao.insertFinalGamesIgnoreExisting(batch)
                        insertedCount += batch.size
                    }
                }

                dao.upsertSyncMetadata(
                    SyncMetadataEntity(
                        syncKey = syncKey,
                        etag = response.header("ETag"),
                        lastModified = response.header("Last-Modified"),
                        lastSyncedMs = nowMs
                    )
                )
                insertedCount
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "nflverse Wi-Fi sync skipped: ${e.message}")
            0
        }
    }

    internal data class StandingsTeamRow(
        val teamId: String,
        val abbr: String,
        val name: String,
        val gamesPlayed: Int,
        val avgPointsFor: Float,
        val avgPointsAgainst: Float,
        val homeWinPct: Float,
        val awayWinPct: Float
    )

    internal fun extractStandingsEntries(root: JSONObject, league: SportLeague): List<StandingsTeamRow> {
        val entriesOut = mutableListOf<StandingsTeamRow>()

        fun parseStandingsNode(node: JSONObject) {
            val standings = node.optJSONObject("standings")
            val entries = standings?.optJSONArray("entries")
            if (entries != null) {
                for (i in 0 until entries.length()) {
                    val entry = entries.optJSONObject(i) ?: continue
                    val team = entry.optJSONObject("team") ?: continue
                    val teamId = team.optString("id", "")
                    val abbr = team.optString("abbreviation").uppercase(Locale.US)
                    val name = team.optString("displayName").ifBlank { team.optString("shortDisplayName", abbr) }
                    if (abbr.isBlank()) continue

                    val stats = entry.optJSONArray("stats") ?: JSONArray()
                    var gp = 0
                    var wins = 0f
                    var losses = 0f
                    var ties = 0f
                    var pfTotal = 0f
                    var paTotal = 0f
                    var diffTotal = Float.NaN
                    var avgPf = 0f
                    var avgPa = 0f
                    var overallWinPct: Float? = null
                    var homeWinPct = 0.54f
                    var awayWinPct = 0.46f

                    for (s in 0 until stats.length()) {
                        val st = stats.optJSONObject(s) ?: continue
                        val sName = st.optString("name").lowercase(Locale.US)
                        val sVal = st.optDouble("value", Double.NaN)
                        val disp = st.optString("displayValue", "")
                        when (sName) {
                            "gamesplayed" -> if (!sVal.isNaN()) gp = sVal.roundToIntSafe()
                            "wins" -> if (!sVal.isNaN()) wins = sVal.toFloat()
                            "losses" -> if (!sVal.isNaN()) losses = sVal.toFloat()
                            "ties", "otlosses", "overtimelosses" -> if (!sVal.isNaN()) ties += sVal.toFloat()
                            "pointsfor", "goalsfor", "runsfor" -> if (!sVal.isNaN()) pfTotal = sVal.toFloat()
                            "pointsagainst", "goalsagainst", "runsagainst" -> if (!sVal.isNaN()) paTotal = sVal.toFloat()
                            "differential", "pointdifferential", "goaldifferential" -> if (!sVal.isNaN()) diffTotal = sVal.toFloat()
                            "avgpointsfor", "avggoals", "scoringoffense" -> if (!sVal.isNaN()) avgPf = sVal.toFloat()
                            "avgpointsagainst", "avggoalsagainst", "scoringdefense" -> if (!sVal.isNaN()) avgPa = sVal.toFloat()
                            "winpercent" -> if (!sVal.isNaN()) overallWinPct = sVal.toFloat().coerceIn(0.05f, 0.95f)
                            "overall", "total" -> parseRecordGamesAndWinPct(disp)?.let { (recGp, recPct) ->
                                if (gp <= 0) gp = recGp
                                if (overallWinPct == null) overallWinPct = recPct
                            }
                            "home" -> parseRecordWinPct(disp)?.let { homeWinPct = it }
                            "road", "away" -> parseRecordWinPct(disp)?.let { awayWinPct = it }
                        }
                    }

                    val wltGames = (wins + losses + ties).toInt()
                    if (gp <= 0 && wltGames > 0) gp = wltGames
                    if (gp <= 0 && pfTotal > 0f && avgPf > 0f) gp = (pfTotal / avgPf).toInt()

                    if (avgPf <= 0f && pfTotal > 0f && gp > 0) avgPf = pfTotal / gp
                    if (avgPa <= 0f && paTotal > 0f && gp > 0) avgPa = paTotal / gp
                    if (avgPa <= 0f && pfTotal > 0f && !diffTotal.isNaN() && gp > 0) {
                        avgPa = ((pfTotal - diffTotal) / gp).coerceAtLeast(1f)
                    }

                    val leagueMean = if (league == SportLeague.NBA) 113.5f else 22.4f
                    val spreadScale = if (league == SportLeague.NBA) 13.0f else 11.0f
                    val winPctResolved = overallWinPct ?: if (wltGames > 0) {
                        ((wins + 0.5f * ties) / wltGames).coerceIn(0.08f, 0.92f)
                    } else 0.5f

                    if (avgPf <= 0f && gp > 0) {
                        avgPf = leagueMean + (winPctResolved - 0.5f) * spreadScale * 0.55f
                    }
                    if (avgPa <= 0f && gp > 0) {
                        avgPa = leagueMean - (winPctResolved - 0.5f) * spreadScale * 0.55f
                    }

                    entriesOut.add(
                        StandingsTeamRow(
                            teamId = teamId,
                            abbr = abbr,
                            name = name,
                            gamesPlayed = gp,
                            avgPointsFor = avgPf,
                            avgPointsAgainst = avgPa,
                            homeWinPct = homeWinPct,
                            awayWinPct = awayWinPct
                        )
                    )
                }
            }
            val children = node.optJSONArray("children")
            if (children != null) {
                for (c in 0 until children.length()) {
                    children.optJSONObject(c)?.let { parseStandingsNode(it) }
                }
            }
        }

        parseStandingsNode(root)
        return entriesOut.distinctBy { it.abbr }
    }

    private fun Double.roundToIntSafe(): Int = if (this.isNaN() || this.isInfinite()) 0 else kotlin.math.round(this).toInt()

    private fun parseRecordGamesAndWinPct(recordText: String): Pair<Int, Float>? {
        val parts = recordText.split("-").mapNotNull { it.trim().toFloatOrNull() }
        if (parts.size < 2) return null
        val w = parts[0]
        val l = parts[1]
        val t = parts.getOrNull(2) ?: 0f
        val total = w + l + t
        if (total <= 0f) return null
        return total.toInt() to ((w + 0.5f * t) / total).coerceIn(0.08f, 0.92f)
    }

    private fun parseRecordWinPct(recordText: String): Float? {
        val parts = recordText.split("-")
        if (parts.size < 2) return null
        val w = parts[0].trim().toFloatOrNull() ?: return null
        val l = parts[1].trim().toFloatOrNull() ?: return null
        val total = w + l
        return if (total > 0f) (w / total).coerceIn(0.1f, 0.9f) else null
    }

    private fun computeEwma(valuesNewestFirst: List<Float>, fallback: Float, alpha: Float): Float {
        if (valuesNewestFirst.isEmpty()) return fallback
        val chronological = valuesNewestFirst.asReversed()
        var ewma = chronological.first()
        for (i in 1 until chronological.size) {
            ewma = alpha * chronological[i] + (1f - alpha) * ewma
        }
        return ewma
    }

    private fun computeStdDev(values: List<Float>, mean: Float, defaultSigma: Float): Float {
        if (values.size < 4) return defaultSigma
        val variance = values.map { (it - mean) * (it - mean) }.average().toFloat()
        return sqrt(variance.coerceAtLeast(16f))
    }

    private fun normalizeNflAbbr(raw: String): String {
        return when (raw.uppercase(Locale.US)) {
            "LA" -> "LAR"
            "OAK" -> "LV"
            "SD" -> "LAC"
            "STL" -> "LAR"
            else -> raw.uppercase(Locale.US)
        }
    }

    private fun sha1Short(input: String): String {
        if (input.isBlank()) return "clean"
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }
}
