package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.AutoSettlementService
import com.example.data.ComboHistoryRecord
import com.example.data.local.BankrollSlipEntity
import com.example.data.local.GlobalModifierWeightsEntity
import com.example.data.local.ModelCalibrationEntity
import com.example.data.local.ModelWeightsEntity
import com.example.data.local.ParlayLedgerEntity
import com.example.data.local.PredictionSnapshotEntity
import com.example.data.local.ShadowLegEntity
import com.example.data.local.ShadowSlipEntity
import com.example.domain.LastLegHedgeOpportunity
import com.example.domain.LocalWeightCalibrator
import com.example.model.LedgerViewMode
import com.example.model.LegSettlementStatus
import com.example.model.RecommendedComboCard
import com.example.ui.AggregatePerformanceReport
import com.example.ui.HistoryFilter
import com.example.ui.HistoryStreamState
import com.google.firebase.Timestamp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun HistoryDashboardScreen(
    historyState: HistoryStreamState,
    localLedgerSlips: List<ParlayLedgerEntity> = emptyList(),
    bankrollSlips: List<BankrollSlipEntity> = emptyList(),
    shadowSlips: List<ShadowSlipEntity> = emptyList(),
    shadowLegs: List<ShadowLegEntity> = emptyList(),
    modelCalibrations: List<ModelCalibrationEntity> = emptyList(),
    globalModifierWeights: GlobalModifierWeightsEntity = GlobalModifierWeightsEntity(),
    ledgerViewMode: LedgerViewMode = LedgerViewMode.REAL_BANKROLL,
    activeHedgeBySlipId: Map<String, LastLegHedgeOpportunity> = emptyMap(),
    nbaWeights: ModelWeightsEntity = LocalWeightCalibrator.defaultWeights("NBA"),
    nflWeights: ModelWeightsEntity = LocalWeightCalibrator.defaultWeights("NFL"),
    recentSnapshots: List<PredictionSnapshotEntity> = emptyList(),
    isGradingNow: Boolean = false,
    onSelectLedgerViewMode: (LedgerViewMode) -> Unit = {},
    onStatCorrectionOverride: (slipId: String, status: LegSettlementStatus) -> Unit = { _, _ -> },
    onDeleteBankrollSlip: (slipId: String) -> Unit = {},
    onGradeCompletedNow: () -> Unit = {},
    onResetWeightsKeepHistory: () -> Unit = {},
    onSelectFilter: (HistoryFilter) -> Unit,
    onMarkWon: (ComboHistoryRecord) -> Unit,
    onMarkLost: (ComboHistoryRecord) -> Unit,
    onDeleteRecord: (String) -> Unit,
    onDismissActionError: () -> Unit
) {
    val activeFilter = (historyState as? HistoryStreamState.Success)?.activeFilter ?: HistoryFilter.ALL
    val actionError = (historyState as? HistoryStreamState.Success)?.actionError
    val cloudRecords = (historyState as? HistoryStreamState.Success)?.records.orEmpty()
    val mirroredCloudIds = remember(bankrollSlips) {
        bankrollSlips.mapNotNull { it.firestoreMirrorId }.toSet()
    }
    // Keep any un-mirrored cloud slips visible under Real Bankroll so historical user cloud bets never vanish
    val extraCloudRecords = remember(cloudRecords, mirroredCloudIds) {
        cloudRecords.filter { it.id !in mirroredCloudIds }
    }

    val computedReport = remember(ledgerViewMode, bankrollSlips, extraCloudRecords, shadowSlips) {
        if (ledgerViewMode == LedgerViewMode.REAL_BANKROLL) {
            buildBankrollReport(bankrollSlips, extraCloudRecords)
        } else {
            buildShadowReport(shadowSlips)
        }
    }

    val filteredBankrollSlips = remember(bankrollSlips, activeFilter) {
        bankrollSlips.filter { matchesHistoryFilter(it.settlementStatus, activeFilter) }
    }
    val filteredExtraCloudRecords = remember(extraCloudRecords, activeFilter) {
        extraCloudRecords.filter { matchesHistoryFilter(it.outcomeStatus, activeFilter) }
    }
    val filteredShadowSlips = remember(shadowSlips, activeFilter) {
        shadowSlips.filter { matchesHistoryFilter(it.settlementStatus, activeFilter) }
    }

    if (historyState is HistoryStreamState.Loading && bankrollSlips.isEmpty() && shadowSlips.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Syncing Dual Ledger & running 3-Tier Auto-Settlement…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isUnfoldedDualPane = maxWidth >= 680.dp

        if (isUnfoldedDualPane) {
            // Galaxy Z Fold8 Ultra Unfolded Hinge-Safe Dual-Pane Layout (24dp Center Crease Gutter)
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
            ) {
                // Left Pane: Dual Ledger Segmented Switch + KPI Grid + Bankroll Chart + Auto-Settlement & Model IQ
                LazyColumn(
                    contentPadding = PaddingValues(top = 12.dp, bottom = 124.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .weight(0.47f)
                        .fillMaxHeight()
                ) {
                    item {
                        DualLedgerHeaderAndToggle(
                            ledgerViewMode = ledgerViewMode,
                            onSelectLedgerViewMode = onSelectLedgerViewMode,
                            horizontalPadding = 0.dp
                        )
                    }

                    if (!actionError.isNullOrBlank()) {
                        item {
                            Card(
                                onClick = onDismissActionError,
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = actionError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }

                    item {
                        PerformanceSummaryHeader(
                            report = computedReport,
                            ledgerViewMode = ledgerViewMode,
                            horizontalPadding = 0.dp
                        )
                    }

                    item {
                        EventDrivenAutoSettlementBanner(
                            shadowLegs = shadowLegs,
                            modelCalibrations = modelCalibrations,
                            localLedgerSlips = localLedgerSlips,
                            nbaWeights = nbaWeights,
                            nflWeights = nflWeights,
                            recentSnapshots = recentSnapshots,
                            horizontalPadding = 0.dp
                        )
                    }

                    item {
                        CollapsibleModelIqCard(
                            nbaWeights = nbaWeights,
                            nflWeights = nflWeights,
                            recentSnapshots = recentSnapshots,
                            shadowLegs = shadowLegs,
                            modelCalibrations = modelCalibrations,
                            globalModifierWeights = globalModifierWeights,
                            isGradingNow = isGradingNow,
                            onGradeCompletedNow = onGradeCompletedNow,
                            onResetWeightsKeepHistory = onResetWeightsKeepHistory
                        )
                    }
                }

                // 24dp Hinge-Safe Center Crease Gutter
                Spacer(modifier = Modifier.width(24.dp))

                // Right Pane: Filter Chips + Active Hedge Alerts + Dual Ledger Slips
                LazyColumn(
                    contentPadding = PaddingValues(top = 12.dp, bottom = 124.dp),
                    modifier = Modifier
                        .weight(0.53f)
                        .fillMaxHeight()
                        .testTag("history_dashboard_list")
                ) {
                    item {
                        HistoryFilterChipRow(
                            activeFilter = activeFilter,
                            onSelectFilter = onSelectFilter,
                            horizontalPadding = 0.dp
                        )
                    }

                    if (ledgerViewMode == LedgerViewMode.REAL_BANKROLL) {
                        if (filteredBankrollSlips.isEmpty() && filteredExtraCloudRecords.isEmpty()) {
                            item {
                                EmptyHistoryPlaceholder(
                                    activeFilter = activeFilter,
                                    ledgerViewMode = ledgerViewMode,
                                    horizontalPadding = 0.dp
                                )
                            }
                        } else {
                            items(filteredBankrollSlips, key = { it.slipId }) { slip ->
                                BankrollSlipCard(
                                    slip = slip,
                                    hedgeOpportunity = activeHedgeBySlipId[slip.slipId],
                                    onStatCorrectionOverride = { status ->
                                        onStatCorrectionOverride(slip.slipId, status)
                                    },
                                    onDelete = { onDeleteBankrollSlip(slip.slipId) },
                                    horizontalPadding = 0.dp
                                )
                            }
                            items(filteredExtraCloudRecords, key = { "cloud_${it.id}" }) { record ->
                                LegacyCloudSlipCard(
                                    record = record,
                                    onStatCorrectionWon = { onMarkWon(record) },
                                    onStatCorrectionLost = { onMarkLost(record) },
                                    onDelete = { onDeleteRecord(record.id) },
                                    horizontalPadding = 0.dp
                                )
                            }
                        }
                    } else {
                        if (filteredShadowSlips.isEmpty()) {
                            item {
                                EmptyHistoryPlaceholder(
                                    activeFilter = activeFilter,
                                    ledgerViewMode = ledgerViewMode,
                                    horizontalPadding = 0.dp
                                )
                            }
                        } else {
                            items(filteredShadowSlips, key = { it.slipHash }) { slip ->
                                ShadowSlipCard(
                                    slip = slip,
                                    horizontalPadding = 0.dp
                                )
                            }
                        }
                    }
                }
            }
        } else {
            // Cover Screen / Compact Single-Column Layout
            LazyColumn(
                contentPadding = PaddingValues(bottom = 124.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("history_dashboard_list")
            ) {
                item {
                    DualLedgerHeaderAndToggle(
                        ledgerViewMode = ledgerViewMode,
                        onSelectLedgerViewMode = onSelectLedgerViewMode,
                        horizontalPadding = 16.dp
                    )
                }

                if (!actionError.isNullOrBlank()) {
                    item {
                        Card(
                            onClick = onDismissActionError,
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = actionError,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                item {
                    PerformanceSummaryHeader(
                        report = computedReport,
                        ledgerViewMode = ledgerViewMode
                    )
                }

                item {
                    EventDrivenAutoSettlementBanner(
                        shadowLegs = shadowLegs,
                        modelCalibrations = modelCalibrations,
                        localLedgerSlips = localLedgerSlips,
                        nbaWeights = nbaWeights,
                        nflWeights = nflWeights,
                        recentSnapshots = recentSnapshots
                    )
                }

                item {
                    CollapsibleModelIqCard(
                        nbaWeights = nbaWeights,
                        nflWeights = nflWeights,
                        recentSnapshots = recentSnapshots,
                        shadowLegs = shadowLegs,
                        modelCalibrations = modelCalibrations,
                        globalModifierWeights = globalModifierWeights,
                        isGradingNow = isGradingNow,
                        onGradeCompletedNow = onGradeCompletedNow,
                        onResetWeightsKeepHistory = onResetWeightsKeepHistory,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                }

                item {
                    HistoryFilterChipRow(
                        activeFilter = activeFilter,
                        onSelectFilter = onSelectFilter
                    )
                }

                if (ledgerViewMode == LedgerViewMode.REAL_BANKROLL) {
                    if (filteredBankrollSlips.isEmpty() && filteredExtraCloudRecords.isEmpty()) {
                        item {
                            EmptyHistoryPlaceholder(
                                activeFilter = activeFilter,
                                ledgerViewMode = ledgerViewMode
                            )
                        }
                    } else {
                        items(filteredBankrollSlips, key = { it.slipId }) { slip ->
                            BankrollSlipCard(
                                slip = slip,
                                hedgeOpportunity = activeHedgeBySlipId[slip.slipId],
                                onStatCorrectionOverride = { status ->
                                    onStatCorrectionOverride(slip.slipId, status)
                                },
                                onDelete = { onDeleteBankrollSlip(slip.slipId) }
                            )
                        }
                        items(filteredExtraCloudRecords, key = { "cloud_${it.id}" }) { record ->
                            LegacyCloudSlipCard(
                                record = record,
                                onStatCorrectionWon = { onMarkWon(record) },
                                onStatCorrectionLost = { onMarkLost(record) },
                                onDelete = { onDeleteRecord(record.id) }
                            )
                        }
                    }
                } else {
                    if (filteredShadowSlips.isEmpty()) {
                        item {
                            EmptyHistoryPlaceholder(
                                activeFilter = activeFilter,
                                ledgerViewMode = ledgerViewMode
                            )
                        }
                    } else {
                        items(filteredShadowSlips, key = { it.slipHash }) { slip ->
                            ShadowSlipCard(slip = slip)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DualLedgerHeaderAndToggle(
    ledgerViewMode: LedgerViewMode,
    onSelectLedgerViewMode: (LedgerViewMode) -> Unit,
    horizontalPadding: androidx.compose.ui.unit.Dp
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 10.dp)
    ) {
        Text(
            text = "Zero-Touch Performance & Dual Ledger",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            text = if (ledgerViewMode == LedgerViewMode.REAL_BANKROLL) {
                "Real Bankroll: Only bets explicitly locked with [ Lock Bet ($ Stake) ] • 100% 3-tier auto-settled with Push/Void repricing & Live Last-Leg Hedge alerts."
            } else {
                "Shadow IQ: Every unique recommended slip & leg deduplicated by legHash for unpolluted Platt calibration & CLV tracking."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(10.dp))

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ledger_mode_toggle")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LedgerViewMode.entries.forEach { mode ->
                    val selected = ledgerViewMode == mode
                    Surface(
                        onClick = { onSelectLedgerViewMode(mode) },
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(9.dp),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag(
                                if (mode == LedgerViewMode.REAL_BANKROLL) {
                                    "ledger_tab_real_bankroll"
                                } else {
                                    "ledger_tab_shadow_iq"
                                }
                            )
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp)
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BankrollSlipCard(
    slip: BankrollSlipEntity,
    hedgeOpportunity: LastLegHedgeOpportunity?,
    onStatCorrectionOverride: (LegSettlementStatus) -> Unit,
    onDelete: () -> Unit,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp
) {
    var overflowExpanded by remember { mutableStateOf(false) }
    val legs = remember(slip.legsJson) {
        AutoSettlementService.decodeGradedLegsStatic(slip.legsJson)
    }
    val formattedDate = remember(slip.createdAtMs) {
        SimpleDateFormat("MMM d, h:mm a z", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }.format(Date(slip.createdAtMs))
    }

    val statusColor = when (slip.settlementStatus) {
        "WON" -> MaterialTheme.colorScheme.secondary
        "LOST" -> MaterialTheme.colorScheme.error
        "PUSH", "VOID" -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.tertiary
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (hedgeOpportunity != null) 1.5.dp else 1.dp,
            color = when {
                hedgeOpportunity != null -> MaterialTheme.colorScheme.secondary
                slip.settlementStatus == "WON" -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)
                slip.settlementStatus == "LOST" -> MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                else -> MaterialTheme.colorScheme.outline
            }
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 6.dp)
            .testTag("bankroll_slip_card_${slip.slipId}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        color = statusColor.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = if (slip.isStatCorrectionOverride) {
                                "${slip.settlementStatus} (OVERRIDE)"
                            } else {
                                slip.settlementStatus
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = statusColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    if (slip.profitBoostPct > 0) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "+${slip.profitBoostPct}% BOOST",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = formattedDate,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Tucked-away overflow menu ONLY (no primary Mark Won / Mark Lost buttons)
                Box {
                    IconButton(
                        onClick = { overflowExpanded = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("stat_correction_menu_${slip.slipId}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreHoriz,
                            contentDescription = "Stat Correction Override menu",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    DropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Stat Correction: Mark Won") },
                            onClick = {
                                overflowExpanded = false
                                onStatCorrectionOverride(LegSettlementStatus.WON)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Stat Correction: Mark Lost") },
                            onClick = {
                                overflowExpanded = false
                                onStatCorrectionOverride(LegSettlementStatus.LOST)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Stat Correction: Push (1.00x)") },
                            onClick = {
                                overflowExpanded = false
                                onStatCorrectionOverride(LegSettlementStatus.PUSH)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Stat Correction: Void / Walkover") },
                            onClick = {
                                overflowExpanded = false
                                onStatCorrectionOverride(LegSettlementStatus.VOID)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Reset to Auto-Settlement Pending") },
                            onClick = {
                                overflowExpanded = false
                                onStatCorrectionOverride(LegSettlementStatus.PENDING)
                            }
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Delete Slip from Bankroll",
                                    color = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = {
                                overflowExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }

            Text(
                text = slip.cardTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            val effAmOdds = RecommendedComboCard.decimalToAmericanOdds(slip.effectiveDecimalOdds.coerceAtLeast(1.01))
            val repricedNote = if (abs(slip.effectiveDecimalOdds - slip.originalDecimalOdds) > 0.03 && slip.effectiveDecimalOdds > 0.0) {
                " (Repriced from ${String.format(Locale.US, "%.2fx", slip.originalDecimalOdds)})"
            } else {
                ""
            }
            Text(
                text = "$${String.format(Locale.US, "%.2f", slip.stakeUsd)} Stake • $effAmOdds (${String.format(Locale.US, "%.2fx", slip.effectiveDecimalOdds)})$repricedNote • ${slip.bookmakerSummary}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )

            // V7 AUTOMATIC LIVE LAST-LEG HEDGE CALCULATOR BANNER
            if (hedgeOpportunity != null) {
                Spacer(modifier = Modifier.height(10.dp))
                HedgeLockAvailableCard(hedge = hedgeOpportunity)
            }

            Spacer(modifier = Modifier.height(10.dp))

            legs.forEach { leg ->
                val legColor = when (leg.settlementStatus) {
                    LegSettlementStatus.WON -> MaterialTheme.colorScheme.secondary
                    LegSettlementStatus.LOST -> MaterialTheme.colorScheme.error
                    LegSettlementStatus.PUSH, LegSettlementStatus.VOID -> MaterialTheme.colorScheme.primary
                    LegSettlementStatus.PENDING -> MaterialTheme.colorScheme.tertiary
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "[${leg.sportBadge}] ${leg.matchup} • ${leg.selectionLabel} (${RecommendedComboCard.formatAmericanOdds(leg.americanOdds)})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (!leg.resolvedScoreSummary.isNullOrBlank()) {
                            Text(
                                text = "${leg.resolvedScoreSummary}${leg.resolutionTier?.let { " • $it" }.orEmpty()}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        color = legColor.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = when (leg.settlementStatus) {
                                LegSettlementStatus.PUSH -> "PUSH 1.00x"
                                LegSettlementStatus.VOID -> "VOID 1.00x"
                                else -> leg.settlementStatus.name
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = legColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (slip.settlementStatus == "PENDING") {
                    val openPotentialNet = slip.grossPayoutUsd - slip.stakeUsd
                    Text(
                        text = "Auto-Settlement Active (ESPN -> Odds API -> Grounded Flash)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "To Win ${RecommendedComboCard.formatSignedUsdCents(openPotentialNet)}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary
                    )
                } else {
                    val roi = if (slip.stakeUsd > 0.0) (slip.netProfitUsd / slip.stakeUsd) * 100.0 else 0.0
                    Text(
                        text = "Settled (${slip.settlementStatus})",
                        style = MaterialTheme.typography.labelMedium,
                        color = statusColor
                    )
                    Text(
                        text = "${RecommendedComboCard.formatSignedUsdCents(slip.netProfitUsd)} (${RecommendedComboCard.formatSignedPct(roi)} ROI)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = statusColor
                    )
                }
            }
        }
    }
}

@Composable
fun HedgeLockAvailableCard(
    hedge: LastLegHedgeOpportunity,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.82f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.secondary),
        modifier = modifier
            .fillMaxWidth()
            .testTag("hedge_lock_banner_${hedge.slipId}")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "HEDGE LOCK AVAILABLE",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                Text(
                    text = "${hedge.bestOpposingSportsbook} (${RecommendedComboCard.formatAmericanOdds(hedge.opposingAmericanOdds)})",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Final Pending Leg: ${hedge.remainingLeg.selectionLabel} • Opposing Side: ${hedge.opposingSelectionLabel}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Equal-Profit Hedge Stake",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        text = "$${String.format(Locale.US, "%.2f", hedge.equalProfitHedgeStakeUsd)}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Locked Risk-Free Profit",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        text = RecommendedComboCard.formatSignedUsdCents(hedge.lockedNetRiskFreeProfitUsd),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Breakeven Free-Roll",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Text(
                        text = "$${String.format(Locale.US, "%.2f", hedge.breakevenFreerollStakeUsd)}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }
    }
}

@Composable
private fun ShadowSlipCard(
    slip: ShadowSlipEntity,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp
) {
    val legs = remember(slip.legsJson) {
        AutoSettlementService.decodeGradedLegsStatic(slip.legsJson)
    }
    val formattedDate = remember(slip.createdAtMs) {
        SimpleDateFormat("MMM d, h:mm a z", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }.format(Date(slip.createdAtMs))
    }
    val statusColor = when (slip.settlementStatus) {
        "WON" -> MaterialTheme.colorScheme.secondary
        "LOST" -> MaterialTheme.colorScheme.error
        "PUSH", "VOID" -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.tertiary
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 6.dp)
            .testTag("shadow_slip_card_${slip.slipHash.hashCode()}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        color = statusColor.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "SHADOW • ${slip.settlementStatus}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = statusColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = formattedDate,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = Icons.Filled.Verified,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = slip.cardTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Model ${slip.modelProjectedHitPct}% • ${RecommendedComboCard.formatSignedPct(slip.evPercent)} EV • ${String.format(Locale.US, "%.2fx", slip.effectiveDecimalOdds)} • Deduplicated Calibration Slip",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(8.dp))
            legs.forEach { leg ->
                Text(
                    text = "• [${leg.sportBadge}] ${leg.selectionLabel} (${leg.settlementStatus}${leg.resolvedScoreSummary?.let { ": $it" }.orEmpty()})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 2.dp)
                )
            }

            if (slip.settlementStatus != "PENDING") {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Paper Result ($${slip.virtualStakeUsd.roundToInt()} unit): ${RecommendedComboCard.formatSignedUsdCents(slip.virtualNetProfitUsd)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = statusColor
                )
            }
        }
    }
}

@Composable
private fun LegacyCloudSlipCard(
    record: ComboHistoryRecord,
    onStatCorrectionWon: () -> Unit,
    onStatCorrectionLost: () -> Unit,
    onDelete: () -> Unit,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp
) {
    var overflowExpanded by remember { mutableStateOf(false) }
    val formattedDate = remember(record.createdAt) {
        val dateFormatter = SimpleDateFormat("MMM d, h:mm a z", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }
        dateFormatter.format((record.createdAt ?: Timestamp.now()).toDate())
    }

    val statusColor = when (record.outcomeStatus) {
        "WON" -> MaterialTheme.colorScheme.secondary
        "LOST" -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.tertiary
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = 1.dp,
            color = when (record.outcomeStatus) {
                "WON" -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
                "LOST" -> MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                else -> MaterialTheme.colorScheme.outline
            }
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 6.dp)
            .testTag("history_record_card_${record.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        color = statusColor.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = record.outcomeStatus,
                            style = MaterialTheme.typography.labelSmall,
                            color = statusColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = formattedDate,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Box {
                    IconButton(
                        onClick = { overflowExpanded = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("stat_correction_menu_${record.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreHoriz,
                            contentDescription = "Stat Correction Override menu",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    DropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false }
                    ) {
                        if (record.outcomeStatus == "PENDING") {
                            DropdownMenuItem(
                                text = { Text("Stat Correction: Mark Won") },
                                onClick = {
                                    overflowExpanded = false
                                    onStatCorrectionWon()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Stat Correction: Mark Lost") },
                                onClick = {
                                    overflowExpanded = false
                                    onStatCorrectionLost()
                                }
                            )
                            HorizontalDivider()
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Delete Cloud Archive Record",
                                    color = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = {
                                overflowExpanded = false
                                onDelete()
                            }
                        )
                    }
                }
            }

            Text(
                text = record.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            val amOdds = RecommendedComboCard.decimalToAmericanOdds(record.combinedMultiplier)
            Text(
                text = "$${record.allocatedUnits.toInt()} Stake • $amOdds (${record.combinedMultiplier}x) • Model ${record.modelProjectedHitPct}% Hit",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(10.dp))

            record.legsSummary.forEach { legLine ->
                Text(
                    text = "• $legLine",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 2.dp)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(8.dp))

            if (record.outcomeStatus == "PENDING") {
                Text(
                    text = "Cloud Archive Pending • Use ⋯ menu for Stat Correction Override if needed.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                val netDollarText = RecommendedComboCard.formatSignedUsd(record.netUnitsResult)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Settled Outcome: ${record.outcomeStatus}",
                        style = MaterialTheme.typography.labelMedium,
                        color = statusColor
                    )
                    Text(
                        text = "$netDollarText (${RecommendedComboCard.formatSignedPct(record.roiPct)} ROI)",
                        style = MaterialTheme.typography.labelLarge,
                        color = statusColor
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryFilterChipRow(
    activeFilter: HistoryFilter,
    onSelectFilter: (HistoryFilter) -> Unit,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HistoryFilter.entries.forEach { filter ->
            val selected = activeFilter == filter
            FilterChip(
                selected = selected,
                onClick = { onSelectFilter(filter) },
                label = {
                    Text(
                        text = filter.label,
                        style = MaterialTheme.typography.labelMedium
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier.testTag("history_filter_${filter.name.lowercase()}")
            )
        }
    }
}

@Composable
private fun PerformanceSummaryHeader(
    report: AggregatePerformanceReport,
    ledgerViewMode: LedgerViewMode,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp
) {
    val netPositive = report.totalNetUnits >= 0.0
    val roiPositive = report.averageRoiPct >= 0.0
    val profitTitle = if (ledgerViewMode == LedgerViewMode.REAL_BANKROLL) {
        "REAL NET PROFIT"
    } else {
        "SHADOW PAPER P&L"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val netFormatted = RecommendedComboCard.formatSignedUsd(report.totalNetUnits)
            MetricKpiCard(
                label = profitTitle,
                value = netFormatted,
                subtext = "Gross Won: ${RecommendedComboCard.formatSignedUsd(report.totalUnitsWonGross)}",
                accentColor = if (netPositive) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    MaterialTheme.colorScheme.error
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("kpi_total_units")
            )

            MetricKpiCard(
                label = "WIN PERCENTAGE",
                value = "${report.winPercentage}%",
                subtext = "${report.wonCount}W - ${report.lostCount}L (${report.pendingCount} Open)",
                accentColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .weight(1f)
                    .testTag("kpi_win_percentage")
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MetricKpiCard(
                label = "AVERAGE ROI",
                value = "${if (roiPositive) "+" else ""}${report.averageRoiPct}%",
                subtext = "Across ${report.settledCount} auto-settled slips",
                accentColor = if (roiPositive) {
                    MaterialTheme.colorScheme.secondary
                } else {
                    MaterialTheme.colorScheme.error
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("kpi_average_roi")
            )

            MetricKpiCard(
                label = if (ledgerViewMode == LedgerViewMode.REAL_BANKROLL) "LOCKED BETS" else "UNIQUE SHADOW SLIPS",
                value = report.totalTracked.toString(),
                subtext = "${report.settledCount} Settled • ${report.pendingCount} Pending",
                accentColor = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier
                    .weight(1f)
                    .testTag("kpi_total_tracked")
            )
        }

        // Cumulative Net Units & ROI Trajectory Chart
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("cumulative_roi_chart")
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (ledgerViewMode == LedgerViewMode.REAL_BANKROLL) {
                            "Cumulative Real Bankroll Over Time ($)"
                        } else {
                            "Cumulative Shadow Calibration Curve ($)"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (report.cumulativeNetSeries.size >= 2) {
                            "${report.settledCount} Auto-Settled Points"
                        } else {
                            "Auto-settles on final whistle"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (report.cumulativeNetSeries.size < 2) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp)
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(10.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (ledgerViewMode == LedgerViewMode.REAL_BANKROLL) {
                                "Tap 'Lock Bet ($ Stake)' on any slip in Live Engine — 3-Tier Auto-Settlement plots your real bankroll curve automatically."
                            } else {
                                "Unique Shadow IQ slips auto-settle after games go Final to plot calibration ROI."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                } else {
                    CumulativeUnitsCanvasChart(
                        points = report.cumulativeNetSeries,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(130.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricKpiCard(
    label: String,
    value: String,
    subtext: String,
    accentColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium,
                color = accentColor
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtext,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CumulativeUnitsCanvasChart(
    points: List<Double>,
    modifier: Modifier = Modifier
) {
    val lineColor = if ((points.lastOrNull() ?: 0.0) >= 0.0) {
        MaterialTheme.colorScheme.secondary
    } else {
        MaterialTheme.colorScheme.error
    }
    val zeroLineColor = MaterialTheme.colorScheme.outlineVariant

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val padVertical = 14.dp.toPx()
        val padHorizontal = 8.dp.toPx()
        val usableW = (w - padHorizontal * 2).coerceAtLeast(1f)
        val usableH = (h - padVertical * 2).coerceAtLeast(1f)

        val minVal = minOf(0.0, points.minOrNull() ?: 0.0)
        val maxVal = maxOf(10.0, points.maxOrNull() ?: 10.0)
        val range = (maxVal - minVal).takeIf { it > 0.001 } ?: 10.0

        fun yFor(v: Double): Float {
            val normalized = ((v - minVal) / range).toFloat()
            return (h - padVertical) - (normalized * usableH)
        }

        val zeroY = yFor(0.0)
        drawLine(
            color = zeroLineColor,
            start = Offset(padHorizontal, zeroY),
            end = Offset(w - padHorizontal, zeroY),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
        )

        val stepX = usableW / (points.size - 1).coerceAtLeast(1)
        val linePath = Path()
        val fillPath = Path()

        points.forEachIndexed { idx, value ->
            val x = padHorizontal + idx * stepX
            val y = yFor(value)
            if (idx == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, zeroY)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
            if (idx == points.lastIndex) {
                fillPath.lineTo(x, zeroY)
                fillPath.close()
            }
        }

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    lineColor.copy(alpha = 0.30f),
                    lineColor.copy(alpha = 0.02f)
                )
            )
        )

        drawPath(
            path = linePath,
            color = lineColor,
            style = Stroke(
                width = 2.8.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )

        points.forEachIndexed { idx, value ->
            val x = padHorizontal + idx * stepX
            val y = yFor(value)
            drawCircle(
                color = lineColor,
                radius = 4.dp.toPx(),
                center = Offset(x, y)
            )
        }
    }
}

@Composable
private fun EmptyHistoryPlaceholder(
    activeFilter: HistoryFilter,
    ledgerViewMode: LedgerViewMode,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 12.dp)
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Filled.History,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp)
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = when {
                    activeFilter != HistoryFilter.ALL -> "No ${activeFilter.label} Slips"
                    ledgerViewMode == LedgerViewMode.REAL_BANKROLL -> "No Locked Real-Bankroll Bets Yet"
                    else -> "No Shadow IQ Calibration Slips Yet"
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (ledgerViewMode == LedgerViewMode.REAL_BANKROLL) {
                    "Tap 'Lock Bet ($ Stake)' on any parlay in the Live Engine tab to track real cash bets with 3-tier auto-settlement & live last-leg hedge alerts."
                } else {
                    "Every unique recommended leg and slip is automatically logged here without refresh duplicates to calibrate Platt probabilities & CLV."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EventDrivenAutoSettlementBanner(
    shadowLegs: List<ShadowLegEntity>,
    modelCalibrations: List<ModelCalibrationEntity>,
    localLedgerSlips: List<ParlayLedgerEntity>,
    nbaWeights: ModelWeightsEntity,
    nflWeights: ModelWeightsEntity,
    recentSnapshots: List<PredictionSnapshotEntity>,
    horizontalPadding: androidx.compose.ui.unit.Dp = 16.dp
) {
    val settledShadowLegs = shadowLegs.filter { it.settlementStatus == "WON" || it.settlementStatus == "LOST" }
    val pendingShadowLegsCount = shadowLegs.count { it.settlementStatus == "PENDING" }
    val shadowWins = settledShadowLegs.count { it.settlementStatus == "WON" }
    val perLegHitPctText = if (settledShadowLegs.isNotEmpty()) {
        String.format(
            Locale.US,
            "%.1f%% (%d/%d)",
            (shadowWins * 100.0) / settledShadowLegs.size,
            shadowWins,
            settledShadowLegs.size
        )
    } else {
        val totalLegHits = nbaWeights.spreadWins + nbaWeights.totalWins + nflWeights.spreadWins + nflWeights.totalWins
        val totalLegGraded = totalLegHits + nbaWeights.spreadLosses + nbaWeights.totalLosses +
            nflWeights.spreadLosses + nflWeights.totalLosses
        if (totalLegGraded > 0) {
            String.format(Locale.US, "%.1f%% (%d/%d)", (totalLegHits * 100.0) / totalLegGraded, totalLegHits, totalLegGraded)
        } else {
            "Awaiting Finals"
        }
    }

    val clvSamples = shadowLegs.mapNotNull { it.clvDelta }
    val avgClvText = when {
        clvSamples.isNotEmpty() -> String.format(Locale.US, "%+.2f%% Sharp CLV", clvSamples.average() * 100.0)
        modelCalibrations.any { it.clvSampleCount > 0 } -> {
            val totalClvSum = modelCalibrations.sumOf { it.clvSum }
            val totalClvCnt = modelCalibrations.sumOf { it.clvSampleCount }.coerceAtLeast(1)
            String.format(Locale.US, "%+.2f%% Sharp CLV", (totalClvSum / totalClvCnt) * 100.0)
        }
        else -> {
            val gradedSnapClv = recentSnapshots.mapNotNull { it.clvSpreadDelta }
            if (gradedSnapClv.isNotEmpty()) String.format(Locale.US, "%+.2f pts", gradedSnapClv.average())
            else "+0.00% CLV"
        }
    }

    val totalCalGraded = modelCalibrations.sumOf { it.gradedCount }
    val meanBrier = if (totalCalGraded > 0) {
        modelCalibrations.sumOf { it.brierSum } / totalCalGraded.toDouble()
    } else {
        ((nbaWeights.rollingBrierScore + nflWeights.rollingBrierScore) / 2.0)
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 6.dp)
            .testTag("nightly_autopsy_clv_banner")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "3-Tier Event-Driven Auto-Settlement & Platt CLV",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${settledShadowLegs.size} Graded Legs • $pendingShadowLegsCount Open",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = String.format(
                    Locale.US,
                    "Shadow Leg Hit: %s • %s • Platt Brier: %.3f (%d legacy slips)",
                    perLegHitPctText,
                    avgClvText,
                    meanBrier,
                    localLedgerSlips.size
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary
            )
        }
    }
}

private fun matchesHistoryFilter(status: String, filter: HistoryFilter): Boolean {
    return when (filter) {
        HistoryFilter.ALL -> true
        HistoryFilter.PENDING -> status == "PENDING"
        HistoryFilter.WON -> status == "WON"
        HistoryFilter.LOST -> status == "LOST"
    }
}

private fun buildBankrollReport(
    bankrollSlips: List<BankrollSlipEntity>,
    extraCloudRecords: List<ComboHistoryRecord>
): AggregatePerformanceReport {
    data class NormalizedSlipRow(
        val status: String,
        val stake: Double,
        val net: Double,
        val timestampMs: Long
    )

    val rows = buildList {
        for (b in bankrollSlips) {
            add(
                NormalizedSlipRow(
                    status = b.settlementStatus,
                    stake = b.stakeUsd,
                    net = b.netProfitUsd,
                    timestampMs = b.settledAtMs ?: b.createdAtMs
                )
            )
        }
        for (c in extraCloudRecords) {
            add(
                NormalizedSlipRow(
                    status = c.outcomeStatus,
                    stake = c.allocatedUnits,
                    net = c.netUnitsResult,
                    timestampMs = (c.updatedAt ?: c.createdAt)?.toDate()?.time ?: 0L
                )
            )
        }
    }

    val settled = rows.filter { it.status != "PENDING" }.sortedBy { it.timestampMs }
    val won = settled.count { it.status == "WON" }
    val lost = settled.count { it.status == "LOST" }
    val pending = rows.count { it.status == "PENDING" }
    val decided = won + lost
    val winPct = if (decided > 0) ((won.toDouble() / decided.toDouble()) * 1000.0).roundToInt() / 10.0 else 0.0
    val netTotal = ((settled.sumOf { it.net } * 10.0).roundToInt() / 10.0)
    val grossWon = ((settled.filter { it.net > 0.0 }.sumOf { it.net } * 10.0).roundToInt() / 10.0)
    val totalStaked = settled.sumOf { it.stake }
    val avgRoi = if (totalStaked > 0.0) (((netTotal / totalStaked) * 1000.0).roundToInt() / 10.0) else 0.0

    var running = 0.0
    val series = mutableListOf(0.0)
    settled.forEach { r ->
        running += r.net
        series.add((running * 10.0).roundToInt() / 10.0)
    }

    return AggregatePerformanceReport(
        totalTracked = rows.size,
        settledCount = settled.size,
        wonCount = won,
        lostCount = lost,
        pendingCount = pending,
        winPercentage = winPct,
        totalNetUnits = netTotal,
        totalUnitsWonGross = grossWon,
        averageRoiPct = avgRoi,
        cumulativeNetSeries = series
    )
}

private fun buildShadowReport(shadowSlips: List<ShadowSlipEntity>): AggregatePerformanceReport {
    val settled = shadowSlips.filter { it.settlementStatus != "PENDING" }
        .sortedBy { it.settledAtMs ?: it.createdAtMs }
    val won = settled.count { it.settlementStatus == "WON" }
    val lost = settled.count { it.settlementStatus == "LOST" }
    val pending = shadowSlips.count { it.settlementStatus == "PENDING" }
    val decided = won + lost
    val winPct = if (decided > 0) ((won.toDouble() / decided.toDouble()) * 1000.0).roundToInt() / 10.0 else 0.0
    val netTotal = ((settled.sumOf { it.virtualNetProfitUsd } * 10.0).roundToInt() / 10.0)
    val grossWon = ((settled.filter { it.virtualNetProfitUsd > 0.0 }.sumOf { it.virtualNetProfitUsd } * 10.0).roundToInt() / 10.0)
    val totalStaked = settled.sumOf { it.virtualStakeUsd }
    val avgRoi = if (totalStaked > 0.0) (((netTotal / totalStaked) * 1000.0).roundToInt() / 10.0) else 0.0

    var running = 0.0
    val series = mutableListOf(0.0)
    settled.forEach { s ->
        running += s.virtualNetProfitUsd
        series.add((running * 10.0).roundToInt() / 10.0)
    }

    return AggregatePerformanceReport(
        totalTracked = shadowSlips.size,
        settledCount = settled.size,
        wonCount = won,
        lostCount = lost,
        pendingCount = pending,
        winPercentage = winPct,
        totalNetUnits = netTotal,
        totalUnitsWonGross = grossWon,
        averageRoiPct = avgRoi,
        cumulativeNetSeries = series
    )
}
