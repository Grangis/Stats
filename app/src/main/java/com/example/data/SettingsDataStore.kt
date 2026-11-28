package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AiDriveMode
import com.example.model.AppSettings
import com.example.model.AutoRefreshInterval
import com.example.model.EngineMode
import com.example.model.SessionSplitConfig
import com.example.model.SportLeague
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.zeroBiasDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "zerobias_edge_settings"
)

class SettingsDataStore(private val context: Context) {

    private object Keys {
        val ENABLED_LEAGUES = stringSetPreferencesKey("enabled_leagues")
        val ENGINE_MODE = stringPreferencesKey("engine_mode")
        val SESSION_SPLIT = stringPreferencesKey("session_split")
        val DAILY_SNIPER_BUDGET = intPreferencesKey("daily_sniper_budget")
        val SNIPER_CREDITS_USED = intPreferencesKey("sniper_credits_used")
        val SNIPER_EPOCH_DAY = longPreferencesKey("sniper_epoch_day")
        val LAST_SNIPER_COST = intPreferencesKey("last_sniper_cost")
        val AUTO_SNIPER_ENABLED = booleanPreferencesKey("auto_sniper_enabled")
        val AUTO_REFRESH_INTERVAL = stringPreferencesKey("auto_refresh_interval")
        val NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        val WIFI_NFL_ARCHIVE_ENABLED = booleanPreferencesKey("wifi_nfl_archive_enabled")
        val ODDS_API_KEY_OVERRIDE = stringPreferencesKey("odds_api_key_override")
        val ODDS_HEADERS_REMAINING = intPreferencesKey("odds_headers_remaining")
        val ODDS_HEADERS_USED = intPreferencesKey("odds_headers_used")
        val ODDS_HEADERS_LAST_COST = intPreferencesKey("odds_headers_last_cost")
        val AI_DRIVE_MODE = stringPreferencesKey("ai_drive_mode")
        val LUDICROUS_EXPIRES_AT_MS = longPreferencesKey("ludicrous_expires_at_ms")
        val MONTHLY_AI_BUDGET_USD = intPreferencesKey("monthly_ai_budget_usd")
        val MANUAL_DRIVE_OVERRIDE = booleanPreferencesKey("manual_drive_override")
        val INCLUDE_UNPRICED_MODEL_LEANS = booleanPreferencesKey("include_unpriced_model_leans")
    }

    private fun currentEpochDay(): Long = System.currentTimeMillis() / 86_400_000L

    val settingsFlow: Flow<AppSettings> = context.zeroBiasDataStore.data.map { prefs ->
        val savedLeagueNames = prefs[Keys.ENABLED_LEAGUES]
        val leagues = if (savedLeagueNames == null) {
            SportLeague.phaseOneDefaults
        } else {
            savedLeagueNames.mapNotNull { name ->
                SportLeague.entries.firstOrNull { it.name == name }
            }.toSet().ifEmpty { SportLeague.phaseOneDefaults }
        }

        val mode = prefs[Keys.ENGINE_MODE]?.let { name ->
            EngineMode.entries.firstOrNull { it.name == name }
        } ?: EngineMode.MIXED_SGC_CROSS

        val split = prefs[Keys.SESSION_SPLIT]?.let { name ->
            SessionSplitConfig.entries.firstOrNull { it.name == name }
        } ?: SessionSplitConfig.DUAL_10U

        val budget = (prefs[Keys.DAILY_SNIPER_BUDGET] ?: 6).coerceIn(2, 15)
        val storedDay = prefs[Keys.SNIPER_EPOCH_DAY] ?: currentEpochDay()
        val usedToday = if (storedDay == currentEpochDay()) {
            (prefs[Keys.SNIPER_CREDITS_USED] ?: 0).coerceAtLeast(0)
        } else {
            0
        }

        val autoRefresh = prefs[Keys.AUTO_REFRESH_INTERVAL]?.let { name ->
            AutoRefreshInterval.entries.firstOrNull { it.name == name }
        } ?: AutoRefreshInterval.OFF

        val nowMs = System.currentTimeMillis()
        val rawDriveMode = prefs[Keys.AI_DRIVE_MODE]?.let { name ->
            AiDriveMode.entries.firstOrNull { it.name == name }
        } ?: AiDriveMode.FSD_SYNDICATE
        val ludExpiry = prefs[Keys.LUDICROUS_EXPIRES_AT_MS] ?: 0L
        val effectiveStoredDrive = if (rawDriveMode == AiDriveMode.LUDICROUS && ludExpiry in 1 until nowMs) {
            AiDriveMode.FSD_SYNDICATE
        } else {
            rawDriveMode
        }

        AppSettings(
            enabledLeagues = leagues,
            engineMode = mode,
            sessionSplit = split,
            dailySniperBudget = budget,
            sniperCreditsUsedToday = usedToday,
            lastSniperRequestCost = prefs[Keys.LAST_SNIPER_COST] ?: 0,
            autoSniperEnabled = prefs[Keys.AUTO_SNIPER_ENABLED] ?: false,
            autoRefreshInterval = autoRefresh,
            notificationsEnabled = prefs[Keys.NOTIFICATIONS_ENABLED] ?: true,
            wifiNflArchiveEnabled = prefs[Keys.WIFI_NFL_ARCHIVE_ENABLED] ?: true,
            oddsApiKeyOverride = prefs[Keys.ODDS_API_KEY_OVERRIDE].orEmpty(),
            oddsApiHeadersRemaining = prefs[Keys.ODDS_HEADERS_REMAINING],
            oddsApiHeadersUsed = prefs[Keys.ODDS_HEADERS_USED],
            oddsApiHeadersLastCost = prefs[Keys.ODDS_HEADERS_LAST_COST],
            aiDriveMode = effectiveStoredDrive,
            ludicrousExpiresAtMs = ludExpiry,
            monthlyAiBudgetUsd = (prefs[Keys.MONTHLY_AI_BUDGET_USD] ?: 30).coerceIn(0, 100),
            manualDriveOverride = prefs[Keys.MANUAL_DRIVE_OVERRIDE] ?: false,
            includeUnpricedModelLeans = prefs[Keys.INCLUDE_UNPRICED_MODEL_LEANS] ?: false
        )
    }

    suspend fun toggleLeague(league: SportLeague) {
        context.zeroBiasDataStore.edit { prefs ->
            val current = prefs[Keys.ENABLED_LEAGUES]?.toMutableSet()
                ?: SportLeague.phaseOneDefaults.map { it.name }.toMutableSet()
            if (league.name in current) {
                if (current.size > 1) current.remove(league.name)
            } else {
                current.add(league.name)
            }
            prefs[Keys.ENABLED_LEAGUES] = current
        }
    }

    suspend fun setEngineMode(mode: EngineMode) {
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.ENGINE_MODE] = mode.name
        }
    }

    suspend fun setSessionSplit(split: SessionSplitConfig) {
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.SESSION_SPLIT] = split.name
        }
    }

    suspend fun setDailySniperBudget(budget: Int) {
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.DAILY_SNIPER_BUDGET] = budget.coerceIn(2, 15)
        }
    }

    suspend fun setAutoSniperEnabled(enabled: Boolean) {
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.AUTO_SNIPER_ENABLED] = enabled
        }
    }

    suspend fun setAutoRefreshInterval(interval: AutoRefreshInterval) {
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.AUTO_REFRESH_INTERVAL] = interval.name
        }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.NOTIFICATIONS_ENABLED] = enabled
        }
    }

    suspend fun setWifiNflArchiveEnabled(enabled: Boolean) {
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.WIFI_NFL_ARCHIVE_ENABLED] = enabled
        }
    }

    suspend fun setOddsApiKeyOverride(apiKey: String) {
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.ODDS_API_KEY_OVERRIDE] = apiKey.trim()
        }
    }

    suspend fun recordOddsApiQuotaHeaders(
        remaining: Int?,
        lastCost: Int?,
        used: Int? = null
    ) {
        context.zeroBiasDataStore.edit { prefs ->
            if (remaining != null) prefs[Keys.ODDS_HEADERS_REMAINING] = remaining
            if (used != null) prefs[Keys.ODDS_HEADERS_USED] = used
            if (lastCost != null) {
                prefs[Keys.ODDS_HEADERS_LAST_COST] = lastCost
                prefs[Keys.LAST_SNIPER_COST] = lastCost
            }
        }
    }

    suspend fun setAiDriveMode(mode: AiDriveMode) {
        val nowMs = System.currentTimeMillis()
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.AI_DRIVE_MODE] = mode.name
            if (mode == AiDriveMode.LUDICROUS) {
                prefs[Keys.LUDICROUS_EXPIRES_AT_MS] = nowMs + 45L * 60_000L // 45-min burst
                prefs[Keys.AUTO_REFRESH_INTERVAL] = AutoRefreshInterval.SECONDS_60.name
                prefs[Keys.AUTO_SNIPER_ENABLED] = true
            } else {
                prefs[Keys.LUDICROUS_EXPIRES_AT_MS] = 0L
            }
        }
    }

    suspend fun revertLudicrousToFsd() {
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.AI_DRIVE_MODE] = AiDriveMode.FSD_SYNDICATE.name
            prefs[Keys.LUDICROUS_EXPIRES_AT_MS] = 0L
            prefs[Keys.AUTO_REFRESH_INTERVAL] = AutoRefreshInterval.OFF.name
        }
    }

    suspend fun setMonthlyAiBudgetUsd(budgetUsd: Int) {
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.MONTHLY_AI_BUDGET_USD] = budgetUsd.coerceIn(0, 100)
        }
    }

    suspend fun setManualDriveOverride(overrideEnabled: Boolean) {
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.MANUAL_DRIVE_OVERRIDE] = overrideEnabled
        }
    }

    suspend fun setIncludeUnpricedModelLeans(enabled: Boolean) {
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.INCLUDE_UNPRICED_MODEL_LEANS] = enabled
        }
    }

    suspend fun consumeSniperCredits(cost: Int): Boolean {
        var success = false
        val today = currentEpochDay()
        context.zeroBiasDataStore.edit { prefs ->
            val budget = (prefs[Keys.DAILY_SNIPER_BUDGET] ?: 6).coerceIn(2, 15)
            val storedDay = prefs[Keys.SNIPER_EPOCH_DAY] ?: today
            val currentUsed = if (storedDay == today) (prefs[Keys.SNIPER_CREDITS_USED] ?: 0) else 0
            if (currentUsed + cost <= budget) {
                prefs[Keys.SNIPER_EPOCH_DAY] = today
                prefs[Keys.SNIPER_CREDITS_USED] = currentUsed + cost
                prefs[Keys.LAST_SNIPER_COST] = cost
                success = true
            }
        }
        return success
    }

    suspend fun refundSniperCredits(cost: Int) {
        val today = currentEpochDay()
        context.zeroBiasDataStore.edit { prefs ->
            val storedDay = prefs[Keys.SNIPER_EPOCH_DAY] ?: today
            if (storedDay == today) {
                val currentUsed = prefs[Keys.SNIPER_CREDITS_USED] ?: 0
                prefs[Keys.SNIPER_CREDITS_USED] = (currentUsed - cost).coerceAtLeast(0)
            }
        }
    }

    suspend fun resetDailySniperUsage() {
        context.zeroBiasDataStore.edit { prefs ->
            prefs[Keys.SNIPER_EPOCH_DAY] = currentEpochDay()
            prefs[Keys.SNIPER_CREDITS_USED] = 0
            prefs[Keys.LAST_SNIPER_COST] = 0
        }
    }
}
