package com.example.util

import com.example.model.GameState
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Converts ESPN ISO-8601 UTC timestamps into the user's system default timezone
 * (e.g., "3:00 PM MST" or "Thu 11:00 AM PDT") across API 24–36, eliminating
 * hardcoded "EST" / "EDT" strings and cryptic backend status codes.
 */
object LocalTimeFormatter {

    private val isoPatterns = listOf(
        "yyyy-MM-dd'T'HH:mm'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mmX",
        "yyyy-MM-dd'T'HH:mm:ssX"
    )

    private val easternZoneRegex = Regex("\\bE[SD]?T\\b", RegexOption.IGNORE_CASE)

    fun parseIsoToEpochMs(iso: String): Long? {
        val trimmed = iso.trim()
        if (trimmed.isBlank()) return null
        for (pattern in isoPatterns) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val parsed = sdf.parse(trimmed)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        return null
    }

    fun formatKickoffLocal(
        startTimeIso: String,
        nowMs: Long = System.currentTimeMillis(),
        localZone: TimeZone = TimeZone.getDefault()
    ): String {
        val epochMs = parseIsoToEpochMs(startTimeIso) ?: return ""
        return formatEpochLocal(epochMs, nowMs, localZone)
    }

    fun formatEpochLocal(
        epochMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        localZone: TimeZone = TimeZone.getDefault()
    ): String {
        val date = Date(epochMs)
        val nowCal = Calendar.getInstance(localZone).apply { timeInMillis = nowMs }
        val targetCal = Calendar.getInstance(localZone).apply { time = date }

        val sameDay = nowCal.get(Calendar.YEAR) == targetCal.get(Calendar.YEAR) &&
            nowCal.get(Calendar.DAY_OF_YEAR) == targetCal.get(Calendar.DAY_OF_YEAR)

        val timeFormatter = SimpleDateFormat(
            if (sameDay) "h:mm a" else "EEE h:mm a",
            Locale.US
        ).apply {
            timeZone = localZone
        }
        val zoneShort = localZone.getDisplayName(localZone.inDaylightTime(date), TimeZone.SHORT, Locale.US)
        return "${timeFormatter.format(date)} $zoneShort"
    }

    fun formatCleanGameStatus(
        state: GameState,
        rawStatusDetail: String,
        startTimeIso: String,
        period: Int,
        displayClock: String,
        localZone: TimeZone = TimeZone.getDefault()
    ): String {
        return when (state) {
            GameState.POST -> {
                val cleaned = rawStatusDetail
                    .replace("STATUS_FINAL", "Final", ignoreCase = true)
                    .trim()
                if (cleaned.startsWith("Final", ignoreCase = true)) cleaned else "Final"
            }
            GameState.IN -> {
                val cleaned = rawStatusDetail
                    .replace("STATUS_IN_PROGRESS", "Live", ignoreCase = true)
                    .replace(easternZoneRegex, "")
                    .trim()
                when {
                    cleaned.isNotBlank() && !cleaned.equals("In Progress", ignoreCase = true) -> cleaned
                    period > 0 && displayClock.isNotBlank() -> "P$period $displayClock"
                    else -> "Live Now"
                }
            }
            GameState.PRE -> {
                val localKick = formatKickoffLocal(startTimeIso, localZone = localZone)
                if (localKick.isNotBlank()) {
                    localKick
                } else {
                    rawStatusDetail
                        .replace("STATUS_SCHEDULED", "Scheduled", ignoreCase = true)
                        .replace(easternZoneRegex, localZone.getDisplayName(false, TimeZone.SHORT, Locale.US))
                        .trim()
                        .ifBlank { "Upcoming" }
                }
            }
        }
    }
}
