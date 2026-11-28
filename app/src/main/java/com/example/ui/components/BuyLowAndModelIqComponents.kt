package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoGraph
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.AutoSettlementService
import com.example.data.local.GlobalModifierWeightsEntity
import com.example.data.local.ModelCalibrationEntity
import com.example.data.local.ModelWeightsEntity
import com.example.data.local.PredictionSnapshotEntity
import com.example.data.local.ShadowLegEntity
import com.example.domain.LocalWeightCalibrator
import com.example.model.BuyLowCandidate
import com.example.model.DepressedFutureProfile
import com.example.model.ProfitBoostOption
import com.example.model.RecommendedComboCard
import com.example.ui.DataCacheTelemetry
import com.example.ui.ZeroBiasUiState
import java.util.Locale

@Composable
fun BuyLowLookaheadScreen(
    liveState: ZeroBiasUiState,
    trackedIds: Set<String>,
    savingCardIds: Set<String>,
    recordIdResolver: (RecommendedComboCard) -> String,
    onToggleCandidate: (String) -> Unit,
    onBuildEarlyLockSlip: () -> Unit,
    onScanDepressedFutures: () -> Unit,
    onSnipeFutures: () -> Unit,
    onSnipeCard: (String) -> Unit,
    onOpenBreakdown: (RecommendedComboCard) -> Unit,
    onSaveToHistory: (RecommendedComboCard) -> Unit,
    onLockBetToBankroll: ((RecommendedComboCard, Double, ProfitBoostOption) -> Unit)? = null,
    onOpenHedgeCalculator: (RecommendedComboCard) -> Unit = {}
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isUnfoldedDualPane = maxWidth >= 680.dp

        if (isUnfoldedDualPane) {
            // Galaxy Z Fold8 Ultra Unfolded Hinge-Safe Dual-Pane Layout (24.dp center crease gutter)
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
                    .testTag("buy_low_lookahead_list")
            ) {
                // Left Pane: Bounce-Back Matchup Scanner
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 124.dp, top = 8.dp),
                    modifier = Modifier
                        .weight(0.50f)
                        .fillMaxHeight()
                ) {
                    item {
                        BuyLowHeaderAndActions(
                            liveState = liveState,
                            onBuildEarlyLockSlip = onBuildEarlyLockSlip,
                            onScanDepressedFutures = onScanDepressedFutures,
                            horizontalPad = 0.dp
                        )
                    }
                    item {
                        Text(
                            text = "Upcoming Bounce-Back & Discounted Lookahead Spots (${liveState.buyLowCandidates.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                    if (liveState.buyLowCandidates.isEmpty()) {
                        item {
                            EmptyBuyLowPlaceholder(horizontalPad = 0.dp)
                        }
                    } else {
                        items(liveState.buyLowCandidates, key = { "${it.eventId}_${it.targetTeamAbbr}" }) { cand ->
                            BuyLowCandidateCard(
                                candidate = cand,
                                isSelected = cand.eventId in liveState.selectedBuyLowEventIds,
                                onToggleSelect = { onToggleCandidate(cand.eventId) },
                                horizontalPad = 0.dp
                            )
                        }
                    }
                }

                // 24.dp Hinge-Safe Crease Gutter
                Spacer(modifier = Modifier.width(24.dp))

                // Right Pane: Early-Lock Parlay Tickets + Discounted Title & Division Contenders
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 124.dp, top = 8.dp),
                    modifier = Modifier
                        .weight(0.50f)
                        .fillMaxHeight()
                ) {
                    item {
                        Text(
                            text = "Early-Lock Slips & Discounted Contenders",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }

                    if (liveState.earlyLockLookaheadCards.isNotEmpty()) {
                        items(liveState.earlyLockLookaheadCards, key = { it.cardId }) { card ->
                            val detId = recordIdResolver(card)
                            val slipHash = AutoSettlementService.cardSlipHash(card)
                            ComboSlipCard(
                                card = card,
                                allocatedUnits = liveState.settings.sessionSplit.unitsPerCard,
                                totalSessionUnits = liveState.settings.sessionSplit.totalSessionUnits,
                                isTrackedInHistory = detId in trackedIds,
                                isSavingToHistory = detId in savingCardIds,
                                sniperCreditsRemaining = liveState.settings.sniperCreditsRemaining,
                                isLockedInBankroll = slipHash in liveState.lockedSlipHashes,
                                onLockBetToBankroll = onLockBetToBankroll?.let { cb ->
                                    { stake, boost -> cb(card, stake, boost) }
                                },
                                onSnipeClick = { onSnipeCard(card.cardId) },
                                onOpenBreakdown = { onOpenBreakdown(card) },
                                onSaveToHistory = { onSaveToHistory(card) },
                                onOpenHedgeCalculator = { onOpenHedgeCalculator(card) },
                                modifier = Modifier.padding(horizontal = 0.dp)
                            )
                        }
                    } else {
                        item {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(16.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp)
                            ) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(
                                        text = "Early-Lock Slip Builder Ready",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "Select 2 to 4 bounce-back spots on the left pane and tap 'Build Early-Lock Slip' to lock discounted lines ahead of public market movement.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    if (liveState.depressedFutures.isNotEmpty()) {
                        item {
                            DiscountedContendersHeader(
                                liveState = liveState,
                                onSnipeFutures = onSnipeFutures,
                                horizontalPad = 0.dp
                            )
                        }
                        items(liveState.depressedFutures, key = { "${it.sport.name}_${it.teamAbbr}" }) { prof ->
                            DepressedFutureCard(profile = prof, horizontalPad = 0.dp)
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 124.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("buy_low_lookahead_list")
            ) {
                item {
                    BuyLowHeaderAndActions(
                        liveState = liveState,
                        onBuildEarlyLockSlip = onBuildEarlyLockSlip,
                        onScanDepressedFutures = onScanDepressedFutures,
                        horizontalPad = 16.dp
                    )
                }

                if (liveState.earlyLockLookaheadCards.isNotEmpty()) {
                    items(liveState.earlyLockLookaheadCards, key = { it.cardId }) { card ->
                        val detId = recordIdResolver(card)
                        val slipHash = AutoSettlementService.cardSlipHash(card)
                        ComboSlipCard(
                            card = card,
                            allocatedUnits = liveState.settings.sessionSplit.unitsPerCard,
                            totalSessionUnits = liveState.settings.sessionSplit.totalSessionUnits,
                            isTrackedInHistory = detId in trackedIds,
                            isSavingToHistory = detId in savingCardIds,
                            sniperCreditsRemaining = liveState.settings.sniperCreditsRemaining,
                            isLockedInBankroll = slipHash in liveState.lockedSlipHashes,
                            onLockBetToBankroll = onLockBetToBankroll?.let { cb ->
                                { stake, boost -> cb(card, stake, boost) }
                            },
                            onSnipeClick = { onSnipeCard(card.cardId) },
                            onOpenBreakdown = { onOpenBreakdown(card) },
                            onSaveToHistory = { onSaveToHistory(card) },
                            onOpenHedgeCalculator = { onOpenHedgeCalculator(card) }
                        )
                    }
                }

                if (liveState.depressedFutures.isNotEmpty()) {
                    item {
                        DiscountedContendersHeader(
                            liveState = liveState,
                            onSnipeFutures = onSnipeFutures,
                            horizontalPad = 16.dp
                        )
                    }
                    items(liveState.depressedFutures, key = { "${it.sport.name}_${it.teamAbbr}" }) { prof ->
                        DepressedFutureCard(profile = prof, horizontalPad = 16.dp)
                    }
                }

                item {
                    Text(
                        text = "Upcoming Bounce-Back & Discounted Lookahead Spots (${liveState.buyLowCandidates.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }

                if (liveState.buyLowCandidates.isEmpty()) {
                    item {
                        EmptyBuyLowPlaceholder(horizontalPad = 16.dp)
                    }
                } else {
                    items(liveState.buyLowCandidates, key = { "${it.eventId}_${it.targetTeamAbbr}" }) { cand ->
                        BuyLowCandidateCard(
                            candidate = cand,
                            isSelected = cand.eventId in liveState.selectedBuyLowEventIds,
                            onToggleSelect = { onToggleCandidate(cand.eventId) },
                            horizontalPad = 16.dp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BuyLowHeaderAndActions(
    liveState: ZeroBiasUiState,
    onBuildEarlyLockSlip: () -> Unit,
    onScanDepressedFutures: () -> Unit,
    horizontalPad: androidx.compose.ui.unit.Dp
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Filled.TrendingUp,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Buy-Low & Lookahead Scanner",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Flags top-half NBA & NFL contenders coming off cold-shooting slumps with healthy starters where early FanDuel lines are discounted by 1.5+ points vs our 10,000-simulation Fair Line.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onBuildEarlyLockSlip,
                enabled = liveState.buyLowCandidates.size >= 2,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("build_early_lock_slip_button")
            ) {
                Text(
                    text = if (liveState.selectedBuyLowEventIds.size >= 2) {
                        "Lock Early Slip (${liveState.selectedBuyLowEventIds.size} Picked)"
                    } else {
                        "Build Early-Lock Slip"
                    },
                    style = MaterialTheme.typography.labelMedium
                )
            }

            OutlinedButton(
                onClick = onScanDepressedFutures,
                enabled = !liveState.isScanningFutures,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("scan_depressed_futures_button")
            ) {
                if (liveState.isScanningFutures) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                } else {
                    Icon(
                        imageVector = Icons.Filled.AutoGraph,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                    text = "Scan Discounted Contenders",
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
private fun DiscountedContendersHeader(
    liveState: ZeroBiasUiState,
    onSnipeFutures: () -> Unit,
    horizontalPad: androidx.compose.ui.unit.Dp
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Discounted Title & Division Contenders",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.weight(1f)
        )
        OutlinedButton(
            onClick = onSnipeFutures,
            enabled = !liveState.isSnipingFutures && liveState.settings.sniperCreditsRemaining >= 1,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.testTag("snipe_futures_button")
        ) {
            if (liveState.isSnipingFutures) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(4.dp))
            } else {
                Icon(
                    imageVector = Icons.Filled.Bolt,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text("Snipe FD Futures (-1 Cr)", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun EmptyBuyLowPlaceholder(horizontalPad: androidx.compose.ui.unit.Dp) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad, vertical = 8.dp)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = "No 1.5+ Point Bounce-Back Discounts on Immediate Pro Slate",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Tap 'Scan Discounted Contenders' above to inspect top-half NBA & NFL teams in 3-game scoring slumps, or tap Refresh Live Edge as new lookahead lines post.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BuyLowCandidateCard(
    candidate: BuyLowCandidate,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    horizontalPad: androidx.compose.ui.unit.Dp = 16.dp
) {
    Card(
        onClick = onToggleSelect,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad, vertical = 6.dp)
            .testTag("buy_low_card_${candidate.eventId}")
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
                    Icon(
                        imageVector = if (isSelected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                        contentDescription = "Select Buy-Low spot",
                        tint = if (isSelected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = candidate.sport.shortBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "${candidate.matchupTitle} • ${candidate.startTimeText}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = "+${candidate.lineDiscountPts}pt Value • ${candidate.bounceBackCoverPct}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                TeamLogoBadge(
                    logoUrl = candidate.targetTeamLogoUrl,
                    teamName = candidate.targetTeamName,
                    size = 24.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Buy-Low Target: ${candidate.marketLineLabel}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "Fair Line: ${candidate.syntheticFairLineLabel} | FanDuel: ${candidate.marketLineLabel} | ${candidate.uglyLossRecap}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = candidate.rationale,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DepressedFutureCard(
    profile: DepressedFutureProfile,
    horizontalPad: androidx.compose.ui.unit.Dp = 16.dp
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    TeamLogoBadge(
                        logoUrl = profile.teamLogoUrl,
                        teamName = profile.teamName,
                        size = 24.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "[${profile.sport.shortBadge}] ${profile.teamName}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Text(
                    text = "Value Score ${profile.valueRatingScore} • Last 3: -${profile.recentL3SlumpDelta} PPG",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            if (!profile.sniperVerifiedOdds.isNullOrBlank()) {
                Text(
                    text = profile.sniperVerifiedOdds,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.secondary
                )
                Spacer(modifier = Modifier.height(2.dp))
            }
            Text(
                text = profile.summaryNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Compact Room Data-Saver & Wi-Fi Archive Section embedded additively inside SettingsSheet.
 */
@Composable
fun DataSaverCacheSection(
    telemetry: DataCacheTelemetry,
    wifiNflArchiveEnabled: Boolean,
    onWifiNflArchiveChange: (Boolean) -> Unit,
    onClearExpiredCache: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.Storage,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Room SQLite & Gzip Data-Saver",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Text(
                    text = "25 MB HTTP Cache",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Data Cache: ${telemetry.cachedFinalGamesCount} Finals Cached • ${telemetry.teamProfilesCount} Team DNA Profiles • ${telemetry.apiCallsSavedCount} API Calls Saved",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Wi-Fi NFL 3-Season CSV Sync (nflverse)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Streams historical closing lines & outdoor weather via ETag delta only on Wi-Fi.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Switch(
                    checked = wifiNflArchiveEnabled,
                    onCheckedChange = onWifiNflArchiveChange,
                    modifier = Modifier.testTag("wifi_nfl_archive_switch")
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onClearExpiredCache,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.testTag("clear_expired_cache_button")
            ) {
                Text("Clear Expired Cache", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/**
 * Collapsible "Model IQ & Graded Ledger" card displaying NBA & NFL accuracy tabs,
 * live weight multipliers, Cold-Start status, and 0-token manual grading / weight reset buttons.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CollapsibleModelIqCard(
    nbaWeights: ModelWeightsEntity,
    nflWeights: ModelWeightsEntity,
    recentSnapshots: List<PredictionSnapshotEntity>,
    shadowLegs: List<ShadowLegEntity> = emptyList(),
    modelCalibrations: List<ModelCalibrationEntity> = emptyList(),
    globalModifierWeights: GlobalModifierWeightsEntity = GlobalModifierWeightsEntity(),
    isGradingNow: Boolean,
    onGradeCompletedNow: () -> Unit,
    onResetWeightsKeepHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var selectedSportIdx by rememberSaveable { mutableIntStateOf(0) } // 0 = NBA, 1 = NFL
    val activeWeights = if (selectedSportIdx == 0) nbaWeights else nflWeights
    val activeSportName = if (selectedSportIdx == 0) "NBA" else "NFL"
    val pendingCount = recentSnapshots.count { it.gradingStatus == "PENDING" }
    val gradedShadowCount = shadowLegs.count { it.settlementStatus == "WON" || it.settlementStatus == "LOST" }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("model_iq_collapsible_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Psychology,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Model IQ • Online Platt & CLV Calibration",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "$gradedShadowCount Graded Shadow Legs • NBA (${nbaWeights.gradedCount}) • NFL (${nflWeights.gradedCount}) • $pendingCount Locked",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "Collapse Model IQ" else "Expand Model IQ",
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 12.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("NBA Model IQ", "NFL Model IQ").forEachIndexed { idx, label ->
                            FilterChip(
                                selected = selectedSportIdx == idx,
                                onClick = { selectedSportIdx = idx },
                                label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.primary
                                )
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    val spreadTotalGames = activeWeights.spreadWins + activeWeights.spreadLosses
                    val spreadHitPct = if (spreadTotalGames > 0) {
                        String.format(Locale.US, "%.1f%%", (activeWeights.spreadWins * 100.0) / spreadTotalGames)
                    } else "—"
                    val ouTotalGames = activeWeights.totalWins + activeWeights.totalLosses
                    val ouHitPct = if (ouTotalGames > 0) {
                        String.format(Locale.US, "%.1f%%", (activeWeights.totalWins * 100.0) / ouTotalGames)
                    } else "—"

                    val coldStartStatus = if (activeWeights.gradedCount < LocalWeightCalibrator.COLD_START_MIN_GAMES) {
                        "Cold-Start Guardrail Active (${activeWeights.gradedCount}/${LocalWeightCalibrator.COLD_START_MIN_GAMES} graded before weight shift)"
                    } else {
                        "Auto-Calibrated Active (Variance Scale ${String.format(Locale.US, "%.2fx", activeWeights.sigmaScale)})"
                    }

                    Text(
                        text = coldStartStatus,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "$activeSportName Spread: ${activeWeights.spreadWins}W-${activeWeights.spreadLosses}L ($spreadHitPct) • O/U: ${activeWeights.totalWins}W-${activeWeights.totalLosses}L ($ouHitPct)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Model Spread MAE: ${String.format(Locale.US, "%.2f", activeWeights.rollingSpreadMae)} pts vs Market MAE: ${String.format(Locale.US, "%.2f", activeWeights.rollingMarketSpreadMae)} pts • Avg CLV: ${String.format(Locale.US, "%+.2f", activeWeights.rollingClvPts)} pts • Brier: ${String.format(Locale.US, "%.3f", activeWeights.rollingBrierScore)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (activeWeights.lastAutopsyNote.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "4 AM Autopsy: ${activeWeights.lastAutopsyNote}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Live Feature Multipliers ($activeSportName)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    val weightChips = listOf(
                        "Recent Form" to activeWeights.wEwmaRecent,
                        "Season Power" to activeWeights.wSeasonEff,
                        "Home/Alt" to activeWeights.wHomeAltitude,
                        "Rest/B2B" to activeWeights.wRestFatigue,
                        "Injury" to activeWeights.wInjury,
                        "Weather" to activeWeights.wWeather
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        weightChips.forEach { (name, mult) ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Text(
                                    text = "$name: ${String.format(Locale.US, "%.2fx", mult)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "V7 Contextual Modifier Weights (60% Outcome + 40% Sharp CLV, [0.25x..1.75x])",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "Weather Shift" to globalModifierWeights.weatherWeight,
                            "Buy-Low Slump" to globalModifierWeights.slumpWeight,
                            "Rest / B2B" to globalModifierWeights.restWeight
                        ).forEach { (label, w) ->
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = "$label: ${String.format(Locale.US, "%.2fx", w)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    if (modelCalibrations.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Online Platt Logistic Calibration (p_cal = sigmoid(α·logit(p_raw) + β))",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        modelCalibrations.take(5).forEach { cal ->
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "• %s: α=%.3f, β=%+.3f • %dW/%d Graded • Brier %.3f • CLV %+.2f%%",
                                    cal.calibrationKey,
                                    cal.alpha,
                                    cal.beta,
                                    cal.winsCount,
                                    cal.gradedCount,
                                    cal.meanBrierScore,
                                    cal.meanClvPct
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }

                    // Show up to 3 most recent locked/graded snapshots for transparency
                    val sportSnaps = recentSnapshots.filter { it.sport == activeSportName }.take(3)
                    if (sportSnaps.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Recent Pre-Game Locked Snapshots",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        sportSnaps.forEach { snap ->
                            val resultText = if (snap.gradingStatus == "PENDING") {
                                "LOCKED PRE-GAME • Syn ${String.format(Locale.US, "%+.1f", snap.syntheticSpread)} / O/U ${snap.syntheticTotal}"
                            } else {
                                "FINAL ${snap.actualAwayPts}-${snap.actualHomePts} • ${snap.spreadOutcome} • ${snap.totalOutcome}"
                            }
                            Text(
                                text = "• ${snap.matchup}: $resultText",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onGradeCompletedNow,
                            enabled = !isGradingNow,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("grade_completed_now_button")
                        ) {
                            if (isGradingNow) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(15.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text(
                                text = "Grade Completed Games Now",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }

                        OutlinedButton(
                            onClick = onResetWeightsKeepHistory,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.testTag("reset_weights_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.RestartAlt,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Reset Weights",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CollegeLazyDateBar(
    selectedOffset: Int,
    onSelectOffset: (Int) -> Unit
) {
    val labels = listOf("Today Slate", "+1 Day", "+2 Days", "+3 Days")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "College Date:",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        labels.forEachIndexed { idx, label ->
            FilterChip(
                selected = selectedOffset == idx,
                onClick = { onSelectOffset(idx) },
                label = { Text(label, style = MaterialTheme.typography.labelSmall) }
            )
        }
    }
}
