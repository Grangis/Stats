package com.example

import android.Manifest
import android.app.Application
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Leaderboard
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Leaderboard
import androidx.compose.material.icons.outlined.TrendingUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.AutoSettlementService
import com.example.domain.LastLegHedgeOpportunity
import com.example.model.AiDriveMode
import com.example.model.AutoRefreshInterval
import com.example.model.CoverStakeOption
import com.example.model.EngineMode
import com.example.model.LiveGameEvent
import com.example.model.PortfolioTab
import com.example.model.ProfitBoostOption
import com.example.model.RecommendedComboCard
import com.example.model.SessionSplitConfig
import com.example.model.SportLeague
import com.example.ui.HistoryStreamState
import com.example.ui.HistoryViewModel
import com.example.ui.ZeroBiasUiState
import com.example.ui.ZeroBiasViewModel
import com.example.ui.components.AuthScreen
import com.example.ui.components.BuyLowLookaheadScreen
import com.example.ui.components.CollegeLazyDateBar
import com.example.ui.components.ComboSlipCard
import com.example.ui.components.CompactPickFirstHeader
import com.example.ui.components.CoverYourSessionCard
import com.example.ui.components.EventDetailSheet
import com.example.ui.components.FactorBreakdownSheet
import com.example.ui.components.HistoryDashboardScreen
import com.example.ui.components.LiveEdgeTickerRow
import com.example.ui.components.LiveFinalLegHedgeSheet
import com.example.ui.components.MatchupBoardCard
import com.example.ui.components.MoreSportsSheet
import com.example.ui.components.OffHoursLookaheadHomeCard
import com.example.ui.components.PortfolioStrategyTabsAndSummaryBar
import com.example.ui.components.SettingsSheet
import com.example.ui.components.SportAndModeControlBar
import com.example.ui.theme.ZeroBiasTheme
import com.example.util.EdgeNotificationHelper
import com.example.util.authStateFlow
import com.example.util.configureAppCheck
import com.example.util.signOutFromGoogle
import com.example.worker.GradingCalibrationWorker
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import java.util.Locale

enum class PrimaryDestination(val label: String) {
    LIVE_ENGINE("Live Engine"),
    BUY_LOW_LOOKAHEAD("Buy-Low"),
    PERFORMANCE_HISTORY("Performance")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure Firebase App Check with launch intent before any UI or Firebase calls
        configureAppCheck(this, intent)

        // STEP 2: Pre-warm notification channel & background WorkManager reconciliation safely
        try {
            EdgeNotificationHelper.ensureChannel(applicationContext)
            GradingCalibrationWorker.enqueueNightly4AmWork(applicationContext)
        } catch (_: Exception) {
            // Non-fatal in restricted test or Direct Boot environments
        }

        enableEdgeToEdge()

        setContent {
            ZeroBiasTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AppNavigation()
                }
            }
        }
    }
}

@Composable
fun AppNavigation() {
    val auth = Firebase.auth
    val currentUser by auth.authStateFlow().collectAsStateWithLifecycle(
        initialValue = auth.currentUser
    )
    val user = currentUser

    if (user == null) {
        AuthScreen(onAuthSuccess = { /* authStateFlow updates automatically */ })
    } else {
        key(user.uid) {
            AuthenticatedZeroBiasShell(currentUserId = user.uid)
        }
    }
}

@Composable
private fun AuthenticatedZeroBiasShell(currentUserId: String) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val app = context.applicationContext as Application
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val zeroBiasVm: ZeroBiasViewModel = viewModel(
        key = "zerobias_$currentUserId",
        factory = ZeroBiasViewModel.provideFactory(app)
    )
    val historyVm: HistoryViewModel = viewModel(
        key = "history_$currentUserId",
        factory = HistoryViewModel.provideFactory(currentUserId)
    )

    val liveState by zeroBiasVm.uiState.collectAsStateWithLifecycle()
    val historyState by historyVm.uiState.collectAsStateWithLifecycle()
    val savingCardIds by historyVm.savingCardIds.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(PrimaryDestination.LIVE_ENGINE) }

    // V7 Trigger (b): Foreground visibility resume event-driven Auto-Settlement
    DisposableEffect(lifecycleOwner, zeroBiasVm) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                zeroBiasVm.onAppForegroundResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Mandatory BackHandler on secondary tab when custom state switching is used
    if (currentTab != PrimaryDestination.LIVE_ENGINE) {
        BackHandler {
            currentTab = PrimaryDestination.LIVE_ENGINE
        }
    }

    // Android 13+ runtime notification permission launcher
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        zeroBiasVm.setNotificationsEnabled(granted)
    }

    val trackedSet = (historyState as? HistoryStreamState.Success)?.trackedIds.orEmpty()
    val pendingBadgeCount = liveState.pendingBankrollCount

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isExpandedScreen = maxWidth >= 640.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!isExpandedScreen) {
                    NavigationBar(
                        windowInsets = WindowInsets.navigationBars,
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        NavigationBarItem(
                            selected = currentTab == PrimaryDestination.LIVE_ENGINE,
                            onClick = { currentTab = PrimaryDestination.LIVE_ENGINE },
                            icon = {
                                Icon(
                                    imageVector = if (currentTab == PrimaryDestination.LIVE_ENGINE) {
                                        Icons.Filled.Analytics
                                    } else {
                                        Icons.Outlined.Analytics
                                    },
                                    contentDescription = PrimaryDestination.LIVE_ENGINE.label
                                )
                            },
                            label = { Text(PrimaryDestination.LIVE_ENGINE.label) },
                            modifier = Modifier.testTag("nav_live_engine")
                        )

                        NavigationBarItem(
                            selected = currentTab == PrimaryDestination.BUY_LOW_LOOKAHEAD,
                            onClick = { currentTab = PrimaryDestination.BUY_LOW_LOOKAHEAD },
                            icon = {
                                Icon(
                                    imageVector = if (currentTab == PrimaryDestination.BUY_LOW_LOOKAHEAD) {
                                        Icons.Filled.TrendingUp
                                    } else {
                                        Icons.Outlined.TrendingUp
                                    },
                                    contentDescription = PrimaryDestination.BUY_LOW_LOOKAHEAD.label
                                )
                            },
                            label = {
                                val blCount = liveState.buyLowCandidates.size
                                Text(
                                    if (blCount > 0) "${PrimaryDestination.BUY_LOW_LOOKAHEAD.label} ($blCount)"
                                    else PrimaryDestination.BUY_LOW_LOOKAHEAD.label
                                )
                            },
                            modifier = Modifier.testTag("nav_buy_low_lookahead")
                        )

                        NavigationBarItem(
                            selected = currentTab == PrimaryDestination.PERFORMANCE_HISTORY,
                            onClick = {
                                currentTab = PrimaryDestination.PERFORMANCE_HISTORY
                                // V7 Trigger (c): Opening Performance tab triggers immediate Auto-Settlement
                                zeroBiasVm.onPerformanceTabOpened()
                            },
                            icon = {
                                Icon(
                                    imageVector = if (currentTab == PrimaryDestination.PERFORMANCE_HISTORY) {
                                        Icons.Filled.Leaderboard
                                    } else {
                                        Icons.Outlined.Leaderboard
                                    },
                                    contentDescription = PrimaryDestination.PERFORMANCE_HISTORY.label
                                )
                            },
                            label = {
                                Text(
                                    if (pendingBadgeCount > 0) {
                                        "${PrimaryDestination.PERFORMANCE_HISTORY.label} ($pendingBadgeCount)"
                                    } else {
                                        PrimaryDestination.PERFORMANCE_HISTORY.label
                                    }
                                )
                            },
                            modifier = Modifier.testTag("nav_performance_history")
                        )
                    }
                }
            },
            floatingActionButton = {
                if (currentTab == PrimaryDestination.LIVE_ENGINE) {
                    ExtendedFloatingActionButton(
                        onClick = {
                            if (!liveState.isGeneratingCombos) {
                                zeroBiasVm.refreshLiveEdge(forceNetwork = true)
                            }
                        },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        icon = {
                            if (liveState.isGeneratingCombos) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = stringResource(R.string.cd_refresh_live_edge)
                                )
                            }
                        },
                        text = {
                            Text(
                                text = if (liveState.isGeneratingCombos) {
                                    stringResource(R.string.btn_refreshing)
                                } else {
                                    stringResource(R.string.btn_refresh_live_edge)
                                },
                                style = MaterialTheme.typography.titleSmall
                            )
                        },
                        modifier = Modifier.testTag("refresh_live_edge_fab")
                    )
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isExpandedScreen) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        Spacer(modifier = Modifier.height(16.dp))
                        NavigationRailItem(
                            selected = currentTab == PrimaryDestination.LIVE_ENGINE,
                            onClick = { currentTab = PrimaryDestination.LIVE_ENGINE },
                            icon = {
                                Icon(
                                    imageVector = Icons.Filled.Analytics,
                                    contentDescription = PrimaryDestination.LIVE_ENGINE.label
                                )
                            },
                            label = { Text(PrimaryDestination.LIVE_ENGINE.label) }
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        NavigationRailItem(
                            selected = currentTab == PrimaryDestination.BUY_LOW_LOOKAHEAD,
                            onClick = { currentTab = PrimaryDestination.BUY_LOW_LOOKAHEAD },
                            icon = {
                                Icon(
                                    imageVector = Icons.Filled.TrendingUp,
                                    contentDescription = PrimaryDestination.BUY_LOW_LOOKAHEAD.label
                                )
                            },
                            label = {
                                val blCount = liveState.buyLowCandidates.size
                                Text(
                                    if (blCount > 0) "${PrimaryDestination.BUY_LOW_LOOKAHEAD.label} ($blCount)"
                                    else PrimaryDestination.BUY_LOW_LOOKAHEAD.label
                                )
                            }
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        NavigationRailItem(
                            selected = currentTab == PrimaryDestination.PERFORMANCE_HISTORY,
                            onClick = {
                                currentTab = PrimaryDestination.PERFORMANCE_HISTORY
                                zeroBiasVm.onPerformanceTabOpened()
                            },
                            icon = {
                                Icon(
                                    imageVector = Icons.Filled.Leaderboard,
                                    contentDescription = PrimaryDestination.PERFORMANCE_HISTORY.label
                                )
                            },
                            label = {
                                Text(
                                    if (pendingBadgeCount > 0) {
                                        "${PrimaryDestination.PERFORMANCE_HISTORY.label} ($pendingBadgeCount)"
                                    } else {
                                        PrimaryDestination.PERFORMANCE_HISTORY.label
                                    }
                                )
                            }
                        )
                    }
                }

                // Full-width adaptive workspace (unclamped so Galaxy Z Fold8 Ultra unfolded uses 100% of inner canvas)
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        when (currentTab) {
                            PrimaryDestination.LIVE_ENGINE -> {
                                LiveEngineContent(
                                    liveState = liveState,
                                    trackedIds = trackedSet,
                                    savingCardIds = savingCardIds,
                                    recordIdResolver = { historyVm.recordIdForCard(it) },
                                    onOpenSettings = { zeroBiasVm.setSettingsSheetOpen(true) },
                                    onToggleNotifications = {
                                        if (!liveState.settings.notificationsEnabled &&
                                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                            !EdgeNotificationHelper.hasNotificationPermission(context)
                                        ) {
                                            notificationPermissionLauncher.launch(
                                                Manifest.permission.POST_NOTIFICATIONS
                                            )
                                        } else {
                                            zeroBiasVm.setNotificationsEnabled(!liveState.settings.notificationsEnabled)
                                        }
                                    },
                                    onSignOut = {
                                        signOutFromGoogle(
                                            credentialManager = credentialManager,
                                            scope = scope
                                        )
                                    },
                                    onSelectTickerSport = { zeroBiasVm.selectTickerSportFilter(it) },
                                    onOpenMoreSports = { zeroBiasVm.setMoreSportsSheetOpen(true) },
                                    onSelectMode = { zeroBiasVm.selectEngineMode(it) },
                                    onCycleAutoRefresh = {
                                        val entries = AutoRefreshInterval.entries
                                        val nextIdx = (entries.indexOf(liveState.settings.autoRefreshInterval) + 1) % entries.size
                                        zeroBiasVm.setAutoRefreshInterval(entries[nextIdx])
                                    },
                                    onEventClick = { zeroBiasVm.openEventDetail(it) },
                                    onSelectSplit = { zeroBiasVm.selectSessionSplit(it) },
                                    onSelectPortfolioTab = { zeroBiasVm.selectPortfolioTab(it) },
                                    onSelectCoverStake = { zeroBiasVm.selectCoverStake(it) },
                                    onSelectCoverPlayIndex = { zeroBiasVm.selectCoverPlayIndex(it) },
                                    onSelectMoonshotLegCount = { zeroBiasVm.selectMoonshotLegCount(it) },
                                    onToggleBonusBetMode = { zeroBiasVm.setBonusBetMode(it) },
                                    onOpenHedgeCalculator = { zeroBiasVm.openHedgeCalculator(it) },
                                    onSnipeCard = { zeroBiasVm.snipeCard(it) },
                                    onOpenBreakdown = { zeroBiasVm.openFactorBreakdown(it) },
                                    onSaveToHistory = { card ->
                                        historyVm.saveCardToHistory(
                                            card = card,
                                            engineMode = liveState.settings.engineMode,
                                            allocatedUnits = card.recommendedStakeUsd ?: liveState.settings.sessionSplit.unitsPerCard
                                        )
                                    },
                                    onLockBetToBankroll = { card, stake, boost ->
                                        zeroBiasVm.lockBetToBankroll(card, stake, boost)
                                    },
                                    onToggleInspectHoldFireLeans = { zeroBiasVm.toggleInspectHoldFireLeans() },
                                    onOpenPerformanceTab = {
                                        currentTab = PrimaryDestination.PERFORMANCE_HISTORY
                                        zeroBiasVm.onPerformanceTabOpened()
                                    },
                                    onSelectCollegeDateOffset = { zeroBiasVm.selectCollegeDateOffset(it) },
                                    onSelectDriveMode = { zeroBiasVm.selectAiDriveMode(it) },
                                    onOpenBuyLowTab = { currentTab = PrimaryDestination.BUY_LOW_LOOKAHEAD },
                                    onBuildEarlyLockNow = {
                                        zeroBiasVm.buildEarlyLockLookaheadCombo()
                                        currentTab = PrimaryDestination.BUY_LOW_LOOKAHEAD
                                    },
                                    onDismissStatusBanner = { zeroBiasVm.dismissStatusBanner() }
                                )
                            }

                            PrimaryDestination.BUY_LOW_LOOKAHEAD -> {
                                BuyLowLookaheadScreen(
                                    liveState = liveState,
                                    trackedIds = trackedSet,
                                    savingCardIds = savingCardIds,
                                    recordIdResolver = { historyVm.recordIdForCard(it) },
                                    onToggleCandidate = { zeroBiasVm.toggleBuyLowSelection(it) },
                                    onBuildEarlyLockSlip = { zeroBiasVm.buildEarlyLockLookaheadCombo() },
                                    onScanDepressedFutures = { zeroBiasVm.scanDepressedFutures() },
                                    onSnipeFutures = { zeroBiasVm.snipeDepressedFutures() },
                                    onSnipeCard = { zeroBiasVm.snipeCard(it) },
                                    onOpenBreakdown = { zeroBiasVm.openFactorBreakdown(it) },
                                    onSaveToHistory = { card ->
                                        historyVm.saveCardToHistory(
                                            card = card,
                                            engineMode = liveState.settings.engineMode,
                                            allocatedUnits = card.recommendedStakeUsd ?: liveState.settings.sessionSplit.unitsPerCard
                                        )
                                    },
                                    onLockBetToBankroll = { card, stake, boost ->
                                        zeroBiasVm.lockBetToBankroll(card, stake, boost)
                                    },
                                    onOpenHedgeCalculator = { zeroBiasVm.openHedgeCalculator(it) }
                                )
                            }

                            PrimaryDestination.PERFORMANCE_HISTORY -> {
                                HistoryDashboardScreen(
                                    historyState = historyState,
                                    localLedgerSlips = liveState.localLedgerSlips,
                                    bankrollSlips = liveState.bankrollSlips,
                                    shadowSlips = liveState.shadowSlips,
                                    shadowLegs = liveState.shadowLegs,
                                    modelCalibrations = liveState.modelCalibrations,
                                    globalModifierWeights = liveState.globalModifierWeights,
                                    ledgerViewMode = liveState.ledgerViewMode,
                                    activeHedgeBySlipId = liveState.activeHedgeOpportunitiesBySlipId,
                                    nbaWeights = liveState.nbaWeights,
                                    nflWeights = liveState.nflWeights,
                                    recentSnapshots = liveState.recentSnapshots,
                                    isGradingNow = liveState.isGradingNow,
                                    onSelectLedgerViewMode = { zeroBiasVm.setLedgerViewMode(it) },
                                    onStatCorrectionOverride = { slipId, st ->
                                        zeroBiasVm.applyStatCorrectionOverride(slipId, st)
                                    },
                                    onDeleteBankrollSlip = { zeroBiasVm.deleteBankrollSlip(it) },
                                    onGradeCompletedNow = { zeroBiasVm.gradeCompletedGamesNow() },
                                    onResetWeightsKeepHistory = { zeroBiasVm.resetWeightsToBaselineKeepHistory() },
                                    onSelectFilter = { historyVm.selectFilter(it) },
                                    onMarkWon = { historyVm.markOutcome(it, won = true) },
                                    onMarkLost = { historyVm.markOutcome(it, won = false) },
                                    onDeleteRecord = { historyVm.deleteRecord(it) },
                                    onDismissActionError = { historyVm.clearActionError() }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Bottom Sheets
    liveState.selectedCardForHedge?.let { card ->
        LiveFinalLegHedgeSheet(
            card = card,
            defaultOriginalStakeUsd = liveState.settings.sessionSplit.unitsPerCard,
            onDismiss = { zeroBiasVm.dismissHedgeCalculator() }
        )
    }

    liveState.selectedCardForBreakdown?.let { card ->
        FactorBreakdownSheet(
            card = card,
            onDismiss = { zeroBiasVm.dismissFactorBreakdown() }
        )
    }

    liveState.selectedEventForDetail?.let { ev ->
        EventDetailSheet(
            event = ev,
            onDismiss = { zeroBiasVm.dismissEventDetail() }
        )
    }

    if (liveState.isMoreSportsSheetOpen) {
        MoreSportsSheet(
            enabledLeagues = liveState.settings.enabledLeagues,
            onToggleLeague = { zeroBiasVm.toggleSportLeague(it) },
            onDismiss = { zeroBiasVm.setMoreSportsSheetOpen(false) }
        )
    }

    if (liveState.isSettingsSheetOpen) {
        SettingsSheet(
            settings = liveState.settings,
            tokenTelemetry = liveState.tokenTelemetry,
            cacheTelemetry = liveState.cacheTelemetry,
            nbaWeights = liveState.nbaWeights,
            nflWeights = liveState.nflWeights,
            recentSnapshots = liveState.recentSnapshots,
            shadowLegs = liveState.shadowLegs,
            modelCalibrations = liveState.modelCalibrations,
            globalModifierWeights = liveState.globalModifierWeights,
            isGradingNow = liveState.isGradingNow,
            onSelectDriveMode = { zeroBiasVm.selectAiDriveMode(it) },
            onMonthlyBudgetChange = { zeroBiasVm.setMonthlyAiBudgetUsd(it) },
            onManualOverrideChange = { zeroBiasVm.setManualDriveOverride(it) },
            onIncludeUnpricedLeansChange = { zeroBiasVm.setIncludeUnpricedModelLeans(it) },
            onSaveOddsApiKey = { zeroBiasVm.setOddsApiKeyOverride(it) },
            onBudgetChange = { zeroBiasVm.setDailySniperBudget(it) },
            onAutoSniperChange = { zeroBiasVm.setAutoSniperEnabled(it) },
            onAutoRefreshChange = { zeroBiasVm.setAutoRefreshInterval(it) },
            onWifiNflArchiveChange = { zeroBiasVm.setWifiNflArchiveEnabled(it) },
            onClearExpiredCache = { zeroBiasVm.clearExpiredRoomCache() },
            onGradeCompletedNow = { zeroBiasVm.gradeCompletedGamesNow() },
            onResetWeightsKeepHistory = { zeroBiasVm.resetWeightsToBaselineKeepHistory() },
            onResetQuota = { zeroBiasVm.resetSniperQuota() },
            onDismiss = { zeroBiasVm.setSettingsSheetOpen(false) }
        )
    }
}

@Composable
private fun LiveEngineContent(
    liveState: ZeroBiasUiState,
    trackedIds: Set<String>,
    savingCardIds: Set<String>,
    recordIdResolver: (RecommendedComboCard) -> String,
    onOpenSettings: () -> Unit,
    onToggleNotifications: () -> Unit,
    onSignOut: () -> Unit,
    onSelectTickerSport: (SportLeague?) -> Unit,
    onOpenMoreSports: () -> Unit,
    onSelectMode: (EngineMode) -> Unit,
    onCycleAutoRefresh: () -> Unit,
    onEventClick: (LiveGameEvent) -> Unit,
    onSelectSplit: (SessionSplitConfig) -> Unit,
    onSelectPortfolioTab: (PortfolioTab) -> Unit,
    onSelectCoverStake: (CoverStakeOption) -> Unit,
    onSelectCoverPlayIndex: (Int) -> Unit,
    onSelectMoonshotLegCount: (Int) -> Unit,
    onToggleBonusBetMode: (Boolean) -> Unit,
    onOpenHedgeCalculator: (RecommendedComboCard?) -> Unit,
    onSnipeCard: (String) -> Unit,
    onOpenBreakdown: (RecommendedComboCard) -> Unit,
    onSaveToHistory: (RecommendedComboCard) -> Unit,
    onLockBetToBankroll: (RecommendedComboCard, Double, ProfitBoostOption) -> Unit,
    onToggleInspectHoldFireLeans: () -> Unit,
    onOpenPerformanceTab: () -> Unit,
    onSelectCollegeDateOffset: (Int) -> Unit,
    onSelectDriveMode: (AiDriveMode) -> Unit,
    onOpenBuyLowTab: () -> Unit,
    onBuildEarlyLockNow: () -> Unit,
    onDismissStatusBanner: () -> Unit
) {
    val displayedCards = liveState.displayedPortfolioCards
    val useBonusBetMath = liveState.selectedPortfolioTab == PortfolioTab.MOONSHOTS_6_10_LEG && liveState.isBonusBetMode
    val showHoldFireGate = liveState.portfolio?.isHoldFireLowEdgeBoard == true &&
        !liveState.inspectHoldFireLeans &&
        liveState.selectedPortfolioTab == PortfolioTab.FULL_SESSION_PLAN
    val activeHedges = liveState.activeHedgeOpportunitiesBySlipId.values.toList()

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isUnfoldedDualPane = maxWidth >= 680.dp

        if (isUnfoldedDualPane) {
            // Galaxy Z Fold8 Ultra Unfolded Sportsbook Command Center:
            // Compact Top Command Strip + Hinge-Safe Dual-Pane Workspace (32dp combined center gutter)
            Column(modifier = Modifier.fillMaxSize()) {
                CompactPickFirstHeader(
                    settings = liveState.settings,
                    tokenTelemetry = liveState.tokenTelemetry,
                    ludicrousRemainingMinutes = liveState.ludicrousRemainingMinutes,
                    lastSyncedText = liveState.lastSyncedText,
                    liveCount = liveState.liveInProgressCount,
                    upcomingCount = liveState.upcomingPreGameCount,
                    activeFeedCount = liveState.activeFeedCount,
                    isUnfoldedLayout = true,
                    onSelectDriveMode = onSelectDriveMode,
                    onOpenSettings = onOpenSettings,
                    onToggleNotifications = onToggleNotifications,
                    onSignOut = onSignOut
                )

                SportAndModeControlBar(
                    enabledLeagues = liveState.settings.enabledLeagues,
                    selectedTickerFilter = liveState.selectedTickerFilter,
                    activeCountsBySport = liveState.activeCountsBySport,
                    engineMode = liveState.settings.engineMode,
                    autoRefreshInterval = liveState.settings.autoRefreshInterval,
                    onSelectTickerSport = onSelectTickerSport,
                    onOpenMoreSports = onOpenMoreSports,
                    onSelectMode = onSelectMode,
                    onCycleAutoRefresh = onCycleAutoRefresh
                )

                if (liveState.selectedTickerFilter?.isCollege == true) {
                    CollegeLazyDateBar(
                        selectedOffset = liveState.selectedCollegeDateOffset,
                        onSelectOffset = onSelectCollegeDateOffset
                    )
                }

                PortfolioStrategyTabsAndSummaryBar(
                    selectedTab = liveState.selectedPortfolioTab,
                    splitConfig = liveState.settings.sessionSplit,
                    displayedCards = displayedCards,
                    activeCoverPlay = liveState.activeCoverPlay,
                    coverStakeUsd = liveState.resolvedCoverStakeUsd,
                    parlayRiskUsd = liveState.activeParlayRiskUsd,
                    moonshotLegCount = liveState.moonshotLegCount,
                    isBonusBetMode = liveState.isBonusBetMode,
                    onSelectTab = onSelectPortfolioTab,
                    onSelectSplit = onSelectSplit,
                    onSelectMoonshotLegCount = onSelectMoonshotLegCount,
                    onToggleBonusBetMode = onToggleBonusBetMode
                )

                Row(modifier = Modifier.fillMaxSize()) {
                    // Left Pane (46%): Cover Your Session Shield + Vertical Full-Name Matchup Board
                    LazyColumn(
                        contentPadding = PaddingValues(top = 4.dp, bottom = 124.dp),
                        modifier = Modifier
                            .weight(0.46f)
                            .fillMaxHeight()
                    ) {
                        liveState.portfolio?.coverPlan?.let { coverPlan ->
                            item {
                                CoverYourSessionCard(
                                    coverPlan = coverPlan,
                                    selectedStakeOption = liveState.selectedCoverStake,
                                    selectedPlayIndex = liveState.selectedCoverPlayIndex,
                                    resolvedStakeUsd = liveState.resolvedCoverStakeUsd,
                                    parlayRiskUsd = liveState.activeParlayRiskUsd,
                                    onSelectStakeOption = onSelectCoverStake,
                                    onSelectPlayIndex = onSelectCoverPlayIndex,
                                    onOpenLiveHedgeSheet = { onOpenHedgeCalculator(null) }
                                )
                            }
                        }

                        if (liveState.isOffHoursLookaheadMode && !liveState.isLoadingSlate) {
                            item {
                                OffHoursLookaheadHomeCard(
                                    upcomingCount = liveState.upcomingPreGameCount,
                                    buyLowCandidates = liveState.buyLowCandidates,
                                    onOpenBuyLowTab = onOpenBuyLowTab,
                                    onBuildEarlyLockNow = onBuildEarlyLockNow
                                )
                            }
                        }

                        item {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.section_live_ticker),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "${liveState.filteredTickerEvents.size} Games",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        items(
                            items = liveState.filteredTickerEvents,
                            key = { "board_${it.sport.name}_${it.eventId}" }
                        ) { event ->
                            MatchupBoardCard(
                                event = event,
                                isSelected = liveState.selectedEventForDetail?.eventId == event.eventId,
                                onClick = { onEventClick(event) },
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                            )
                        }
                    }

                    // Subtle Hinge Crease Guide (combined with 16dp card margins = 33dp hinge-safe zone)
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                    )

                    // Right Pane (54%): Active Portfolio Parlay Slips + Banners
                    LazyColumn(
                        contentPadding = PaddingValues(top = 4.dp, bottom = 124.dp),
                        modifier = Modifier
                            .weight(0.54f)
                            .fillMaxHeight()
                            .testTag("live_engine_list")
                    ) {
                        if (activeHedges.isNotEmpty()) {
                            item {
                                HedgeLockGlobalAlertStrip(
                                    hedge = activeHedges.first(),
                                    totalCount = activeHedges.size,
                                    onOpenPerformanceTab = onOpenPerformanceTab
                                )
                            }
                        }

                        val isErrorQuotaRelated = liveState.errorMessage?.let { msg ->
                            val low = msg.lowercase()
                            low.contains("quota") || low.contains("429") || low.contains("resource_exhausted")
                        } == true

                        if (liveState.showAiQuotaCoolingPill || isErrorQuotaRelated) {
                            item {
                                com.example.ui.components.AiQuotaCoolingStatusPill()
                            }
                        }

                        if (!liveState.statusBannerMessage.isNullOrBlank()) {
                            item {
                                Card(
                                    onClick = onDismissStatusBanner,
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.primaryContainer
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = liveState.statusBannerMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }
                        }

                        if (!liveState.errorMessage.isNullOrBlank() && !isErrorQuotaRelated) {
                            item {
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.errorContainer
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp)
                                        .testTag("engine_error_banner")
                                ) {
                                    Text(
                                        text = liveState.errorMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(14.dp)
                                    )
                                }
                            }
                        }

                        if (liveState.isLoadingSlate || (liveState.isGeneratingCombos && displayedCards.isEmpty())) {
                            item {
                                LoadingSlatePlaceholderCard()
                            }
                        } else if (showHoldFireGate) {
                            item {
                                HoldFireLowEdgeCard(
                                    bestBoardEvPct = liveState.portfolio?.bestBoardEvPct ?: 0.0,
                                    hasLeanCards = displayedCards.isNotEmpty(),
                                    onInspectLeans = onToggleInspectHoldFireLeans
                                )
                            }
                        } else if (displayedCards.isEmpty()) {
                            item {
                                EmptySlatePlaceholderCard(selectedSport = liveState.selectedTickerFilter)
                            }
                        } else {
                            items(displayedCards, key = { it.cardId }) { card ->
                                val detId = recordIdResolver(card)
                                val slipHash = AutoSettlementService.cardSlipHash(card)
                                ComboSlipCard(
                                    card = card,
                                    allocatedUnits = liveState.settings.sessionSplit.unitsPerCard,
                                    totalSessionUnits = liveState.settings.sessionSplit.totalSessionUnits,
                                    isTrackedInHistory = detId in trackedIds,
                                    isSavingToHistory = detId in savingCardIds,
                                    sniperCreditsRemaining = liveState.settings.sniperCreditsRemaining,
                                    isBonusBetMode = useBonusBetMath,
                                    isLockedInBankroll = slipHash in liveState.lockedSlipHashes,
                                    onLockBetToBankroll = { stake, boost ->
                                        onLockBetToBankroll(card, stake, boost)
                                    },
                                    onSnipeClick = { onSnipeCard(card.cardId) },
                                    onOpenBreakdown = { onOpenBreakdown(card) },
                                    onSaveToHistory = { onSaveToHistory(card) },
                                    onOpenHedgeCalculator = { onOpenHedgeCalculator(card) }
                                )
                            }
                        }
                    }
                }
            }
        } else {
            // Cover Screen / Compact Pick-First Layout (Above-the-Fold Cover & Parlay Slips)
            LazyColumn(
                contentPadding = PaddingValues(bottom = 124.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("live_engine_list")
            ) {
                item {
                    CompactPickFirstHeader(
                        settings = liveState.settings,
                        tokenTelemetry = liveState.tokenTelemetry,
                        ludicrousRemainingMinutes = liveState.ludicrousRemainingMinutes,
                        lastSyncedText = liveState.lastSyncedText,
                        liveCount = liveState.liveInProgressCount,
                        upcomingCount = liveState.upcomingPreGameCount,
                        activeFeedCount = liveState.activeFeedCount,
                        isUnfoldedLayout = false,
                        onSelectDriveMode = onSelectDriveMode,
                        onOpenSettings = onOpenSettings,
                        onToggleNotifications = onToggleNotifications,
                        onSignOut = onSignOut
                    )
                }

                item {
                    SportAndModeControlBar(
                        enabledLeagues = liveState.settings.enabledLeagues,
                        selectedTickerFilter = liveState.selectedTickerFilter,
                        activeCountsBySport = liveState.activeCountsBySport,
                        engineMode = liveState.settings.engineMode,
                        autoRefreshInterval = liveState.settings.autoRefreshInterval,
                        onSelectTickerSport = onSelectTickerSport,
                        onOpenMoreSports = onOpenMoreSports,
                        onSelectMode = onSelectMode,
                        onCycleAutoRefresh = onCycleAutoRefresh
                    )
                }

                if (liveState.selectedTickerFilter?.isCollege == true) {
                    item {
                        CollegeLazyDateBar(
                            selectedOffset = liveState.selectedCollegeDateOffset,
                            onSelectOffset = onSelectCollegeDateOffset
                        )
                    }
                }

                if (liveState.selectedTickerFilter != null && liveState.filteredTickerEvents.isNotEmpty()) {
                    item {
                        LiveEdgeTickerRow(
                            events = liveState.filteredTickerEvents,
                            onEventClick = onEventClick
                        )
                    }
                }

                item {
                    PortfolioStrategyTabsAndSummaryBar(
                        selectedTab = liveState.selectedPortfolioTab,
                        splitConfig = liveState.settings.sessionSplit,
                        displayedCards = displayedCards,
                        activeCoverPlay = liveState.activeCoverPlay,
                        coverStakeUsd = liveState.resolvedCoverStakeUsd,
                        parlayRiskUsd = liveState.activeParlayRiskUsd,
                        moonshotLegCount = liveState.moonshotLegCount,
                        isBonusBetMode = liveState.isBonusBetMode,
                        onSelectTab = onSelectPortfolioTab,
                        onSelectSplit = onSelectSplit,
                        onSelectMoonshotLegCount = onSelectMoonshotLegCount,
                        onToggleBonusBetMode = onToggleBonusBetMode
                    )
                }

                if (activeHedges.isNotEmpty()) {
                    item {
                        HedgeLockGlobalAlertStrip(
                            hedge = activeHedges.first(),
                            totalCount = activeHedges.size,
                            onOpenPerformanceTab = onOpenPerformanceTab
                        )
                    }
                }

                liveState.portfolio?.coverPlan?.let { coverPlan ->
                    item {
                        CoverYourSessionCard(
                            coverPlan = coverPlan,
                            selectedStakeOption = liveState.selectedCoverStake,
                            selectedPlayIndex = liveState.selectedCoverPlayIndex,
                            resolvedStakeUsd = liveState.resolvedCoverStakeUsd,
                            parlayRiskUsd = liveState.activeParlayRiskUsd,
                            onSelectStakeOption = onSelectCoverStake,
                            onSelectPlayIndex = onSelectCoverPlayIndex,
                            onOpenLiveHedgeSheet = { onOpenHedgeCalculator(null) }
                        )
                    }
                }

                val isCompactErrorQuotaRelated = liveState.errorMessage?.let { msg ->
                    val low = msg.lowercase()
                    low.contains("quota") || low.contains("429") || low.contains("resource_exhausted")
                } == true

                if (liveState.showAiQuotaCoolingPill || isCompactErrorQuotaRelated) {
                    item {
                        com.example.ui.components.AiQuotaCoolingStatusPill()
                    }
                }

                if (!liveState.statusBannerMessage.isNullOrBlank()) {
                    item {
                        Card(
                            onClick = onDismissStatusBanner,
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = liveState.statusBannerMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                if (!liveState.errorMessage.isNullOrBlank() && !isCompactErrorQuotaRelated) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .testTag("engine_error_banner")
                        ) {
                            Text(
                                text = liveState.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                }

                if (liveState.isLoadingSlate || (liveState.isGeneratingCombos && displayedCards.isEmpty())) {
                    item {
                        LoadingSlatePlaceholderCard()
                    }
                } else if (showHoldFireGate) {
                    item {
                        HoldFireLowEdgeCard(
                            bestBoardEvPct = liveState.portfolio?.bestBoardEvPct ?: 0.0,
                            hasLeanCards = displayedCards.isNotEmpty(),
                            onInspectLeans = onToggleInspectHoldFireLeans
                        )
                    }
                } else if (displayedCards.isEmpty()) {
                    item {
                        EmptySlatePlaceholderCard(selectedSport = liveState.selectedTickerFilter)
                    }
                } else {
                    items(displayedCards, key = { it.cardId }) { card ->
                        val detId = recordIdResolver(card)
                        val slipHash = AutoSettlementService.cardSlipHash(card)
                        ComboSlipCard(
                            card = card,
                            allocatedUnits = liveState.settings.sessionSplit.unitsPerCard,
                            totalSessionUnits = liveState.settings.sessionSplit.totalSessionUnits,
                            isTrackedInHistory = detId in trackedIds,
                            isSavingToHistory = detId in savingCardIds,
                            sniperCreditsRemaining = liveState.settings.sniperCreditsRemaining,
                            isBonusBetMode = useBonusBetMath,
                            isLockedInBankroll = slipHash in liveState.lockedSlipHashes,
                            onLockBetToBankroll = { stake, boost ->
                                onLockBetToBankroll(card, stake, boost)
                            },
                            onSnipeClick = { onSnipeCard(card.cardId) },
                            onOpenBreakdown = { onOpenBreakdown(card) },
                            onSaveToHistory = { onSaveToHistory(card) },
                            onOpenHedgeCalculator = { onOpenHedgeCalculator(card) }
                        )
                    }
                }

                if (liveState.isOffHoursLookaheadMode && !liveState.isLoadingSlate) {
                    item {
                        OffHoursLookaheadHomeCard(
                            upcomingCount = liveState.upcomingPreGameCount,
                            buyLowCandidates = liveState.buyLowCandidates,
                            onOpenBuyLowTab = onOpenBuyLowTab,
                            onBuildEarlyLockNow = onBuildEarlyLockNow
                        )
                    }
                }

                if (liveState.selectedTickerFilter == null) {
                    item {
                        LiveEdgeTickerRow(
                            events = liveState.filteredTickerEvents,
                            onEventClick = onEventClick
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HedgeLockGlobalAlertStrip(
    hedge: LastLegHedgeOpportunity,
    totalCount: Int,
    onOpenPerformanceTab: () -> Unit
) {
    Card(
        onClick = onOpenPerformanceTab,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        ),
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.secondary),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("global_hedge_lock_alert")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Filled.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = if (totalCount > 1) {
                            "HEDGE LOCK AVAILABLE ($totalCount Active Slips)"
                        } else {
                            "HEDGE LOCK AVAILABLE — 1 Final Leg Remaining"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        text = "Hedge $${String.format(Locale.US, "%.2f", hedge.equalProfitHedgeStakeUsd)} on ${hedge.opposingSelectionLabel} @ ${hedge.bestOpposingSportsbook} -> Lock ${RecommendedComboCard.formatSignedUsdCents(hedge.lockedNetRiskFreeProfitUsd)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }
    }
}

@Composable
private fun HoldFireLowEdgeCard(
    bestBoardEvPct: Double,
    hasLeanCards: Boolean,
    onInspectLeans: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag("hold_fire_low_edge_card")
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "HOLD FIRE — LOW EDGE BOARD",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Capital Preservation Gate Active: Zero candidate parlays on the current slate cleared the +2.0% EV threshold (best board candidate: ${RecommendedComboCard.formatSignedPct(bestBoardEvPct)} EV after Copula & bookmaker vig).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (hasLeanCards) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onInspectLeans,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.testTag("inspect_hold_fire_leans_button")
                ) {
                    Text(
                        text = "Inspect Sub-Threshold Board Leans Anyway",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
    }
}

@Composable
private fun LoadingSlatePlaceholderCard() {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.5.dp,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = "Syncing live scoreboards, 10-book sharp consensus & +EV session portfolio…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EmptySlatePlaceholderCard(selectedSport: SportLeague? = null) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                text = if (selectedSport != null) {
                    "No priced ${selectedSport.shortBadge} parlay slips right now"
                } else {
                    stringResource(R.string.empty_slate_title)
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (selectedSport != null) {
                    "When ${selectedSport.displayName} games have verified .0/.5 bookmaker spreads, totals, or moneylines, +EV session tickets will build here automatically."
                } else {
                    stringResource(R.string.empty_slate_body)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
