package com.example.worker

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.HttpCacheFactory
import com.example.data.SettingsDataStore
import com.example.data.SyndicateAiPipeline
import com.example.data.local.HistoricalGameEntity
import com.example.data.local.LedgerLegEntry
import com.example.data.local.PredictionSnapshotEntity
import com.example.data.local.ZeroBiasDao
import com.example.data.local.ZeroBiasDatabase
import com.example.domain.LocalWeightCalibrator
import com.example.domain.TokenGovernor
import com.example.model.AiDriveMode
import com.example.model.SportLeague
import com.example.util.LenientJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class GradingRunSummary(
    val gradedSnapshotsCount: Int,
    val settledLedgerSlipsCount: Int,
    val ranArgonAutopsy: Boolean = false
)

class GradingCalibrationWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            com.example.data.AutoSettlementService(applicationContext)
                .runEventDrivenSettlement("WORK_MANAGER_BACKGROUND")
            reconcileAndCalibrateNow(
                context = applicationContext,
                includeRecentCompletedWindow = false,
                allowNightlyArgonAutopsy = true
            )
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Background settlement & autopsy pass deferred: ${e.message}")
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "GradingCalWorker"
        private const val UNIQUE_WORK_NAME = "zerobias_nightly_4am_autopsy_worker"
        private const val FOUR_HOURS_MS = 4L * 3600_000L

        /**
         * Schedules the Nightly 4:00 AM WorkManager Autopsy & CLV Grading loop.
         */
        fun enqueueNightly4AmWork(context: Context) {
            val now = Calendar.getInstance()
            val next4Am = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 4)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (!after(now)) {
                    add(Calendar.DAY_OF_YEAR, 1)
                }
            }
            val initialDelayMs = (next4Am.timeInMillis - now.timeInMillis).coerceAtLeast(60_000L)

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()

            val request = PeriodicWorkRequestBuilder<GradingCalibrationWorker>(
                24, TimeUnit.HOURS
            )
                .setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun enqueuePeriodic12hWork(context: Context) {
            enqueueNightly4AmWork(context)
        }

        /**
         * Reconciles PENDING pre-game snapshots against final ESPN scoreboard or /summary scores,
         * computes signed Closing Line Value (CLV) + Brier scores, settles local ParlayLedgerEntity slips,
         * runs local Huber + L2 weight calibration, and—during Nightly 4 AM runs in FSD/Ludicrous mode—
         * executes 1 daily Argon Autopsy applying bounded (+/- 0.05) weight calibrations.
         */
        suspend fun reconcileAndCalibrateNow(
            context: Context,
            includeRecentCompletedWindow: Boolean = false,
            allowNightlyArgonAutopsy: Boolean = false
        ): GradingRunSummary = withContext(Dispatchers.IO) {
            val dao = ZeroBiasDatabase.getInstance(context).zeroBiasDao()
            val httpClient = HttpCacheFactory.getClient(context)
            val nowMs = System.currentTimeMillis()
            val cutoff = if (includeRecentCompletedWindow) nowMs - 90L * 60_000L else nowMs - FOUR_HOURS_MS

            val pending = dao.getPendingSnapshotsReadyToGrade(cutoff)
            var gradedCount = 0
            val newlyGradedBySport = mutableMapOf<String, MutableList<PredictionSnapshotEntity>>()

            if (pending.isNotEmpty()) {
                val missingBySportDate = mutableMapOf<Pair<String, String>, MutableList<PredictionSnapshotEntity>>()
                val resolvedFinals = mutableMapOf<String, HistoricalGameEntity>()

                for (snap in pending) {
                    val cached = dao.getHistoricalGame(snap.eventId)
                    if (cached != null && cached.isFinal) {
                        resolvedFinals[snap.eventId] = cached
                    } else {
                        val ymd = formatUtcYmd(snap.gameStartEpochMs)
                        missingBySportDate.getOrPut(snap.sport to ymd) { mutableListOf() }.add(snap)
                    }
                }

                for ((key, snapsForDate) in missingBySportDate) {
                    val (sportName, ymd) = key
                    val league = SportLeague.entries.firstOrNull { it.name == sportName } ?: continue
                    val fetched = fetchCompletedScoreboardByDate(httpClient, dao, league, ymd)
                    fetched.forEach { resolvedFinals[it.eventId] = it }

                    // Fallback to direct ESPN /summary?event={id} for any still-missing completed event
                    for (missSnap in snapsForDate) {
                        if (missSnap.eventId !in resolvedFinals) {
                            fetchSingleSummaryFinal(httpClient, dao, league, missSnap.eventId, ymd)?.let {
                                resolvedFinals[it.eventId] = it
                            }
                        }
                    }
                }

                for (snap in pending) {
                    val finalGame = resolvedFinals[snap.eventId] ?: continue
                    val graded = gradeSingleSnapshot(snap, finalGame)
                    dao.updateGradedSnapshot(graded)
                    newlyGradedBySport.getOrPut(graded.sport) { mutableListOf() }.add(graded)

                    val currentWeights = dao.getModelWeights(graded.sport)
                        ?: LocalWeightCalibrator.defaultWeights(graded.sport)
                    val updatedWeights = LocalWeightCalibrator.updateWeightsFromGradedSnapshot(currentWeights, graded)
                    dao.upsertModelWeights(updatedWeights)
                    gradedCount++
                }
            }

            val settledSlips = reconcilePendingLedgerSlips(dao)
            var autopsyExecuted = false

            if (allowNightlyArgonAutopsy && newlyGradedBySport.isNotEmpty()) {
                try {
                    val settings = SettingsDataStore(context).settingsFlow.first()
                    val governor = TokenGovernor(dao)
                    val (effectiveMode, _) = governor.resolveEffectiveModeForRun(settings)
                    if (effectiveMode == AiDriveMode.FSD_SYNDICATE || effectiveMode == AiDriveMode.LUDICROUS) {
                        val pipeline = SyndicateAiPipeline(governor)
                        val todayEpoch = TokenGovernor.currentEpochDay(nowMs)
                        for ((sport, gradedBatch) in newlyGradedBySport) {
                            val curW = dao.getModelWeights(sport) ?: LocalWeightCalibrator.defaultWeights(sport)
                            if (curW.lastAutopsyEpochDay < todayEpoch && gradedBatch.isNotEmpty()) {
                                val calibrated = pipeline.runNightlyArgonAutopsy(
                                    sport = sport,
                                    currentWeights = curW,
                                    gradedBatch = gradedBatch,
                                    driveMode = effectiveMode
                                )
                                dao.upsertModelWeights(calibrated)
                                autopsyExecuted = true
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Nightly Argon autopsy skipped cleanly: ${e.message}")
                }
            }

            GradingRunSummary(
                gradedSnapshotsCount = gradedCount,
                settledLedgerSlipsCount = settledSlips,
                ranArgonAutopsy = autopsyExecuted
            )
        }

        private fun gradeSingleSnapshot(
            snap: PredictionSnapshotEntity,
            finalGame: HistoricalGameEntity
        ): PredictionSnapshotEntity {
            val actualHome = finalGame.homePts
            val actualAway = finalGame.awayPts
            val actualMargin = (actualHome - actualAway).toFloat()
            val actualTotal = (actualHome + actualAway).toFloat()

            val lockSpread = snap.marketSpreadAtLock ?: snap.syntheticSpread
            val spreadDiff = actualMargin + lockSpread
            val spreadOutcome = when {
                abs(spreadDiff) < 0.01f -> "PUSH"
                spreadDiff > 0f -> "HOME_COVER"
                else -> "AWAY_COVER"
            }

            val lockTotal = snap.marketTotalAtLock ?: snap.syntheticTotal
            val totalDiff = actualTotal - lockTotal
            val totalOutcome = when {
                abs(totalDiff) < 0.01f -> "PUSH"
                totalDiff > 0f -> "OVER"
                else -> "UNDER"
            }

            val mlOutcome = when {
                actualHome > actualAway -> "HOME_WIN"
                actualAway > actualHome -> "AWAY_WIN"
                else -> "TIE"
            }

            // Signed Closing Line Value (CLV): positive means our locked pick beat the closing spread!
            val closingSpread = finalGame.closingSpread ?: lockSpread
            val modelLeanedHome = snap.simHomeCoverProb >= 0.5f
            val signedClv = if (modelLeanedHome) {
                lockSpread - closingSpread // e.g., locked -3.5, closed -5.5 -> +2.0 pts CLV
            } else {
                closingSpread - lockSpread // e.g., locked +3.5 (home -3.5), closed +2.0 (home -2.0) -> +1.5 pts CLV
            }

            val homeCoveredNumeric = when (spreadOutcome) {
                "HOME_COVER" -> 1f
                "AWAY_COVER" -> 0f
                else -> 0.5f
            }
            val brier = (snap.simHomeCoverProb - homeCoveredNumeric) * (snap.simHomeCoverProb - homeCoveredNumeric)
            val status = if (spreadOutcome == "PUSH" && totalOutcome == "PUSH") "PUSH_VOID" else "GRADED"

            return snap.copy(
                gradingStatus = status,
                actualHomePts = actualHome,
                actualAwayPts = actualAway,
                spreadOutcome = spreadOutcome,
                totalOutcome = totalOutcome,
                mlOutcome = mlOutcome,
                clvSpreadDelta = signedClv,
                brierScore = brier
            )
        }

        private suspend fun reconcilePendingLedgerSlips(dao: ZeroBiasDao): Int {
            val pendingSlips = dao.getPendingLedgerSlips()
            if (pendingSlips.isEmpty()) return 0
            var settled = 0

            for (slip in pendingSlips) {
                val legs = try {
                    LenientJson.decodeFromString<List<LedgerLegEntry>>(slip.legsJson)
                } catch (_: Exception) {
                    emptyList()
                }
                if (legs.isEmpty()) continue

                val eventIds = legs.map { it.eventId }.distinct()
                val finalsById = dao.getFinalGamesByIds(eventIds).associateBy { it.eventId }
                if (finalsById.size < eventIds.size) continue

                var anyLost = false
                var nonPushWins = 0
                var pushCount = 0

                for (leg in legs) {
                    val g = finalsById[leg.eventId] ?: continue
                    val margin = (g.homePts - g.awayPts).toFloat()
                    val tot = (g.homePts + g.awayPts).toFloat()
                    val line = leg.lineValue

                    val legRes = when (leg.pickSide) {
                        "HOME" -> {
                            val diff = margin + (line ?: 0f)
                            when {
                                abs(diff) < 0.01f -> "PUSH"
                                diff > 0f -> "WIN"
                                else -> "LOSS"
                            }
                        }
                        "AWAY" -> {
                            val diff = -margin + (line ?: 0f)
                            when {
                                abs(diff) < 0.01f -> "PUSH"
                                diff > 0f -> "WIN"
                                else -> "LOSS"
                            }
                        }
                        "OVER" -> {
                            val diff = tot - (line ?: tot)
                            when {
                                abs(diff) < 0.01f -> "PUSH"
                                diff > 0f -> "WIN"
                                else -> "LOSS"
                            }
                        }
                        "UNDER" -> {
                            val diff = (line ?: tot) - tot
                            when {
                                abs(diff) < 0.01f -> "PUSH"
                                diff > 0f -> "WIN"
                                else -> "LOSS"
                            }
                        }
                        else -> "WIN"
                    }

                    when (legRes) {
                        "LOSS" -> anyLost = true
                        "PUSH" -> pushCount++
                        "WIN" -> nonPushWins++
                    }
                }

                val (newStatus, netUnits) = when {
                    anyLost -> "LOST" to -slip.allocatedUnits
                    nonPushWins == 0 && pushCount > 0 -> "PUSH_ADJUSTED" to 0f
                    pushCount > 0 -> {
                        val adjustedMult = Math.pow(1.909, nonPushWins.toDouble()).toFloat()
                        "PUSH_ADJUSTED" to (slip.allocatedUnits * (adjustedMult - 1f))
                    }
                    else -> "WON" to (slip.allocatedUnits * (slip.combinedMultiplier - 1f))
                }

                dao.updateLedgerSlip(
                    slip.copy(
                        slipStatus = newStatus,
                        netProfit = netUnits
                    )
                )
                settled++
            }
            return settled
        }

        private suspend fun fetchCompletedScoreboardByDate(
            httpClient: OkHttpClient,
            dao: ZeroBiasDao,
            league: SportLeague,
            ymd: String
        ): List<HistoricalGameEntity> {
            val base = "https://site.api.espn.com/apis/site/v2/sports/${league.sportPath}/${league.leaguePath}/scoreboard?dates=$ymd"
            val res = HttpCacheFactory.executeGzipGet(httpClient, base)
            val raw = res.bodyText ?: return emptyList()
            val root = JSONObject(raw)
            val events = root.optJSONArray("events") ?: return emptyList()
            val finals = mutableListOf<HistoricalGameEntity>()

            for (i in 0 until events.length()) {
                val ev = events.optJSONObject(i) ?: continue
                val eid = ev.optString("id")
                val comps = ev.optJSONArray("competitions") ?: continue
                val comp = comps.optJSONObject(0) ?: continue
                val state = comp.optJSONObject("status")?.optJSONObject("type")?.optString("state", "") ?: ""
                if (!state.equals("post", ignoreCase = true)) continue

                val competitors = comp.optJSONArray("competitors") ?: continue
                var homeAbbr = ""
                var awayAbbr = ""
                var homePts = 0
                var awayPts = 0
                for (c in 0 until competitors.length()) {
                    val item = competitors.optJSONObject(c) ?: continue
                    val abbr = item.optJSONObject("team")?.optString("abbreviation").orEmpty().uppercase(Locale.US)
                    val pts = item.optString("score", "0").toIntOrNull() ?: 0
                    if (item.optString("homeAway") == "home") {
                        homeAbbr = abbr
                        homePts = pts
                    } else {
                        awayAbbr = abbr
                        awayPts = pts
                    }
                }
                var closingSpread: Float? = null
                var closingTotal: Float? = null
                val oddsObj = comp.optJSONArray("odds")?.optJSONObject(0)
                if (oddsObj != null) {
                    if (oddsObj.has("spread") && !oddsObj.isNull("spread")) {
                        closingSpread = oddsObj.optDouble("spread").toFloat()
                    }
                    if (oddsObj.has("overUnder") && !oddsObj.isNull("overUnder")) {
                        closingTotal = oddsObj.optDouble("overUnder").toFloat()
                    }
                }
                if (eid.isNotBlank() && homeAbbr.isNotBlank() && awayAbbr.isNotBlank()) {
                    finals.add(
                        HistoricalGameEntity(
                            eventId = eid,
                            sport = league.name,
                            seasonYear = ymd.take(4).toIntOrNull() ?: 2026,
                            gameDateYmd = ymd,
                            homeAbbr = homeAbbr,
                            awayAbbr = awayAbbr,
                            homePts = homePts,
                            awayPts = awayPts,
                            closingSpread = closingSpread,
                            closingTotal = closingTotal,
                            isFinal = true
                        )
                    )
                }
            }
            if (finals.isNotEmpty()) {
                dao.insertFinalGamesIgnoreExisting(finals)
            }
            return finals
        }

        private suspend fun fetchSingleSummaryFinal(
            httpClient: OkHttpClient,
            dao: ZeroBiasDao,
            league: SportLeague,
            eventId: String,
            ymd: String
        ): HistoricalGameEntity? {
            return try {
                val res = HttpCacheFactory.executeGzipGet(httpClient, league.summaryUrl(eventId))
                val raw = res.bodyText ?: return null
                val root = JSONObject(raw)
                val comp = root.optJSONObject("header")
                    ?.optJSONArray("competitions")
                    ?.optJSONObject(0) ?: return null
                val state = comp.optJSONObject("status")?.optJSONObject("type")?.optString("state", "").orEmpty()
                if (!state.equals("post", ignoreCase = true)) return null

                val competitors = comp.optJSONArray("competitors") ?: return null
                var homeAbbr = ""
                var awayAbbr = ""
                var homePts = 0
                var awayPts = 0
                for (c in 0 until competitors.length()) {
                    val item = competitors.optJSONObject(c) ?: continue
                    val abbr = item.optJSONObject("team")?.optString("abbreviation").orEmpty().uppercase(Locale.US)
                    val pts = item.optString("score", "0").toIntOrNull() ?: 0
                    if (item.optString("homeAway") == "home") {
                        homeAbbr = abbr
                        homePts = pts
                    } else {
                        awayAbbr = abbr
                        awayPts = pts
                    }
                }
                var closingSpread: Float? = null
                var closingTotal: Float? = null
                val pick = root.optJSONArray("pickcenter")?.optJSONObject(0)
                if (pick != null) {
                    if (pick.has("spread") && !pick.isNull("spread")) {
                        closingSpread = pick.optDouble("spread").toFloat()
                    }
                    if (pick.has("overUnder") && !pick.isNull("overUnder")) {
                        closingTotal = pick.optDouble("overUnder").toFloat()
                    }
                }
                if (homeAbbr.isBlank() || awayAbbr.isBlank()) return null
                val entity = HistoricalGameEntity(
                    eventId = eventId,
                    sport = league.name,
                    seasonYear = ymd.take(4).toIntOrNull() ?: 2026,
                    gameDateYmd = ymd,
                    homeAbbr = homeAbbr,
                    awayAbbr = awayAbbr,
                    homePts = homePts,
                    awayPts = awayPts,
                    closingSpread = closingSpread,
                    closingTotal = closingTotal,
                    isFinal = true
                )
                dao.insertFinalGamesIgnoreExisting(listOf(entity))
                entity
            } catch (_: Exception) {
                null
            }
        }

        private fun formatUtcYmd(epochMs: Long): String {
            val sdf = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("America/New_York")
            }
            return sdf.format(Date(epochMs))
        }
    }
}
