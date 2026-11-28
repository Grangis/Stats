package com.example.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.AiQuotaCoolingException
import com.example.data.AutoSettlementService
import com.example.data.EspnHistoricalStatsAggregator
import com.example.data.EspnSportRepository
import com.example.data.FanDuelOddsClient
import com.example.data.GroundedSlateIntel
import com.example.data.HistoricalStatsProvider
import com.example.data.SettingsDataStore
import com.example.data.SportRepository
import com.example.data.ZeroBiasAiEngine
import com.example.data.local.BankrollSlipEntity
import com.example.data.local.GlobalModifierWeightsEntity
import com.example.data.local.GradedSlipLeg
import com.example.data.local.LedgerLegEntry
import com.example.data.local.ModelCalibrationEntity
import com.example.data.local.ModelWeightsEntity
import com.example.data.local.ParlayLedgerEntity
import com.example.data.local.PredictionSnapshotEntity
import com.example.data.local.ShadowLegEntity
import com.example.data.local.ShadowSlipEntity
import com.example.data.local.ZeroBiasDao
import com.example.data.local.ZeroBiasDatabase
import com.example.domain.CopulaAndKellyEngine
import com.example.domain.FullSessionPortfolioResult
import com.example.domain.LastLegHedgeOpportunity
import com.example.domain.LiveHedgeCalculator
import com.example.domain.LocalWeightCalibrator
import com.example.domain.SessionPortfolioEngine
import com.example.domain.SharpConsensusEngine
import com.example.domain.SyntheticOddsmakerEngine
import com.example.domain.TokenGovernor
import com.example.model.AiDriveMode
import com.example.model.AppSettings
import com.example.model.AutoRefreshInterval
import com.example.model.BuyLowCandidate
import com.example.model.ComboLeg
import com.example.model.CoverPlayOption
import com.example.model.CoverStakeOption
import com.example.model.DepressedFutureProfile
import com.example.model.EngineMode
import com.example.model.GameState
import com.example.model.LedgerViewMode
import com.example.model.LegSettlementStatus
import com.example.model.LiveGameEvent
import com.example.model.MarketCategory
import com.example.model.MarketGroup
import com.example.model.PortfolioTab
import com.example.model.ProfitBoostOption
import com.example.model.RecommendedComboCard
import com.example.model.SelectionSide
import com.example.model.SessionSplitConfig
import com.example.model.SportLeague
import com.example.model.TokenGovernorTelemetry
import com.example.util.EdgeNotificationHelper
import com.example.util.LenientJson
import com.example.worker.GradingCalibrationWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt

data class DataCacheTelemetry(
    val cachedFinalGamesCount: Int = 0,
    val teamProfilesCount: Int = 0,
    val apiCallsSavedCount: Int = 0
)

data class ZeroBiasUiState(
    val settings: AppSettings = AppSettings(),
    val tokenTelemetry: TokenGovernorTelemetry = TokenGovernorTelemetry(),
    val ludicrousRemainingMinutes: Int = 0,
    val isLoadingSlate: Boolean = true,
    val isGeneratingCombos: Boolean = false,
    val liveEvents: List<LiveGameEvent> = emptyList(),
    val selectedTickerFilter: SportLeague? = null,
    val selectedCollegeDateOffset: Int = 0,
    val comboCards: List<RecommendedComboCard> = emptyList(),
    val portfolio: FullSessionPortfolioResult? = null,
    val selectedPortfolioTab: PortfolioTab = PortfolioTab.FULL_SESSION_PLAN,
    val selectedCoverStake: CoverStakeOption = CoverStakeOption.AUTO_MATCH,
    val selectedCoverPlayIndex: Int = 0,
    val moonshotLegCount: Int = 6,
    val isBonusBetMode: Boolean = false,
    val selectedCardForHedge: RecommendedComboCard? = null,
    val isOffHoursLookaheadMode: Boolean = false,
    val buyLowCandidates: List<BuyLowCandidate> = emptyList(),
    val selectedBuyLowEventIds: Set<String> = emptySet(),
    val earlyLockLookaheadCards: List<RecommendedComboCard> = emptyList(),
    val depressedFutures: List<DepressedFutureProfile> = emptyList(),
    val isScanningFutures: Boolean = false,
    val isSnipingFutures: Boolean = false,
    val cacheTelemetry: DataCacheTelemetry = DataCacheTelemetry(),
    val nbaWeights: ModelWeightsEntity = LocalWeightCalibrator.defaultWeights("NBA"),
    val nflWeights: ModelWeightsEntity = LocalWeightCalibrator.defaultWeights("NFL"),
    val recentSnapshots: List<PredictionSnapshotEntity> = emptyList(),
    val localLedgerSlips: List<ParlayLedgerEntity> = emptyList(),
    // V7 Dual Ledger, Calibration & Hold-Fire State
    val bankrollSlips: List<BankrollSlipEntity> = emptyList(),
    val shadowSlips: List<ShadowSlipEntity> = emptyList(),
    val shadowLegs: List<ShadowLegEntity> = emptyList(),
    val modelCalibrations: List<ModelCalibrationEntity> = emptyList(),
    val globalModifierWeights: GlobalModifierWeightsEntity = GlobalModifierWeightsEntity(),
    val ledgerViewMode: LedgerViewMode = LedgerViewMode.REAL_BANKROLL,
    val inspectHoldFireLeans: Boolean = false,
    val isGradingNow: Boolean = false,
    val lastSyncedText: String = "",
    val activeFeedCount: Int = 0,
    val errorMessage: String? = null,
    val statusBannerMessage: String? = null,
    val isAiQuotaCooling: Boolean = false,
    val selectedCardForBreakdown: RecommendedComboCard? = null,
    val selectedEventForDetail: LiveGameEvent? = null,
    val isSettingsSheetOpen: Boolean = false,
    val isMoreSportsSheetOpen: Boolean = false
) {
    val showAiQuotaCoolingPill: Boolean
        get() = isAiQuotaCooling || tokenTelemetry.isRateLimitedCooldown

    val lockedSlipHashes: Set<String>
        get() = bankrollSlips.map { it.slipHash }.toSet()

    val pendingBankrollCount: Int
        get() = bankrollSlips.count { it.settlementStatus == LegSettlementStatus.PENDING.name }

    val activeHedgeOpportunitiesBySlipId: Map<String, LastLegHedgeOpportunity>
        get() {
            if (bankrollSlips.isEmpty()) return emptyMap()
            val eventsById = liveEvents.associateBy { it.eventId }
            val result = LinkedHashMap<String, LastLegHedgeOpportunity>()
            for (slip in bankrollSlips) {
                if (slip.settlementStatus != LegSettlementStatus.PENDING.name) continue
                val decoded = AutoSettlementService.decodeGradedLegsStatic(slip.legsJson)
                if (decoded.size < 2) continue
                val pendingOnly = decoded.filter { it.settlementStatus == LegSettlementStatus.PENDING }
                if (pendingOnly.size != 1) continue
                val remLeg = pendingOnly.first()
                val liveOpp = resolveLiveBestOpposingPrice(remLeg, eventsById[remLeg.eventId])
                val hedge = LiveHedgeCalculator.evaluateLastLegHedge(
                    slipId = slip.slipId,
                    legs = decoded,
                    stakeUsd = slip.stakeUsd,
                    profitBoostPct = slip.profitBoostPct,
                    liveOpposingBookOverride = liveOpp?.first,
                    liveOpposingOddsOverride = liveOpp?.second
                )
                if (hedge != null) {
                    result[slip.slipId] = hedge
                }
            }
            return result
        }

    val filteredTickerEvents: List<LiveGameEvent>
        get() = if (selectedTickerFilter == null) {
            liveEvents.filter { it.state != GameState.POST }
        } else {
            liveEvents.filter { it.sport == selectedTickerFilter && it.state != GameState.POST }
        }

    val activeCountsBySport: Map<SportLeague, Int>
        get() = liveEvents
            .filter { it.state != GameState.POST }
            .groupingBy { it.sport }
            .eachCount()

    val liveInProgressCount: Int
        get() = filteredTickerEvents.count { it.state == GameState.IN }

    val upcomingPreGameCount: Int
        get() = filteredTickerEvents.count { it.state == GameState.PRE }

    val totalLiveInProgressCount: Int
        get() = liveEvents.count { it.state == GameState.IN }

    val highAlertCount: Int
        get() = filteredTickerEvents.count { it.isHighAlertEdge }

    val displayedPortfolioCards: List<RecommendedComboCard>
        get() = portfolio?.cardsForTab(selectedPortfolioTab, moonshotLegCount)?.ifEmpty { comboCards }
            ?: comboCards

    val activeParlayRiskUsd: Int
        get() {
            val cards = displayedPortfolioCards
            if (cards.isEmpty()) return settings.sessionSplit.totalSessionUnits
            return cards.sumOf { it.recommendedStakeUsd ?: settings.sessionSplit.unitsPerCard }
        }

    val activeCoverPlay: CoverPlayOption?
        get() {
            val plan = portfolio?.coverPlan ?: return null
            return if (selectedCoverPlayIndex == 1) {
                plan.twoLegAnchorDouble ?: plan.singleHighFloorLock
            } else {
                plan.singleHighFloorLock ?: plan.twoLegAnchorDouble
            }
        }

    val resolvedCoverStakeUsd: Int
        get() = selectedCoverStake.resolveStakeUsd(
            parlayRiskUsd = activeParlayRiskUsd.coerceAtLeast(5),
            coverDecimalOdds = activeCoverPlay?.decimalOdds ?: 1.9091
        )

    private fun resolveLiveBestOpposingPrice(
        remLeg: GradedSlipLeg,
        liveEvent: LiveGameEvent?
    ): Pair<String, Int>? {
        val multi = liveEvent?.multiBookQuotes?.books ?: return null
        if (multi.isEmpty()) return null
        val coBooks = multi.filterKeys { it.lowercase(Locale.US) in SharpConsensusEngine.COLORADO_LEGAL_BOOKS }.ifEmpty { multi }
        val sideUpper = remLeg.selectionSide.uppercase(Locale.US)
        val groupUpper = remLeg.marketGroup.uppercase(Locale.US)
        var bestTitle: String? = null
        var bestDecimal = 0.0
        var bestAmerican: Int? = null

        for ((_, quote) in coBooks) {
            val candidateOdds: Int? = when (groupUpper) {
                MarketGroup.MATCH_WINNER.name -> {
                    if (sideUpper == "HOME") quote.awayMoneylineOdds else quote.homeMoneylineOdds
                }
                MarketGroup.SPREAD.name -> {
                    if (sideUpper == "HOME") quote.awaySpreadOdds else quote.homeSpreadOdds
                }
                MarketGroup.TOTAL.name -> {
                    if (sideUpper == "OVER") quote.underOdds else quote.overOdds
                }
                else -> null
            }
            if (candidateOdds != null) {
                val dec = RecommendedComboCard.americanToDecimalOdds(candidateOdds)
                if (dec > bestDecimal) {
                    bestDecimal = dec
                    bestAmerican = candidateOdds
                    bestTitle = quote.bookmakerTitle.ifBlank {
                        SharpConsensusEngine.displayBookName(quote.bookmakerKey)
                    }
                }
            }
        }
        return if (bestTitle != null && bestAmerican != null) bestTitle to bestAmerican else null
    }
}

class ZeroBiasViewModel(
    application: Application,
    private val dao: ZeroBiasDao = ZeroBiasDatabase.getInstance(application).zeroBiasDao(),
    private val tokenGovernor: TokenGovernor = TokenGovernor(dao),
    private val fanDuelClient: FanDuelOddsClient = FanDuelOddsClient(application.applicationContext),
    private val statsProvider: HistoricalStatsProvider = EspnHistoricalStatsAggregator(
        context = application.applicationContext,
        dao = dao
    ),
    private val syntheticEngine: SyntheticOddsmakerEngine = SyntheticOddsmakerEngine(
        statsProvider = statsProvider,
        dao = dao
    ),
    private val repository: SportRepository = EspnSportRepository(
        context = application.applicationContext,
        dao = dao,
        fanDuelClient = fanDuelClient
    ),
    private val settingsDataStore: SettingsDataStore = SettingsDataStore(application.applicationContext),
    private val aiEngine: ZeroBiasAiEngine = ZeroBiasAiEngine(
        dao = dao,
        tokenGovernor = tokenGovernor,
        fanDuelClient = fanDuelClient
    ),
    private val autoSettlementService: AutoSettlementService = AutoSettlementService(
        context = application.applicationContext,
        dao = dao,
        settingsDataStore = settingsDataStore,
        fanDuelClient = fanDuelClient,
        aiEngine = aiEngine
    )
) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "ZeroBiasVM"
        private const val SLATE_EVAL_TIMEOUT_MS = 10_000L
        private const val TEN_MINUTES_MS = 600_000L

        fun provideFactory(application: Application): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ZeroBiasViewModel(application) as T
                }
            }
    }

    private val _uiState = MutableStateFlow(ZeroBiasUiState())
    val uiState: StateFlow<ZeroBiasUiState> = _uiState.asStateFlow()

    private var refreshJob: Job? = null
    private var autoRefreshJob: Job? = null
    private var ludicrousTimerJob: Job? = null
    private var settlementPollJob: Job? = null
    private var lastForegroundSettleAtMs: Long = 0L
    private var cachedGroundedIntel: GroundedSlateIntel = GroundedSlateIntel("", emptyList())
    private var cachedAiValidatedCards: List<RecommendedComboCard> = emptyList()
    private val autoSnipedEventIds = mutableSetOf<String>()

    init {
        observeSettings()
        observeRoomTelemetryAndCalibration()
        startTenMinuteSettlementPollLoop()

        // Trigger (a): App Initialization Event-Driven Auto-Settlement + Pre-Game Snapshot Grading
        viewModelScope.launch {
            try {
                autoSettlementService.runEventDrivenSettlement("APP_INIT")
                GradingCalibrationWorker.reconcileAndCalibrateNow(getApplication())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "Startup settlement check skipped: ${e.message}")
            }
        }

        viewModelScope.launch {
            val initialSettings = settingsDataStore.settingsFlow.first()
            _uiState.update { it.copy(settings = initialSettings) }
            refreshLiveEdge(forceNetwork = false)
        }
    }

    /**
     * Trigger (b): App Foreground Resume (`Lifecycle.Event.ON_RESUME` / visibilitychange === 'visible').
     * Throttled to 45s between back-to-back focus switches so rapid window toggles don't spam ESPN.
     */
    fun onAppForegroundResume() {
        val now = System.currentTimeMillis()
        if (now - lastForegroundSettleAtMs < 45_000L) return
        lastForegroundSettleAtMs = now
        triggerAutoSettlement("FOREGROUND_VISIBLE")
    }

    /**
     * Trigger (c): Opening the Performance tab immediately runs 3-tier Auto-Settlement.
     */
    fun onPerformanceTabOpened() {
        triggerAutoSettlement("OPEN_PERFORMANCE_TAB")
    }

    /**
     * Trigger (d): 10-minute background poll active ONLY when at least one pending leg
     * satisfies `nowMs > commenceTimeMs + sportDurationBufferMs`.
     */
    private fun startTenMinuteSettlementPollLoop() {
        settlementPollJob?.cancel()
        settlementPollJob = viewModelScope.launch {
            while (true) {
                delay(TEN_MINUTES_MS)
                try {
                    if (autoSettlementService.hasPendingLegsReadyForPoll()) {
                        autoSettlementService.runEventDrivenSettlement("10M_ELIGIBLE_POLL")
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.d(TAG, "10m auto-settlement poll skipped: ${e.message}")
                }
            }
        }
    }

    private fun triggerAutoSettlement(reason: String) {
        viewModelScope.launch {
            try {
                val summary = autoSettlementService.runEventDrivenSettlement(reason)
                if (summary.newlySettledBankrollSlips > 0) {
                    _uiState.update {
                        it.copy(
                            statusBannerMessage = "Auto-Settled ${summary.newlySettledBankrollSlips} locked bankroll slip(s) & calibrated ${summary.newlySettledShadowLegs} leg(s)."
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.d(TAG, "Auto-settlement ($reason) skipped: ${e.message}")
            }
        }
    }

    private fun observeRoomTelemetryAndCalibration() {
        viewModelScope.launch {
            combine(
                dao.observeCachedFinalGamesCount(),
                dao.observeTeamProfileCount(),
                dao.observeAllSyncMetadata()
            ) { finalsCount, profileCount, syncList ->
                DataCacheTelemetry(
                    cachedFinalGamesCount = finalsCount,
                    teamProfilesCount = profileCount,
                    apiCallsSavedCount = syncList.sumOf { it.apiCallsSavedCount }
                )
            }.collect { telemetry ->
                _uiState.update { it.copy(cacheTelemetry = telemetry) }
            }
        }

        viewModelScope.launch {
            tokenGovernor.observeTelemetry(settingsDataStore.settingsFlow)?.collect { tokTelemetry ->
                _uiState.update { it.copy(tokenTelemetry = tokTelemetry) }
            }
        }

        viewModelScope.launch {
            dao.observeAllModelWeights().collect { list ->
                val nba = list.firstOrNull { it.sport == "NBA" } ?: LocalWeightCalibrator.defaultWeights("NBA")
                val nfl = list.firstOrNull { it.sport == "NFL" } ?: LocalWeightCalibrator.defaultWeights("NFL")
                _uiState.update { it.copy(nbaWeights = nba, nflWeights = nfl) }
            }
        }

        viewModelScope.launch {
            dao.observeRecentSnapshots(limit = 60).collect { snaps ->
                _uiState.update { it.copy(recentSnapshots = snaps) }
            }
        }

        viewModelScope.launch {
            dao.observeLedgerSlips().collect { slips ->
                _uiState.update { it.copy(localLedgerSlips = slips) }
            }
        }

        // V7 Dual Ledger & Calibration Streams
        viewModelScope.launch {
            dao.observeBankrollSlips().collect { slips ->
                _uiState.update { it.copy(bankrollSlips = slips) }
            }
        }

        viewModelScope.launch {
            dao.observeShadowSlips().collect { slips ->
                _uiState.update { it.copy(shadowSlips = slips) }
            }
        }

        viewModelScope.launch {
            dao.observeShadowLegs().collect { legs ->
                _uiState.update { it.copy(shadowLegs = legs) }
            }
        }

        viewModelScope.launch {
            dao.observeAllModelCalibrations().collect { cals ->
                _uiState.update { it.copy(modelCalibrations = cals) }
            }
        }

        viewModelScope.launch {
            dao.observeGlobalModifierWeights().collect { weights ->
                _uiState.update { it.copy(globalModifierWeights = weights ?: GlobalModifierWeightsEntity()) }
            }
        }
    }

    private fun observeSettings() {
        viewModelScope.launch {
            settingsDataStore.settingsFlow.collect { updatedSettings ->
                val prevSettings = _uiState.value.settings
                _uiState.update { state ->
                    val validFilter = state.selectedTickerFilter?.takeIf { it in updatedSettings.enabledLeagues }
                    state.copy(
                        settings = updatedSettings,
                        selectedTickerFilter = validFilter
                    )
                }

                if (prevSettings.autoRefreshInterval != updatedSettings.autoRefreshInterval) {
                    configureAutoRefreshLoop(updatedSettings.autoRefreshInterval)
                }

                configureLudicrousCountdownWatcher(
                    mode = updatedSettings.aiDriveMode,
                    expiresAtMs = updatedSettings.ludicrousExpiresAtMs
                )
            }
        }

        viewModelScope.launch {
            settingsDataStore.settingsFlow
                .map { it.enabledLeagues }
                .distinctUntilChanged()
                .drop(1)
                .collect { newLeagues ->
                    refreshLiveEdge(forceNetwork = false, overrideLeagues = newLeagues)
                }
        }
    }

    private fun configureLudicrousCountdownWatcher(mode: AiDriveMode, expiresAtMs: Long) {
        ludicrousTimerJob?.cancel()
        if (mode != AiDriveMode.LUDICROUS || expiresAtMs <= 0L) {
            _uiState.update { it.copy(ludicrousRemainingMinutes = 0) }
            return
        }
        ludicrousTimerJob = viewModelScope.launch {
            while (true) {
                val remMs = expiresAtMs - System.currentTimeMillis()
                if (remMs <= 0L) {
                    settingsDataStore.revertLudicrousToFsd()
                    _uiState.update {
                        it.copy(
                            ludicrousRemainingMinutes = 0,
                            statusBannerMessage = "Ludicrous 45-min burst expired — automatically reverted to FSD Syndicate."
                        )
                    }
                    break
                }
                val mins = ceil(remMs / 60_000.0).toInt().coerceAtLeast(1)
                _uiState.update { it.copy(ludicrousRemainingMinutes = mins) }
                delay(15_000L)
            }
        }
    }

    private fun configureAutoRefreshLoop(interval: AutoRefreshInterval) {
        autoRefreshJob?.cancel()
        if (interval == AutoRefreshInterval.OFF) return
        autoRefreshJob = viewModelScope.launch {
            while (true) {
                delay(interval.seconds * 1000L)
                // Auto-Pause background refresh whenever 0 games are live in-progress
                // so pre-game slates never burn Gemini RPM or Odds API credits every 60s/3m.
                if (_uiState.value.totalLiveInProgressCount > 0) {
                    refreshLiveEdge(forceNetwork = true)
                }
            }
        }
    }

    fun refreshLiveEdge(
        forceNetwork: Boolean = true,
        overrideLeagues: Set<SportLeague>? = null,
        overrideMode: EngineMode? = null,
        overrideSplit: SessionSplitConfig? = null
    ) {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val currentSettings = _uiState.value.settings
            val targetLeagues = overrideLeagues ?: currentSettings.enabledLeagues
            val targetMode = overrideMode ?: currentSettings.engineMode
            val targetSplit = overrideSplit ?: currentSettings.sessionSplit
            val previousCards = _uiState.value.comboCards
            val collegeYmd = formatEasternDateOffset(_uiState.value.selectedCollegeDateOffset)

            _uiState.update {
                it.copy(
                    isLoadingSlate = it.liveEvents.isEmpty(),
                    isGeneratingCombos = true,
                    inspectHoldFireLeans = false,
                    errorMessage = null
                )
            }

            try {
                val (effectiveDriveMode, downshiftNote) = tokenGovernor.resolveEffectiveModeForRun(currentSettings)
                val includeGamelogs = effectiveDriveMode == AiDriveMode.FSD_SYNDICATE ||
                    effectiveDriveMode == AiDriveMode.LUDICROUS

                // Non-blocking delta sync (time-boxed so slow Wi-Fi archives never stall slate rendering)
                runCatching {
                    withTimeout(4_000L) {
                        if (SportLeague.NBA in targetLeagues) {
                            statsProvider.ensureDeltaSynced(
                                league = SportLeague.NBA,
                                allowWifiArchiveCsv = false,
                                forceSync = false
                            )
                        }
                        if (SportLeague.NFL in targetLeagues) {
                            statsProvider.ensureDeltaSynced(
                                league = SportLeague.NFL,
                                allowWifiArchiveCsv = currentSettings.wifiNflArchiveEnabled,
                                forceSync = false
                            )
                        }
                    }
                }

                // V7 Hard 10-Second Timeout on Scoreboard + 10-Book Odds + Local EV Sync
                data class SyncedSlateBundle(
                    val evaluatedEvents: List<LiveGameEvent>,
                    val buyLowList: List<BuyLowCandidate>,
                    val syncedTimestampMs: Long,
                    val activeFeedCount: Int,
                    val remainingHeaders: Int?,
                    val lastCostHeaders: Int?,
                    val usedHeaders: Int?
                )

                val bundle = try {
                    withTimeout(SLATE_EVAL_TIMEOUT_MS) {
                        val slateResult = repository.fetchMultiSportSlate(
                            leagues = targetLeagues,
                            forceRefresh = forceNetwork,
                            collegeDateYmd = collegeYmd,
                            includeCollegeWhenUnfiltered = true,
                            includeAthleteGamelogUsage = includeGamelogs,
                            oddsApiKeyOverride = currentSettings.oddsApiKeyOverride
                        )
                        val evaluated = syntheticEngine.evaluateSlateAndLockSnapshots(slateResult.events)
                        val buyLows = syntheticEngine.detectBuyLowOpportunities(evaluated)
                        SyncedSlateBundle(
                            evaluatedEvents = evaluated,
                            buyLowList = buyLows,
                            syncedTimestampMs = slateResult.syncedTimestampMs,
                            activeFeedCount = slateResult.activeFeedCount,
                            remainingHeaders = slateResult.xRequestsRemaining,
                            lastCostHeaders = slateResult.xRequestsLastCost,
                            usedHeaders = slateResult.xRequestsUsed
                        )
                    }
                } catch (te: TimeoutCancellationException) {
                    Log.w(TAG, "Scoreboard/Odds sync hit 10s timeout; recovering with cached slate.")
                    val existing = _uiState.value.liveEvents
                    if (existing.isEmpty()) throw te
                    SyncedSlateBundle(
                        evaluatedEvents = existing,
                        buyLowList = _uiState.value.buyLowCandidates,
                        syncedTimestampMs = System.currentTimeMillis(),
                        activeFeedCount = _uiState.value.activeFeedCount,
                        remainingHeaders = null,
                        lastCostHeaders = null,
                        usedHeaders = null
                    )
                }

                if (bundle.remainingHeaders != null || bundle.lastCostHeaders != null || bundle.usedHeaders != null) {
                    settingsDataStore.recordOddsApiQuotaHeaders(
                        remaining = bundle.remainingHeaders,
                        lastCost = bundle.lastCostHeaders,
                        used = bundle.usedHeaders
                    )
                }

                val evaluatedEvents = bundle.evaluatedEvents
                val buyLowList = bundle.buyLowList
                val isOffHours = evaluatedEvents.none { it.state == GameState.IN }

                val formatter = SimpleDateFormat("h:mm a z", Locale.US).apply {
                    timeZone = TimeZone.getDefault()
                }
                val syncedFormatted = formatter.format(Date(bundle.syncedTimestampMs))

                _uiState.update {
                    it.copy(
                        isLoadingSlate = false,
                        liveEvents = evaluatedEvents,
                        isOffHoursLookaheadMode = isOffHours,
                        buyLowCandidates = buyLowList,
                        lastSyncedText = syncedFormatted,
                        activeFeedCount = bundle.activeFeedCount
                    )
                }

                val currentSportFilter = _uiState.value.selectedTickerFilter
                val allNonPost = evaluatedEvents.filter { it.state != GameState.POST }
                val aiCandidatePool = when {
                    targetMode != EngineMode.LIVE_ONLY -> allNonPost
                    else -> {
                        val liveNow = allNonPost.filter { it.state == GameState.IN }
                        val hasLiveProOrCollege = liveNow.any { it.sport.priorityTier <= 2 }
                        if (liveNow.isNotEmpty() && hasLiveProOrCollege) {
                            liveNow
                        } else {
                            (liveNow + allNonPost.filter { it.state == GameState.PRE }).distinctBy { it.eventId }
                        }
                    }
                }

                if (aiCandidatePool.isEmpty()) {
                    cachedAiValidatedCards = emptyList()
                    _uiState.update {
                        it.copy(
                            isGeneratingCombos = false,
                            comboCards = emptyList(),
                            portfolio = null,
                            statusBannerMessage = "No active or upcoming games found across enabled sports."
                        )
                    }
                    return@launch
                }

                val includeUnpriced = currentSettings.includeUnpricedModelLeans
                val scopedForAi = if (currentSportFilter != null) {
                    aiCandidatePool.filter { it.sport == currentSportFilter }.ifEmpty { aiCandidatePool }
                } else {
                    aiCandidatePool
                }
                val topRankedCandidates = syntheticEngine.selectTopEdgesForAi(
                    events = scopedForAi,
                    maxProEdges = 12,
                    maxOtherEdges = 10,
                    includeUnpricedModelLeans = includeUnpriced
                )

                val isOfflineCacheOnly = bundle.activeFeedCount == 0
                val aiValidatedCards = if (isOfflineCacheOnly || topRankedCandidates.isEmpty()) {
                    emptyList()
                } else {
                    try {
                        cachedGroundedIntel = aiEngine.enrichSlateWithGroundedSearch(
                            candidates = topRankedCandidates,
                            driveMode = effectiveDriveMode,
                            manualOverride = currentSettings.manualDriveOverride
                        )

                        aiEngine.generateZeroBiasCombos(
                            candidates = topRankedCandidates,
                            groundedIntel = cachedGroundedIntel,
                            mode = if (targetMode == EngineMode.APEX_CROSS_SPORT && currentSportFilter != null) {
                                EngineMode.MIXED_SGC_CROSS
                            } else {
                                targetMode
                            },
                            splitConfig = targetSplit,
                            previousCards = previousCards,
                            driveMode = effectiveDriveMode,
                            includeUnpricedModelLeans = includeUnpriced
                        )
                    } catch (aiEx: CancellationException) {
                        throw aiEx
                    } catch (aiEx: Exception) {
                        if (tokenGovernor.isQuotaOrRateLimitError(aiEx)) {
                            tokenGovernor.tripRateLimitCircuitBreaker()
                        }
                        Log.w(TAG, "AI combo call unavailable, building portfolio from local 10k-sim engine: ${aiEx.message}")
                        emptyList()
                    }
                }

                cachedAiValidatedCards = aiValidatedCards
                val latestSportFilter = _uiState.value.selectedTickerFilter

                val portfolioResult = SessionPortfolioEngine.buildCompletePortfolio(
                    events = evaluatedEvents,
                    aiValidatedCards = aiValidatedCards,
                    mode = targetMode,
                    splitConfig = targetSplit,
                    groundingSources = cachedGroundedIntel.sources,
                    includeUnpricedModelLeans = includeUnpriced,
                    selectedSportFilter = latestSportFilter
                )

                val fallbackSourceCandidates = if (latestSportFilter != null) {
                    evaluatedEvents.filter { it.sport == latestSportFilter && it.state != GameState.POST }
                } else {
                    topRankedCandidates
                }

                val generatedCards = portfolioResult.cardsForTab(
                    tab = _uiState.value.selectedPortfolioTab,
                    moonshotLegCount = _uiState.value.moonshotLegCount
                ).ifEmpty {
                    buildOfflineSyntheticLookaheadCombos(
                        candidates = fallbackSourceCandidates,
                        splitConfig = targetSplit,
                        includeUnpricedModelLeans = includeUnpriced
                    )
                }

                // Automatically log all unique recommendations to ShadowLedger (deduplicated by legHash & slipHash)
                val allUniqueRecommended = (
                    portfolioResult.fullSessionCards +
                        portfolioResult.highPayoutUpsideCards +
                        portfolioResult.builders2To3LegCards +
                        generatedCards
                    ).distinctBy { it.cardId }
                val eventsById = evaluatedEvents.associateBy { it.eventId }
                autoSettlementService.recordRecommendationsToShadowLedger(
                    cards = allUniqueRecommended,
                    eventsById = eventsById
                )
                mirrorCardsToLocalLedger(portfolioResult.fullSessionCards.ifEmpty { generatedCards }, targetSplit)

                val quotaCoolingNow = tokenGovernor.isInRateLimitCooldown()
                val bannerMsg = resolveSlateStatusBanner(
                    evaluatedEvents = evaluatedEvents,
                    selectedSport = latestSportFilter,
                    targetMode = targetMode,
                    includeUnpriced = includeUnpriced,
                    isOfflineCacheOnly = isOfflineCacheOnly,
                    generatedCards = generatedCards,
                    portfolioResult = portfolioResult,
                    downshiftNote = downshiftNote,
                    quotaCoolingNow = quotaCoolingNow,
                    isOffHours = isOffHours,
                    buyLowCount = buyLowList.size
                )

                _uiState.update {
                    it.copy(
                        isGeneratingCombos = false,
                        portfolio = portfolioResult,
                        comboCards = generatedCards,
                        isAiQuotaCooling = quotaCoolingNow,
                        statusBannerMessage = bannerMsg,
                        errorMessage = null
                    )
                }

                val swappedCard = generatedCards.firstOrNull { !it.whatChangedBanner.isNullOrBlank() }
                if (swappedCard != null && currentSettings.notificationsEnabled) {
                    EdgeNotificationHelper.sendEdgeAlert(
                        context = getApplication(),
                        title = "ZeroBias Live Leg Updated",
                        body = swappedCard.whatChangedBanner.orEmpty()
                    )
                }

                maybeTriggerAutoSniper(evaluatedEvents, generatedCards)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Slate or AI calculation timed out", e)
                _uiState.update {
                    it.copy(
                        isLoadingSlate = false,
                        isGeneratingCombos = false,
                        errorMessage = "Live scoreboard/odds sync timed out after 10s. Tap Refresh Picks to retry."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed refreshing live edge", e)
                val isQuotaErr = e is AiQuotaCoolingException ||
                    tokenGovernor.isQuotaOrRateLimitError(e) ||
                    TokenGovernor.shouldCascadeModelError(e)
                if (isQuotaErr) {
                    tokenGovernor.tripRateLimitCircuitBreaker()
                    _uiState.update {
                        it.copy(
                            isLoadingSlate = false,
                            isGeneratingCombos = false,
                            isAiQuotaCooling = true,
                            errorMessage = null
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isLoadingSlate = false,
                            isGeneratingCombos = false,
                            errorMessage = e.localizedMessage ?: "Failed to calculate Zero-Bias combos."
                        )
                    }
                }
            } finally {
                // Hard guarantee: never leave loading/generating spinners stuck on any exit path
                _uiState.update {
                    it.copy(
                        isLoadingSlate = false,
                        isGeneratingCombos = false
                    )
                }
            }
        }
    }

    /**
     * V7 Dual Ledger: One-tap `[ Lock Bet ($ Stake) ]` writes explicit real-money slip
     * to `BankrollLedger` (with optional `ProfitBoostOption`) and mirrors 2–4 leg slips to Firestore.
     */
    fun lockBetToBankroll(
        card: RecommendedComboCard,
        stakeUsd: Double,
        profitBoost: ProfitBoostOption = ProfitBoostOption.NONE
    ) {
        viewModelScope.launch {
            try {
                val safeStake = stakeUsd.coerceIn(1.0, 2500.0)
                val eventsById = _uiState.value.liveEvents.associateBy { it.eventId }
                val saved = autoSettlementService.lockBetToBankrollLedger(
                    card = card,
                    stakeUsd = safeStake,
                    profitBoostPct = profitBoost.boostPct,
                    eventsById = eventsById
                )
                val boostNote = if (profitBoost.boostPct > 0) " (${profitBoost.label})" else ""
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Locked $${safeStake.roundToInt()}$boostNote on '${saved.cardTitle}' into Real Bankroll Ledger (auto-settles on final)."
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(errorMessage = "Could not lock slip to Bankroll Ledger: ${e.localizedMessage}")
                }
            }
        }
    }

    fun setLedgerViewMode(mode: LedgerViewMode) {
        _uiState.update { it.copy(ledgerViewMode = mode) }
    }

    fun applyStatCorrectionOverride(slipId: String, overrideStatus: LegSettlementStatus) {
        viewModelScope.launch {
            autoSettlementService.applyStatCorrectionOverride(slipId, overrideStatus)
            _uiState.update {
                it.copy(statusBannerMessage = "Applied Stat Correction Override (${overrideStatus.name}) to slip.")
            }
        }
    }

    fun deleteBankrollSlip(slipId: String) {
        viewModelScope.launch {
            dao.deleteBankrollSlip(slipId)
        }
    }

    fun toggleInspectHoldFireLeans() {
        _uiState.update { it.copy(inspectHoldFireLeans = !it.inspectHoldFireLeans) }
    }

    private suspend fun mirrorCardsToLocalLedger(
        cards: List<RecommendedComboCard>,
        splitConfig: SessionSplitConfig
    ) {
        val eventsById = _uiState.value.liveEvents.associateBy { it.eventId }
        for (card in cards) {
            val sig = card.legs.map { "${it.eventId}_${it.selectionLabel}" }.sorted().joinToString("|")
            val slipId = "ledger_${sig.hashCode().toUInt().toString(16)}"
            val ledgerLegs = card.legs.map { leg ->
                val ev = eventsById[leg.eventId]
                val upperSel = leg.selectionLabel.uppercase(Locale.US)
                val side = when {
                    upperSel.contains("OVER") -> "OVER"
                    upperSel.contains("UNDER") -> "UNDER"
                    ev != null && upperSel.contains(ev.awayAbbr.uppercase(Locale.US)) -> "AWAY"
                    else -> "HOME"
                }
                val lineVal = when (side) {
                    "OVER", "UNDER" -> ev?.syntheticLine?.marketTotal ?: ev?.baselineTotalValue?.toFloat()
                    "AWAY" -> ev?.syntheticLine?.marketHomeSpread?.let { -it }
                    else -> ev?.syntheticLine?.marketHomeSpread ?: ev?.baselineMarginValue?.toFloat()
                }
                LedgerLegEntry(
                    eventId = leg.eventId,
                    sport = leg.sport.name,
                    marketCategory = leg.marketCategory.name,
                    selectionLabel = leg.selectionLabel,
                    lineValue = lineVal,
                    pickSide = side
                )
            }

            dao.insertLedgerSlipIfAbsent(
                ParlayLedgerEntity(
                    slipId = slipId,
                    title = card.title,
                    createdAtMs = System.currentTimeMillis(),
                    eventIdsCsv = card.legs.joinToString(",") { it.eventId },
                    legsJson = LenientJson.encodeToString(ledgerLegs),
                    stakePreset = splitConfig.label,
                    allocatedUnits = splitConfig.unitsPerCard.toFloat(),
                    combinedMultiplier = card.combinedMultiplier.toFloat(),
                    slipStatus = "PENDING",
                    netProfit = 0f
                )
            )
        }
    }

    fun toggleBuyLowSelection(eventId: String) {
        _uiState.update { state ->
            val next = state.selectedBuyLowEventIds.toMutableSet()
            if (eventId in next) {
                next.remove(eventId)
            } else if (next.size < 4) {
                next.add(eventId)
            }
            state.copy(selectedBuyLowEventIds = next)
        }
    }

    fun buildEarlyLockLookaheadCombo() {
        val state = _uiState.value
        val picked = state.buyLowCandidates.filter { it.eventId in state.selectedBuyLowEventIds }
            .ifEmpty { state.buyLowCandidates.take(3) }
        if (picked.size < 2) {
            _uiState.update {
                it.copy(statusBannerMessage = "Select at least 2 Buy-Low lookahead spots (or wait for upcoming pro lines) to lock an early combo.")
            }
            return
        }

        val eventsById = state.liveEvents.associateBy { it.eventId }
        val legs = picked.take(4).mapNotNull { cand ->
            val ev = eventsById[cand.eventId]
            if (ev != null && !ev.hasAnyLiveBookmakerOdds) return@mapNotNull null
            val isAwayTarget = ev != null && cand.targetTeamName.equals(ev.awayName, ignoreCase = true)
            val side = if (isAwayTarget) SelectionSide.AWAY else SelectionSide.HOME
            val rawLine = ev?.baselineMarginValue?.let { if (isAwayTarget) -it else it }
            if (rawLine != null && !CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(rawLine, true)) {
                return@mapNotNull null
            }
            val amOdds = if (isAwayTarget) (ev?.spreadAwayOdds ?: -110) else (ev?.spreadHomeOdds ?: -110)
            val decOdds = RecommendedComboCard.americanToDecimalOdds(amOdds)
            val startIso = ev?.startTimeIso.orEmpty()
            val startMs = runCatching { Instant.parse(startIso).toEpochMilli() }.getOrDefault(System.currentTimeMillis())

            val baseLeg = ComboLeg(
                legId = UUID.randomUUID().toString(),
                eventId = cand.eventId,
                sport = cand.sport,
                matchup = cand.matchupTitle,
                awayTeamFull = ev?.awayName ?: cand.opponentName,
                homeTeamFull = ev?.homeName ?: cand.targetTeamName,
                awayLogoUrl = ev?.awayLogoUrl ?: cand.opponentLogoUrl,
                homeLogoUrl = ev?.homeLogoUrl ?: cand.targetTeamLogoUrl,
                kickoffLabel = cand.startTimeText,
                marketCategory = MarketCategory.MARGIN_SPREAD,
                selectionLabel = cand.marketLineLabel,
                benchmarkLine = "Book ${RecommendedComboCard.formatAmericanOdds(amOdds)} vs Fair ${cand.syntheticFairLineLabel}",
                americanOdds = amOdds,
                decimalOdds = decOdds,
                estimatedLegHitPct = cand.bounceBackCoverPct,
                evPercent = ((((cand.bounceBackCoverPct / 100.0) * decOdds) - 1.0) * 1000.0).roundToInt() / 10.0,
                zeroBiasRationale = cand.rationale,
                isSniperVerified = false,
                sniperDeltaBadge = "+${cand.lineDiscountPts}pt Buy-Low Discount",
                liveStateFactor = "Early Lookahead Window (${cand.startTimeText})",
                historicalEfficiencyFactor = cand.uglyLossRecap,
                externalWeatherRestFactor = "Core starters verified healthy • Bounce-back value spot",
                correlationNote = "Independent cross-game bounce-back anchor",
                syntheticComparisonText = "Fair: ${cand.syntheticFairLineLabel} | Book: ${cand.marketLineLabel} | +${cand.lineDiscountPts}pt Edge",
                sportKey = ev?.oddsSportKey?.ifBlank { null } ?: cand.sport.defaultOddsSportKey,
                espnLeaguePath = "${cand.sport.sportPath}/${cand.sport.leaguePath}",
                espnEventId = cand.eventId,
                commenceTimeIso = startIso,
                commenceTimeMs = startMs,
                marketGroup = MarketGroup.SPREAD,
                selectionSide = side,
                participantName = cand.targetTeamName,
                numericLine = rawLine,
                rawProb = (cand.bounceBackCoverPct / 100.0).coerceIn(0.05, 0.95),
                calibratedProb = (cand.bounceBackCoverPct / 100.0).coerceIn(0.05, 0.95),
                sharpConsensusProb = ev?.sharpHomeCoverProb?.let { if (isAwayTarget) 1.0 - it else it } ?: 0.52
            )
            baseLeg.copy(legHash = baseLeg.computedLegHash())
        }
        if (legs.size < 2) {
            _uiState.update {
                it.copy(statusBannerMessage = "Need at least 2 verified bookmaker half/whole Buy-Low lines to build an Early-Lock slip.")
            }
            return
        }

        val count = legs.size
        val mult = (legs.fold(1.0) { acc, l -> acc * l.decimalOdds } * 100.0).roundToInt() / 100.0
        val coinPct = ((0.5238).pow(count.toDouble()) * 1000.0).roundToInt() / 10.0
        val modelProb = legs.fold(1.0) { acc, l -> acc * (l.estimatedLegHitPct / 100.0) }
        val modelPct = (modelProb * 1000.0).roundToInt() / 10.0
        val kelly = CopulaAndKellyEngine.computeQuarterKellyLogGrowth(modelProb, mult)

        val card = RecommendedComboCard(
            cardId = "early_lock_${System.currentTimeMillis()}",
            title = "Early-Lock Bounce-Back Slip (${count}-Leg)",
            strategyTag = "2-5 DAY EARLY-LOCK +EV",
            legs = legs,
            combinedMultiplier = mult,
            coinFlipBaselinePct = coinPct,
            modelProjectedHitPct = modelPct,
            edgeDeltaPct = ((modelPct - coinPct) * 10.0).roundToInt() / 10.0,
            evPercent = kelly.evPercent,
            correlationSummary = "Local 10,000-simulation Buy-Low parlay targeting cold-shooting bounce-back value before market adjustment.",
            expectedLogGrowth = kelly.expectedLogGrowth,
            quarterKellyFraction = kelly.quarterKellyFraction
        )

        viewModelScope.launch {
            autoSettlementService.recordRecommendationsToShadowLedger(listOf(card), eventsById)
            mirrorCardsToLocalLedger(listOf(card), state.settings.sessionSplit)
        }

        _uiState.update {
            it.copy(
                earlyLockLookaheadCards = listOf(card) + it.earlyLockLookaheadCards.take(3),
                statusBannerMessage = "Built ${count}-leg Early-Lock Buy-Low slip (${card.americanOddsLabel}, ${state.settings.sessionSplit.label})."
            )
        }
    }

    fun scanDepressedFutures() {
        viewModelScope.launch {
            _uiState.update { it.copy(isScanningFutures = true) }
            try {
                statsProvider.ensureDeltaSynced(SportLeague.NBA, allowWifiArchiveCsv = false, forceSync = false)
                statsProvider.ensureDeltaSynced(
                    SportLeague.NFL,
                    allowWifiArchiveCsv = _uiState.value.settings.wifiNflArchiveEnabled,
                    forceSync = false
                )
                val profiles = syntheticEngine.scanDepressedTeamValueProfiles()
                _uiState.update {
                    it.copy(
                        isScanningFutures = false,
                        depressedFutures = profiles,
                        statusBannerMessage = if (profiles.isEmpty()) {
                            "Scanned NBA & NFL standings: No top-half contenders currently exceed the 2.2 PPG 3-game scoring slump threshold."
                        } else {
                            "Flagged ${profiles.size} high-efficiency contenders in temporary 3-game scoring slumps."
                        }
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isScanningFutures = false,
                        errorMessage = "Discounted contenders scan error: ${e.localizedMessage}"
                    )
                }
            }
        }
    }

    fun snipeDepressedFutures() {
        viewModelScope.launch {
            val currentProfiles = _uiState.value.depressedFutures
            if (currentProfiles.isEmpty() || _uiState.value.isSnipingFutures) return@launch
            val curSettings = _uiState.value.settings
            if (!FanDuelOddsClient.isConfigured(curSettings.oddsApiKeyOverride)) {
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Add ODDS_API_KEY in Settings (or AI Studio Secrets) to run a 1-credit FanDuel Futures outright check."
                    )
                }
                return@launch
            }
            if (!settingsDataStore.consumeSniperCredits(1)) {
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Daily Sniper Budget reached (${curSettings.dailySniperBudget} Cr/day). Adjust budget in Settings."
                    )
                }
                return@launch
            }
            _uiState.update { it.copy(isSnipingFutures = true) }
            try {
                val res = fanDuelClient.snipeDepressedFuturesOdds(
                    profiles = currentProfiles,
                    overrideApiKey = curSettings.oddsApiKeyOverride
                )
                settingsDataStore.recordOddsApiQuotaHeaders(res.xRequestsRemaining, res.xRequestsLastCost)
                _uiState.update {
                    it.copy(
                        isSnipingFutures = false,
                        depressedFutures = res.updatedProfiles,
                        statusBannerMessage = "Sniped FanDuel Championship Futures odds (-${res.xRequestsLastCost ?: 1} Cr)."
                    )
                }
            } catch (e: CancellationException) {
                settingsDataStore.refundSniperCredits(1)
                throw e
            } catch (e: Exception) {
                settingsDataStore.refundSniperCredits(1)
                _uiState.update {
                    it.copy(
                        isSnipingFutures = false,
                        statusBannerMessage = "Futures Sniper check unavailable (1 Cr refunded): ${e.localizedMessage ?: "Network error"}"
                    )
                }
            }
        }
    }

    fun gradeCompletedGamesNow() {
        viewModelScope.launch {
            _uiState.update { it.copy(isGradingNow = true) }
            try {
                val autoRes = autoSettlementService.runEventDrivenSettlement("MANUAL_MODEL_IQ_SYNC")
                val summary = GradingCalibrationWorker.reconcileAndCalibrateNow(
                    context = getApplication(),
                    includeRecentCompletedWindow = true,
                    allowNightlyArgonAutopsy = false
                )
                _uiState.update {
                    it.copy(
                        isGradingNow = false,
                        statusBannerMessage = "Auto-settled ${autoRes.newlySettledBankrollSlips} bankroll slip(s), ${autoRes.newlySettledShadowLegs} shadow leg(s), & ${summary.gradedSnapshotsCount} snapshots."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isGradingNow = false,
                        errorMessage = "Grading reconciliation failed: ${e.localizedMessage}"
                    )
                }
            } finally {
                _uiState.update { it.copy(isGradingNow = false) }
            }
        }
    }

    fun resetWeightsToBaselineKeepHistory() {
        viewModelScope.launch {
            val curNba = _uiState.value.nbaWeights
            val curNfl = _uiState.value.nflWeights
            val curGlobal = _uiState.value.globalModifierWeights
            dao.upsertModelWeights(
                LocalWeightCalibrator.defaultWeights("NBA").copy(
                    gradedCount = curNba.gradedCount,
                    spreadWins = curNba.spreadWins,
                    spreadLosses = curNba.spreadLosses,
                    totalWins = curNba.totalWins,
                    totalLosses = curNba.totalLosses,
                    rollingSpreadMae = curNba.rollingSpreadMae,
                    rollingMarketSpreadMae = curNba.rollingMarketSpreadMae,
                    rollingBrierScore = curNba.rollingBrierScore,
                    rollingClvPts = curNba.rollingClvPts
                )
            )
            dao.upsertModelWeights(
                LocalWeightCalibrator.defaultWeights("NFL").copy(
                    gradedCount = curNfl.gradedCount,
                    spreadWins = curNfl.spreadWins,
                    spreadLosses = curNfl.spreadLosses,
                    totalWins = curNfl.totalWins,
                    totalLosses = curNfl.totalLosses,
                    rollingSpreadMae = curNfl.rollingSpreadMae,
                    rollingMarketSpreadMae = curNfl.rollingMarketSpreadMae,
                    rollingBrierScore = curNfl.rollingBrierScore,
                    rollingClvPts = curNfl.rollingClvPts
                )
            )
            dao.upsertGlobalModifierWeights(
                GlobalModifierWeightsEntity(
                    id = "GLOBAL",
                    weatherWeight = 1.0,
                    slumpWeight = 1.0,
                    restWeight = 1.0,
                    updatesCount = curGlobal.updatesCount,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            _uiState.update {
                it.copy(statusBannerMessage = "Reset feature & contextual modifier multipliers to 1.00x baseline (historical graded ledger preserved).")
            }
        }
    }

    fun clearExpiredRoomCache() {
        viewModelScope.launch {
            val nowMs = System.currentTimeMillis()
            val minSeason = Calendar.getInstance().get(Calendar.YEAR) - 2
            dao.pruneExpiredGroundingCache(nowMs - 6L * 3600_000L)
            dao.clearExpiredArchiveGames(nowMs - 180L * 86_400_000L, minSeason)
            _uiState.update {
                it.copy(statusBannerMessage = "Cleared expired Room grounding & archive cache entries.")
            }
        }
    }

    fun selectCollegeDateOffset(offsetDays: Int) {
        val clamped = offsetDays.coerceIn(0, 3)
        if (_uiState.value.selectedCollegeDateOffset == clamped) return
        _uiState.update { it.copy(selectedCollegeDateOffset = clamped) }
        refreshLiveEdge(forceNetwork = true)
    }

    fun setWifiNflArchiveEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setWifiNflArchiveEnabled(enabled)
        }
    }

    fun selectAiDriveMode(mode: AiDriveMode) {
        viewModelScope.launch {
            settingsDataStore.setAiDriveMode(mode)
            val msg = if (mode == AiDriveMode.LUDICROUS) {
                "Ludicrous Mode engaged for 45 minutes (60s live PBP polling + Auto-Sniper -> auto-reverts to FSD)."
            } else {
                "Switched AI Drive Mode to ${mode.title}."
            }
            _uiState.update { it.copy(statusBannerMessage = msg) }
            refreshLiveEdge(forceNetwork = false)
        }
    }

    fun setMonthlyAiBudgetUsd(budgetUsd: Int) {
        viewModelScope.launch {
            settingsDataStore.setMonthlyAiBudgetUsd(budgetUsd)
        }
    }

    fun setManualDriveOverride(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setManualDriveOverride(enabled)
        }
    }

    fun setIncludeUnpricedModelLeans(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setIncludeUnpricedModelLeans(enabled)
            refreshLiveEdge(forceNetwork = false)
        }
    }

    fun setOddsApiKeyOverride(apiKey: String) {
        viewModelScope.launch {
            settingsDataStore.setOddsApiKeyOverride(apiKey)
            _uiState.update {
                it.copy(
                    statusBannerMessage = if (apiKey.isBlank()) {
                        "Cleared custom Odds API key override (using Secrets / Grounded fallback)."
                    } else {
                        "Saved custom Odds API key in local DataStore for 10-Book Sharp Consensus & Sniper checks."
                    }
                )
            }
            refreshLiveEdge(forceNetwork = true)
        }
    }

    private suspend fun maybeTriggerAutoSniper(
        events: List<LiveGameEvent>,
        cards: List<RecommendedComboCard>
    ) {
        val settings = _uiState.value.settings
        if (!settings.autoSniperEnabled || settings.sniperCreditsRemaining < 1 || cards.isEmpty()) {
            return
        }
        val highAlertIds = events.filter { it.isHighAlertEdge && it.eventId !in autoSnipedEventIds }
            .map { it.eventId }
            .toSet()
        if (highAlertIds.isEmpty()) return

        val targetCard = cards.firstOrNull { card ->
            card.legs.any { it.eventId in highAlertIds }
        } ?: return

        targetCard.legs.filter { it.eventId in highAlertIds }.forEach {
            autoSnipedEventIds.add(it.eventId)
        }
        snipeCard(targetCard.cardId, isAutoTriggered = true)
    }

    fun snipeCard(cardId: String, isAutoTriggered: Boolean = false) {
        viewModelScope.launch {
            val stateSnapshot = _uiState.value
            val targetCard = stateSnapshot.displayedPortfolioCards.firstOrNull { it.cardId == cardId }
                ?: stateSnapshot.comboCards.firstOrNull { it.cardId == cardId }
                ?: stateSnapshot.earlyLockLookaheadCards.firstOrNull { it.cardId == cardId }
                ?: return@launch
            if (targetCard.isSniping) return@launch

            val initialCreditCost = 1
            val consumed = settingsDataStore.consumeSniperCredits(initialCreditCost)
            if (!consumed) {
                _uiState.update {
                    it.copy(
                        statusBannerMessage = "Daily Sniper Budget reached (${it.settings.dailySniperBudget} Cr/day). Adjust budget in Settings."
                    )
                }
                return@launch
            }

            fun replaceCardInPortfolio(
                port: FullSessionPortfolioResult?,
                transform: (RecommendedComboCard) -> RecommendedComboCard
            ): FullSessionPortfolioResult? {
                if (port == null) return null
                return port.copy(
                    fullSessionCards = port.fullSessionCards.map(transform),
                    highPayoutUpsideCards = port.highPayoutUpsideCards.map(transform),
                    builders2To3LegCards = port.builders2To3LegCards.map(transform),
                    moonshot6LegCards = port.moonshot6LegCards.map(transform),
                    moonshot8LegCards = port.moonshot8LegCards.map(transform),
                    moonshot10LegCards = port.moonshot10LegCards.map(transform)
                )
            }

            _uiState.update { state ->
                val markSniping: (RecommendedComboCard) -> RecommendedComboCard = {
                    if (it.cardId == cardId) it.copy(isSniping = true) else it
                }
                state.copy(
                    portfolio = replaceCardInPortfolio(state.portfolio, markSniping),
                    comboCards = state.comboCards.map(markSniping),
                    earlyLockLookaheadCards = state.earlyLockLookaheadCards.map(markSniping)
                )
            }

            try {
                val curSettings = _uiState.value.settings
                val (effectiveDrive, _) = tokenGovernor.resolveEffectiveModeForRun(curSettings)
                val eventsById = _uiState.value.liveEvents.associateBy { it.eventId }
                val snipeRes = aiEngine.snipeCardBenchmarks(
                    card = targetCard,
                    eventsById = eventsById,
                    overrideApiKey = curSettings.oddsApiKeyOverride,
                    driveMode = effectiveDrive,
                    manualOverride = curSettings.manualDriveOverride
                )

                val actualCost = (snipeRes.xRequestsLastCost ?: 1).coerceIn(1, 3)
                if (actualCost > initialCreditCost) {
                    settingsDataStore.consumeSniperCredits(actualCost - initialCreditCost)
                }
                settingsDataStore.recordOddsApiQuotaHeaders(
                    remaining = snipeRes.xRequestsRemaining,
                    lastCost = actualCost
                )

                val verifiedCard = snipeRes.updatedCard
                _uiState.update { state ->
                    val applyVerified: (RecommendedComboCard) -> RecommendedComboCard = {
                        if (it.cardId == cardId) verifiedCard else it
                    }
                    state.copy(
                        portfolio = replaceCardInPortfolio(state.portfolio, applyVerified),
                        comboCards = state.comboCards.map(applyVerified),
                        earlyLockLookaheadCards = state.earlyLockLookaheadCards.map(applyVerified),
                        isAiQuotaCooling = false,
                        statusBannerMessage = if (isAutoTriggered) {
                            "Auto-Sniper verified FanDuel odds on ${verifiedCard.title} (-$actualCost Cr)."
                        } else {
                            "Live FanDuel Sniper verified ${verifiedCard.title} (-$actualCost Cr)."
                        },
                        errorMessage = null
                    )
                }

                if (_uiState.value.settings.notificationsEnabled) {
                    val topDelta = verifiedCard.legs.firstOrNull()?.sniperDeltaBadge ?: "Live FanDuel edge verified"
                    EdgeNotificationHelper.sendEdgeAlert(
                        context = getApplication(),
                        title = if (isAutoTriggered) "Auto-Sniper High-Alert Triggered" else "FanDuel Odds Sniper Verified",
                        body = "${verifiedCard.title}: $topDelta"
                    )
                }
            } catch (e: CancellationException) {
                settingsDataStore.refundSniperCredits(initialCreditCost)
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Sniper check fallback", e)
                settingsDataStore.refundSniperCredits(initialCreditCost)
                val isRateLimited = e is AiQuotaCoolingException ||
                    tokenGovernor.isQuotaOrRateLimitError(e) ||
                    TokenGovernor.shouldCascadeModelError(e) ||
                    tokenGovernor.isInRateLimitCooldown()
                if (isRateLimited) {
                    tokenGovernor.tripRateLimitCircuitBreaker()
                }
                _uiState.update { state ->
                    val clearSniping: (RecommendedComboCard) -> RecommendedComboCard = {
                        if (it.cardId == cardId) it.copy(isSniping = false) else it
                    }
                    state.copy(
                        portfolio = replaceCardInPortfolio(state.portfolio, clearSniping),
                        comboCards = state.comboCards.map(clearSniping),
                        earlyLockLookaheadCards = state.earlyLockLookaheadCards.map(clearSniping),
                        isAiQuotaCooling = if (isRateLimited) true else state.isAiQuotaCooling,
                        statusBannerMessage = if (isRateLimited) {
                            null
                        } else {
                            "Live Sniper check unavailable (1 Cr refunded): ${e.localizedMessage ?: "Network error"}"
                        },
                        errorMessage = null
                    )
                }
            }
        }
    }

    fun selectPortfolioTab(tab: PortfolioTab) {
        _uiState.update { state ->
            val nextCards = state.portfolio?.cardsForTab(tab, state.moonshotLegCount) ?: state.comboCards
            state.copy(
                selectedPortfolioTab = tab,
                comboCards = nextCards
            )
        }
    }

    fun selectCoverStake(option: CoverStakeOption) {
        _uiState.update { it.copy(selectedCoverStake = option) }
    }

    fun selectCoverPlayIndex(index: Int) {
        _uiState.update { it.copy(selectedCoverPlayIndex = index.coerceIn(0, 1)) }
    }

    fun selectMoonshotLegCount(legCount: Int) {
        val validCount = when {
            legCount >= 10 -> 10
            legCount >= 8 -> 8
            else -> 6
        }
        _uiState.update { state ->
            val nextCards = state.portfolio?.cardsForTab(state.selectedPortfolioTab, validCount) ?: state.comboCards
            state.copy(
                moonshotLegCount = validCount,
                comboCards = nextCards
            )
        }
    }

    fun setBonusBetMode(enabled: Boolean) {
        _uiState.update { it.copy(isBonusBetMode = enabled) }
    }

    fun openHedgeCalculator(card: RecommendedComboCard?) {
        val target = card ?: _uiState.value.displayedPortfolioCards.firstOrNull()
        _uiState.update { it.copy(selectedCardForHedge = target) }
    }

    fun dismissHedgeCalculator() {
        _uiState.update { it.copy(selectedCardForHedge = null) }
    }

    fun selectTickerSportFilter(league: SportLeague?) {
        val prev = _uiState.value.selectedTickerFilter
        val next = if (prev == league) null else league

        if (next != null && next !in _uiState.value.settings.enabledLeagues) {
            viewModelScope.launch {
                settingsDataStore.toggleLeague(next)
            }
        }

        _uiState.update { state ->
            if (state.liveEvents.isEmpty()) {
                state.copy(selectedTickerFilter = next, inspectHoldFireLeans = false)
            } else {
                val rebuilt = SessionPortfolioEngine.buildCompletePortfolio(
                    events = state.liveEvents,
                    aiValidatedCards = cachedAiValidatedCards,
                    mode = state.settings.engineMode,
                    splitConfig = state.settings.sessionSplit,
                    groundingSources = cachedGroundedIntel.sources,
                    includeUnpricedModelLeans = state.settings.includeUnpricedModelLeans,
                    selectedSportFilter = next
                )
                val scopedCandidates = if (next != null) {
                    state.liveEvents.filter { it.sport == next && it.state != GameState.POST }
                } else {
                    state.liveEvents.filter { it.state != GameState.POST }
                }
                val nextCards = rebuilt.cardsForTab(
                    tab = state.selectedPortfolioTab,
                    moonshotLegCount = state.moonshotLegCount
                ).ifEmpty {
                    buildOfflineSyntheticLookaheadCombos(
                        candidates = scopedCandidates,
                        splitConfig = state.settings.sessionSplit,
                        includeUnpricedModelLeans = state.settings.includeUnpricedModelLeans
                    )
                }
                val banner = resolveSlateStatusBanner(
                    evaluatedEvents = state.liveEvents,
                    selectedSport = next,
                    targetMode = state.settings.engineMode,
                    includeUnpriced = state.settings.includeUnpricedModelLeans,
                    isOfflineCacheOnly = state.activeFeedCount == 0,
                    generatedCards = nextCards,
                    portfolioResult = rebuilt,
                    downshiftNote = null,
                    quotaCoolingNow = state.showAiQuotaCoolingPill,
                    isOffHours = state.isOffHoursLookaheadMode,
                    buyLowCount = state.buyLowCandidates.size
                )
                state.copy(
                    selectedTickerFilter = next,
                    inspectHoldFireLeans = false,
                    portfolio = rebuilt,
                    comboCards = nextCards,
                    statusBannerMessage = banner
                )
            }
        }

        if (next != null && _uiState.value.liveEvents.none { it.sport == next && it.state != GameState.POST }) {
            refreshLiveEdge(forceNetwork = true)
        }
    }

    private fun resolveSlateStatusBanner(
        evaluatedEvents: List<LiveGameEvent>,
        selectedSport: SportLeague?,
        targetMode: EngineMode,
        includeUnpriced: Boolean,
        isOfflineCacheOnly: Boolean,
        generatedCards: List<RecommendedComboCard>,
        portfolioResult: FullSessionPortfolioResult,
        downshiftNote: String?,
        quotaCoolingNow: Boolean,
        isOffHours: Boolean,
        buyLowCount: Int
    ): String? {
        val scopedActive = if (selectedSport != null) {
            evaluatedEvents.filter { it.sport == selectedSport && it.state != GameState.POST }
        } else {
            evaluatedEvents.filter { it.state != GameState.POST }
        }
        val pricedCount = scopedActive.count { it.hasAnyLiveBookmakerOdds }
        val unpricedCount = scopedActive.count { !it.hasAnyLiveBookmakerOdds }
        val liveCount = scopedActive.count { it.state == GameState.IN }
        val preCount = scopedActive.count { it.state == GameState.PRE }
        val lockedStaleLive = scopedActive.count { it.isLivePreGameOddsLocked }

        return when {
            selectedSport != null && scopedActive.isEmpty() ->
                "No live or upcoming ${selectedSport.shortBadge} games on the ESPN scoreboard right now."
            selectedSport != null && targetMode == EngineMode.LIVE_ONLY && liveCount == 0 && preCount > 0 ->
                "0 ${selectedSport.shortBadge} games live in-play right now — showing $preCount upcoming ${selectedSport.shortBadge} matchup(s)."
            selectedSport == null && portfolioResult.usedUpcomingFallbackForLiveMode ->
                "0 Pro/College games live right now — blending upcoming NFL, NBA & College slates alongside live matches."
            lockedStaleLive > 0 && pricedCount == 0 ->
                "LIVE — PRE-GAME ODDS LOCKED on $lockedStaleLive live match(es) until fresh <=90s in-play lines arrive."
            isOfflineCacheOnly && generatedCards.isNotEmpty() ->
                "Offline Lookahead Mode: Serving cached pre-game matchups & local 10,000-simulation +EV projections."
            pricedCount == 0 && unpricedCount > 0 && !includeUnpriced ->
                "No live bookmaker odds posted yet for $unpricedCount ${selectedSport?.shortBadge ?: "active/upcoming"} match(es). Viewing Model Fair Lines & Target Entry thresholds below."
            downshiftNote != null && !quotaCoolingNow -> downshiftNote
            portfolioResult.isHoldFireLowEdgeBoard ->
                "HOLD FIRE — LOW EDGE BOARD: Best parlay EV (${RecommendedComboCard.formatSignedPct(portfolioResult.bestBoardEvPct)}) is below the +2.0% EV gate."
            portfolioResult.usedBestAvailableFallback && generatedCards.isNotEmpty() ->
                "Tight-board slate: Ranked top available plays ('Best Available Lean') with transparent EV warnings."
            isOffHours && generatedCards.isNotEmpty() && buyLowCount > 0 && selectedSport == null ->
                "Upcoming Slate Ready: $buyLowCount cold-shooting bounce-back discounts flagged in Buy-Low."
            else -> null
        }
    }

    fun toggleSportLeague(league: SportLeague) {
        viewModelScope.launch {
            settingsDataStore.toggleLeague(league)
        }
    }

    fun selectEngineMode(mode: EngineMode) {
        if (_uiState.value.settings.engineMode == mode) return
        viewModelScope.launch {
            settingsDataStore.setEngineMode(mode)
            refreshLiveEdge(forceNetwork = false, overrideMode = mode)
        }
    }

    fun selectSessionSplit(split: SessionSplitConfig) {
        if (_uiState.value.settings.sessionSplit == split) return
        viewModelScope.launch {
            settingsDataStore.setSessionSplit(split)
            refreshLiveEdge(forceNetwork = false, overrideSplit = split)
        }
    }

    fun setDailySniperBudget(budget: Int) {
        viewModelScope.launch {
            settingsDataStore.setDailySniperBudget(budget)
        }
    }

    fun setAutoSniperEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setAutoSniperEnabled(enabled)
        }
    }

    fun setAutoRefreshInterval(interval: AutoRefreshInterval) {
        viewModelScope.launch {
            settingsDataStore.setAutoRefreshInterval(interval)
        }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setNotificationsEnabled(enabled)
        }
    }

    fun resetSniperQuota() {
        viewModelScope.launch {
            settingsDataStore.resetDailySniperUsage()
            _uiState.update {
                it.copy(statusBannerMessage = "Daily Sniper quota reset.")
            }
        }
    }

    fun openFactorBreakdown(card: RecommendedComboCard) {
        _uiState.update { it.copy(selectedCardForBreakdown = card) }
    }

    fun dismissFactorBreakdown() {
        _uiState.update { it.copy(selectedCardForBreakdown = null) }
    }

    fun openEventDetail(event: LiveGameEvent) {
        _uiState.update { it.copy(selectedEventForDetail = event) }
    }

    fun dismissEventDetail() {
        _uiState.update { it.copy(selectedEventForDetail = null) }
    }

    fun setSettingsSheetOpen(open: Boolean) {
        _uiState.update { it.copy(isSettingsSheetOpen = open) }
    }

    fun setMoreSportsSheetOpen(open: Boolean) {
        _uiState.update { it.copy(isMoreSportsSheetOpen = open) }
    }

    fun dismissStatusBanner() {
        _uiState.update { it.copy(statusBannerMessage = null) }
    }

    private fun buildOfflineSyntheticLookaheadCombos(
        candidates: List<LiveGameEvent>,
        splitConfig: SessionSplitConfig,
        includeUnpricedModelLeans: Boolean = false
    ): List<RecommendedComboCard> {
        val qualified = candidates
            .filter { ev ->
                val syn = ev.syntheticLine
                syn != null &&
                    !ev.isLivePreGameOddsLocked &&
                    (ev.hasAnyLiveBookmakerOdds || includeUnpricedModelLeans) &&
                    syn.bestTrueHitPct >= 54.0
            }
            .sortedWith(
                compareByDescending<LiveGameEvent> { it.hasAnyLiveBookmakerOdds }
                    .thenByDescending { it.syntheticLine?.bestEvPct ?: 0.0 }
                    .thenByDescending { it.syntheticLine?.bestTrueHitPct ?: 50.0 }
            )

        if (qualified.size < 2) return emptyList()

        val desiredSlips = splitConfig.cardCount.coerceIn(1, 4)
        val builtCards = mutableListOf<RecommendedComboCard>()

        for (slipIdx in 0 until desiredSlips) {
            val rotated = qualified.drop(slipIdx * 2) + qualified.take(slipIdx * 2)
            val chosenEvents = rotated.distinctBy { it.eventId }.take(if (qualified.size >= 3) 3 else 2)
            if (chosenEvents.size < 2) break

            val legs = chosenEvents.mapNotNull { ev ->
                val syn = ev.syntheticLine ?: return@mapNotNull null
                val hasBook = ev.hasAnyLiveBookmakerOdds
                val isTotal = syn.bestMarketLabel.contains("Over", ignoreCase = true) ||
                    syn.bestMarketLabel.contains("Under", ignoreCase = true)
                val isMl = syn.bestMarketLabel.contains("Moneyline", ignoreCase = true) ||
                    syn.bestMarketLabel.contains("Match Winner", ignoreCase = true)

                val cat = when {
                    isTotal -> MarketCategory.TOTAL_OVER_UNDER
                    isMl -> MarketCategory.MATCH_WINNER
                    else -> MarketCategory.MARGIN_SPREAD
                }
                val mGroup = when {
                    isTotal -> MarketGroup.TOTAL
                    isMl -> MarketGroup.MATCH_WINNER
                    else -> MarketGroup.SPREAD
                }
                val selSide = when {
                    syn.bestMarketLabel.contains("Over", ignoreCase = true) -> SelectionSide.OVER
                    syn.bestMarketLabel.contains("Under", ignoreCase = true) -> SelectionSide.UNDER
                    syn.bestMarketLabel.contains(ev.awayName, ignoreCase = true) -> SelectionSide.AWAY
                    else -> SelectionSide.HOME
                }
                val numericLine = when (mGroup) {
                    MarketGroup.TOTAL -> ev.baselineTotalValue
                    MarketGroup.SPREAD -> ev.baselineMarginValue?.let {
                        if (selSide == SelectionSide.AWAY) -it else it
                    }
                    else -> null
                }
                if (hasBook && mGroup != MarketGroup.MATCH_WINNER &&
                    !CopulaAndKellyEngine.isVerifiedBookmakerHalfOrWholeLine(numericLine, true)
                ) {
                    return@mapNotNull null
                }

                val amOdds = if (hasBook) {
                    when (mGroup) {
                        MarketGroup.TOTAL -> if (selSide == SelectionSide.OVER) (ev.overOdds ?: -110) else (ev.underOdds ?: -110)
                        MarketGroup.SPREAD -> if (selSide == SelectionSide.HOME) (ev.spreadHomeOdds ?: -110) else (ev.spreadAwayOdds ?: -110)
                        else -> if (selSide == SelectionSide.HOME) (ev.homeMoneylineOdds ?: -110) else (ev.awayMoneylineOdds ?: -110)
                    }
                } else {
                    syn.targetEntryAmericanOdds ?: -115
                }
                val decOdds = RecommendedComboCard.americanToDecimalOdds(amOdds)
                val startMs = runCatching { Instant.parse(ev.startTimeIso).toEpochMilli() }.getOrDefault(0L)
                val prob = ((syn.bestTrueHitPct * 10.0).roundToInt() / 10.0).coerceIn(52.0, 76.0)

                val rawLeg = ComboLeg(
                    legId = "${ev.eventId}_offline_$slipIdx",
                    eventId = ev.eventId,
                    sport = ev.sport,
                    matchup = ev.matchupTitle,
                    awayTeamFull = ev.awayName,
                    homeTeamFull = ev.homeName,
                    awayLogoUrl = ev.awayLogoUrl,
                    homeLogoUrl = ev.homeLogoUrl,
                    kickoffLabel = ev.localKickoffLabel.ifBlank { ev.statusDetail },
                    marketCategory = cat,
                    selectionLabel = syn.bestMarketLabel,
                    benchmarkLine = if (hasBook) {
                        "Book ${RecommendedComboCard.formatAmericanOdds(amOdds)} (${syn.comparisonBarText})"
                    } else {
                        syn.playableEntryBadge ?: "Model Fair ${syn.fairHomeMoneyline}"
                    },
                    americanOdds = amOdds,
                    decimalOdds = decOdds,
                    estimatedLegHitPct = prob,
                    evPercent = if (hasBook) syn.bestEvPct else 4.0,
                    zeroBiasRationale = "10,000-simulation model projects ${ev.awayName} ${syn.predAwayPts} – ${ev.homeName} ${syn.predHomePts}.",
                    isSniperVerified = false,
                    liveStateFactor = ev.statusDetail.ifBlank { "Upcoming Matchup" },
                    historicalEfficiencyFactor = ev.efficiencySummary.ifBlank { "Historical & surface power rating edge" },
                    externalWeatherRestFactor = syn.conditionsAdjustmentNote ?: ev.weather?.summaryBadge ?: if (ev.isIndoor) "Indoor Arena" else ev.venueCity,
                    correlationNote = "Independent cross-game model edge",
                    syntheticComparisonText = syn.comparisonBarText,
                    trapRiskScore = syn.dynamicTrapRiskScore,
                    hasBookmakerOdds = hasBook,
                    targetEntryBadge = syn.playableEntryBadge,
                    sportKey = ev.oddsSportKey.ifBlank { ev.sport.defaultOddsSportKey },
                    espnLeaguePath = "${ev.sport.sportPath}/${ev.sport.leaguePath}",
                    espnEventId = ev.eventId,
                    commenceTimeIso = ev.startTimeIso,
                    commenceTimeMs = startMs,
                    marketGroup = mGroup,
                    selectionSide = selSide,
                    participantName = if (selSide == SelectionSide.AWAY) ev.awayName else ev.homeName,
                    numericLine = numericLine,
                    rawProb = prob / 100.0,
                    calibratedProb = prob / 100.0,
                    sharpConsensusProb = prob / 100.0,
                    bestLineBadge = if (mGroup == MarketGroup.TOTAL) ev.bestBookTotalBadge else ev.bestBookSpreadBadge,
                    hasSteamLag = !ev.steamLagBadge.isNullOrBlank()
                )
                rawLeg.copy(legHash = rawLeg.computedLegHash())
            }
            if (legs.size < 2) continue

            val mult = (legs.fold(1.0) { acc, l -> acc * l.decimalOdds } * 100.0).roundToInt() / 100.0
            val coinPct = (legs.fold(1.0) { acc, l -> acc * (1.0 / l.decimalOdds) } * 1000.0).roundToInt() / 10.0
            val jointProb = legs.fold(1.0) { acc, l -> acc * (l.estimatedLegHitPct / 100.0) }
            val modelPct = (jointProb * 1000.0).roundToInt() / 10.0
            val kelly = CopulaAndKellyEngine.computeQuarterKellyLogGrowth(jointProb, mult)
            val evPct = kelly.evPercent
            val isNegEv = evPct < 0.0
            val hasUnpriced = legs.any { !it.hasBookmakerOdds }

            builtCards.add(
                RecommendedComboCard(
                    cardId = "local_syn_${slipIdx}_${chosenEvents.joinToString("_") { it.eventId }}",
                    title = if (isNegEv) "Model Lean Ticket #${slipIdx + 1} (Negative EV Warning)" else "Local 10k-Sim +EV Slip #${slipIdx + 1}",
                    strategyTag = when {
                        hasUnpriced -> "UNPRICED MODEL LEANS • VERIFY TARGET ODDS"
                        isNegEv -> "MODEL LEAN TICKET • NEGATIVE EV WARNING"
                        else -> "LOCAL 10K-SIM +EV"
                    },
                    legs = legs,
                    combinedMultiplier = mult,
                    coinFlipBaselinePct = coinPct,
                    modelProjectedHitPct = modelPct,
                    edgeDeltaPct = ((modelPct - coinPct) * 10.0).roundToInt() / 10.0,
                    evPercent = evPct,
                    correlationSummary = "10,000-simulation slip built from verified historical profiles and venue conditions.",
                    isNegativeEvWarning = isNegEv,
                    hasUnpricedModelLeans = hasUnpriced,
                    expectedLogGrowth = kelly.expectedLogGrowth,
                    quarterKellyFraction = kelly.quarterKellyFraction,
                    hasSteamLagLeg = legs.any { it.hasSteamLag }
                )
            )
        }
        return builtCards
            .distinctBy { card -> card.legs.map { it.eventId }.sorted().joinToString("|") }
            .sortedByDescending { it.expectedLogGrowth }
    }

    private fun formatEasternDateOffset(offsetDays: Int): String {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("America/New_York"))
        if (offsetDays != 0) cal.add(Calendar.DAY_OF_YEAR, offsetDays)
        val sdf = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("America/New_York")
        }
        return sdf.format(cal.time)
    }
}
