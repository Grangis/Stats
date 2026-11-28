package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.example.data.FanDuelOddsClient
import com.example.data.local.GlobalModifierWeightsEntity
import com.example.data.local.ModelCalibrationEntity
import com.example.data.local.ModelWeightsEntity
import com.example.data.local.PredictionSnapshotEntity
import com.example.data.local.ShadowLegEntity
import com.example.domain.LocalWeightCalibrator
import com.example.model.AiDriveMode
import com.example.model.AppSettings
import com.example.model.AutoRefreshInterval
import com.example.model.LiveGameEvent
import com.example.model.RecommendedComboCard
import com.example.model.SportLeague
import com.example.model.TokenGovernorTelemetry
import com.example.ui.DataCacheTelemetry
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FactorBreakdownSheet(
    card: RecommendedComboCard,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val uriHandler = LocalUriHandler.current
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Live State", "Historical Edge", "External / Weather")

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .padding(bottom = 28.dp)
        ) {
            val isNegEv = card.isNegativeEvWarning || card.evPercent < 0.0
            Text(
                text = if (isNegEv) "Model Lean Breakdown (Negative EV Warning)" else "Why This Has +EV",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${card.title} • Model ${card.modelProjectedHitPct}% (${RecommendedComboCard.formatSignedPct(card.evPercent)} EV vs ${card.coinFlipBaselinePct}% Implied)",
                style = MaterialTheme.typography.labelMedium,
                color = if (isNegEv) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary
            )

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                tabs.forEachIndexed { idx, label ->
                    FilterChip(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier.testTag("factor_tab_$idx")
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            card.legs.forEach { leg ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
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
                                TeamLogoBadge(
                                    logoUrl = leg.homeLogoUrl.ifBlank { leg.awayLogoUrl },
                                    teamName = leg.homeTeamFull.ifBlank { leg.selectionLabel },
                                    size = 24.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "[${leg.sport.shortBadge}] ${leg.matchup} • ${leg.selectionLabel}",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (leg.hasBookmakerOdds) {
                                    "${leg.estimatedLegHitPct}% (${RecommendedComboCard.formatSignedPct(leg.evPercent)} EV)"
                                } else {
                                    "UNPRICED • ${leg.estimatedLegHitPct}% Fair"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (!leg.hasBookmakerOdds || leg.evPercent < 0.0) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.secondary
                                }
                            )
                        }
                        if (!leg.catalystBadge.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Catalyst: ${leg.catalystBadge}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        val factorText = when (selectedTab) {
                            0 -> leg.liveStateFactor
                            1 -> leg.historicalEfficiencyFactor
                            else -> leg.externalWeatherRestFactor
                        }
                        Text(
                            text = factorText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!leg.correlationNote.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Correlation: ${leg.correlationNote}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            if (card.groundingSources.isNotEmpty()) {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Google Search Grounded Sources",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                card.groundingSources.forEach { source ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clickable {
                                try {
                                    uriHandler.openUri(source.uri)
                                } catch (_: Exception) {
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = source.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = "Open source link",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoreSportsSheet(
    enabledLeagues: Set<SportLeague>,
    onToggleLeague: (SportLeague) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .padding(bottom = 28.dp)
        ) {
            Text(
                text = "Modular Multi-Sport ESPN Registry",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Tier 1 (NFL, NBA) & Tier 2 (NHL, NCAAB, NCAAF) default ON with instant 10,000-simulation ratings. Toggle MLB or ATP/WTA Tennis ON anytime.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(14.dp))

            SportLeague.entries.sortedBy { it.priorityTier }.forEach { league ->
                val active = league in enabledLeagues
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = league.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                if (league.isCollege) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "TEAM MARKETS ONLY",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                            val tierText = when (league.priorityTier) {
                                1 -> "Tier 1 Priority Anchor Feed"
                                2 -> "Tier 2 Active Core Feed"
                                else -> "Tier 3 Optional Feed"
                            }
                            Text(
                                text = tierText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = active,
                            onCheckedChange = { onToggleLeague(league) },
                            modifier = Modifier.testTag("toggle_league_${league.name.lowercase()}")
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    settings: AppSettings,
    tokenTelemetry: TokenGovernorTelemetry = TokenGovernorTelemetry(),
    cacheTelemetry: DataCacheTelemetry = DataCacheTelemetry(),
    nbaWeights: ModelWeightsEntity = LocalWeightCalibrator.defaultWeights("NBA"),
    nflWeights: ModelWeightsEntity = LocalWeightCalibrator.defaultWeights("NFL"),
    recentSnapshots: List<PredictionSnapshotEntity> = emptyList(),
    shadowLegs: List<ShadowLegEntity> = emptyList(),
    modelCalibrations: List<ModelCalibrationEntity> = emptyList(),
    globalModifierWeights: GlobalModifierWeightsEntity = GlobalModifierWeightsEntity(),
    isGradingNow: Boolean = false,
    onSelectDriveMode: (AiDriveMode) -> Unit = {},
    onMonthlyBudgetChange: (Int) -> Unit = {},
    onManualOverrideChange: (Boolean) -> Unit = {},
    onIncludeUnpricedLeansChange: (Boolean) -> Unit = {},
    onSaveOddsApiKey: (String) -> Unit = {},
    onBudgetChange: (Int) -> Unit,
    onAutoSniperChange: (Boolean) -> Unit,
    onAutoRefreshChange: (AutoRefreshInterval) -> Unit,
    onWifiNflArchiveChange: (Boolean) -> Unit = {},
    onClearExpiredCache: () -> Unit = {},
    onGradeCompletedNow: () -> Unit = {},
    onResetWeightsKeepHistory: () -> Unit = {},
    onResetQuota: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var oddsKeyDraft by rememberSaveable(settings.oddsApiKeyOverride) {
        mutableStateOf(settings.oddsApiKeyOverride)
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Bolt,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "AI Drive Governor & Sparse Sniper Settings",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Tesla-Style AI Drive Mode & $30/Month Token Ledger Card
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.Speed,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Tesla AI Drive Mode Governor",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Text(
                            text = String.format(
                                Locale.US,
                                "$%.2f / $%d mo",
                                tokenTelemetry.monthlySpendUsd,
                                settings.monthlyAiBudgetUsd
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AiDriveMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.aiDriveMode == mode,
                                onClick = { onSelectDriveMode(mode) },
                                label = { Text(mode.shortLabel, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }

                    Text(
                        text = settings.aiDriveMode.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (tokenTelemetry.isRateLimitedCooldown) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Gemini Quota Cooldown Active (${tokenTelemetry.cooldownRemainingSeconds}s remaining) — serving local 10,000-simulation engine.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    } else if (tokenTelemetry.isDownshifted && !tokenTelemetry.downshiftReason.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = tokenTelemetry.downshiftReason,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = String.format(
                            Locale.US,
                            "Today: $%.3f / $%.2f daily allowance • Search Grounding: %d / %d free/mo",
                            tokenTelemetry.dailySpendUsd,
                            tokenTelemetry.dailyAllowanceUsd,
                            tokenTelemetry.monthlyGroundingUsed,
                            tokenTelemetry.monthlyGroundingCap
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Text(
                        text = "Tokens (Month): ${tokenTelemetry.totalPromptTokens} In • ${tokenTelemetry.totalCandidateTokens} Out • ${tokenTelemetry.totalThoughtTokens} Thought • ${tokenTelemetry.totalCachedTokens} Cached",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Monthly AI Budget Cap ($${settings.monthlyAiBudgetUsd}/mo)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Slider(
                        value = settings.monthlyAiBudgetUsd.toFloat(),
                        onValueChange = { onMonthlyBudgetChange(it.roundToInt()) },
                        valueRange = 0f..100f,
                        steps = 19,
                        modifier = Modifier.testTag("monthly_ai_budget_slider")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Manual Downshift Override",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Keep FSD/Ludicrous active even if daily allowance is exceeded.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = settings.manualDriveOverride,
                            onCheckedChange = onManualOverrideChange,
                            modifier = Modifier.testTag("manual_drive_override_switch")
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Quota Telemetry Card
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f))
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Credits Remaining Today",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${settings.sniperCreditsRemaining} / ${settings.dailySniperBudget} Cr",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Used Today: ${settings.sniperCreditsUsedToday} Cr • Last Snipe Cost: ${settings.lastSniperRequestCost} Cr",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Daily Credit Budget (${settings.dailySniperBudget} Cr/day)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Slider(
                        value = settings.dailySniperBudget.toFloat(),
                        onValueChange = { onBudgetChange(it.roundToInt()) },
                        valueRange = 2f..15f,
                        steps = 12,
                        modifier = Modifier.testTag("daily_sniper_budget_slider")
                    )
                    OutlinedButton(
                        onClick = onResetQuota,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.testTag("reset_sniper_quota_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.RestartAlt,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Reset Daily Quota Counter", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            val hasDirectOddsKey = remember(settings.oddsApiKeyOverride) {
                FanDuelOddsClient.isConfigured(settings.oddsApiKeyOverride)
            }
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(
                    1.dp,
                    if (hasDirectOddsKey) MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)
                    else MaterialTheme.colorScheme.outline
                )
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "10-Book Sharp Anchor + Colorado Retail API",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (hasDirectOddsKey) "10-BOOK LIVE" else "ESPN + GROUNDED",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hasDirectOddsKey) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Quota Headers: Remaining=${settings.oddsApiHeadersRemaining ?: "—"} • Used=${settings.oddsApiHeadersUsed ?: "—"} • Last Cost=${settings.oddsApiHeadersLastCost ?: "—"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (hasDirectOddsKey) {
                            "10-book Sharp Consensus (Pinnacle/Kalshi/LowVig) + 7 Colorado books active at 1x region cost with kickoff TTLs (45m >6h, 15m 1-6h, 5m <60m, 90s Live)."
                        } else {
                            "Using ESPN consensus + Gemini Search grounded lines. Enter an optional Odds API v4 key below or via AI Studio Secrets."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = oddsKeyDraft,
                        onValueChange = { oddsKeyDraft = it },
                        label = { Text("Optional Odds API v4 Key (DataStore)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("odds_api_key_input")
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onSaveOddsApiKey(oddsKeyDraft) },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.testTag("save_odds_api_key_button")
                        ) {
                            Text("Save Key", style = MaterialTheme.typography.labelMedium)
                        }
                        if (settings.oddsApiKeyOverride.isNotBlank()) {
                            OutlinedButton(
                                onClick = {
                                    oddsKeyDraft = ""
                                    onSaveOddsApiKey("")
                                },
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Clear", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Auto-Sniper on High-Alert Events",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Automatically verifies live benchmarks when a game flags >15 mph wind, 2+ Out scratches, or a sharp live pace spike.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = settings.autoSniperEnabled,
                        onCheckedChange = onAutoSniperChange,
                        modifier = Modifier.testTag("auto_sniper_switch")
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Include Model-Only Unpriced Leans",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "By default, unpriced matches (e.g. WTA 125 Challengers or early college slates without posted bookmaker lines) show Model Fair target odds only and are excluded from automated +EV parlays.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = settings.includeUnpricedModelLeans,
                        onCheckedChange = onIncludeUnpricedLeansChange,
                        modifier = Modifier.testTag("include_unpriced_leans_switch")
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "Live Auto-Refresh Interval",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AutoRefreshInterval.entries.forEach { interval ->
                    FilterChip(
                        selected = settings.autoRefreshInterval == interval,
                        onClick = { onAutoRefreshChange(interval) },
                        label = { Text(interval.label) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            DataSaverCacheSection(
                telemetry = cacheTelemetry,
                wifiNflArchiveEnabled = settings.wifiNflArchiveEnabled,
                onWifiNflArchiveChange = onWifiNflArchiveChange,
                onClearExpiredCache = onClearExpiredCache
            )

            Spacer(modifier = Modifier.height(14.dp))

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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventDetailSheet(
    event: LiveGameEvent,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .padding(bottom = 28.dp)
        ) {
            Text(
                text = "[${event.sport.shortBadge}] ${event.fullMatchupTitle}",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "${event.localKickoffLabel.ifBlank { event.statusDetail }} • ${event.venueName}${if (event.venueCity.isNotBlank()) ", ${event.venueCity}" else ""}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(14.dp))

            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(14.dp)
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
                            TeamLogoBadge(
                                logoUrl = event.awayLogoUrl,
                                teamName = event.awayName,
                                size = 24.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "${event.awayName} ${if (event.awayRecord.isNotBlank()) "(${event.awayRecord})" else ""}",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        Text(
                            text = event.awayScore.toString(),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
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
                                logoUrl = event.homeLogoUrl,
                                teamName = event.homeName,
                                size = 24.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "${event.homeName} ${if (event.homeRecord.isNotBlank()) "(${event.homeRecord})" else ""}",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        Text(
                            text = event.homeScore.toString(),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Spacer(modifier = Modifier.height(12.dp))

            if (event.isLivePreGameOddsLocked) {
                DetailKeyValue("Bookmaker Market Status", "LIVE — PRE-GAME ODDS LOCKED (Awaiting <=90s In-Play Quote)")
            } else if (event.hasAnyLiveBookmakerOdds) {
                DetailKeyValue("Posted Bookmaker Spread", event.baselineMarginText ?: "Not Posted")
                val totJuice = event.overOdds?.let { RecommendedComboCard.formatAmericanOdds(it) } ?: "-110"
                DetailKeyValue("Posted Bookmaker Total (O/U)", event.baselineTotalValue?.let { "$it ($totJuice)" } ?: "Not Posted")
                if (event.homeMoneylineOdds != null || event.awayMoneylineOdds != null) {
                    val awayMl = event.awayMoneylineOdds?.let { RecommendedComboCard.formatAmericanOdds(it) } ?: "N/A"
                    val homeMl = event.homeMoneylineOdds?.let { RecommendedComboCard.formatAmericanOdds(it) } ?: "N/A"
                    DetailKeyValue("Posted Moneyline", "${event.awayName} $awayMl / ${event.homeName} $homeMl")
                }
                event.bestBookSpreadBadge?.let { DetailKeyValue("Best CO Spread Line", it) }
                event.bestBookTotalBadge?.let { DetailKeyValue("Best CO Total Line", it) }
                event.steamLagBadge?.let { DetailKeyValue("Sharp Line-Lag Alert", it) }
            } else {
                DetailKeyValue("Bookmaker Market Status", "Unpriced Market (No Live Bookmaker Line Posted)")
            }
            if (event.ruledOutKeyPlayers.isNotEmpty()) {
                DetailKeyValue("Injury Shock (Out/Doubtful)", event.ruledOutKeyPlayers.joinToString(", "))
            }
            if (event.syntheticLine != null) {
                DetailKeyValue("10k-Sim Projection", "${event.awayName} ${event.syntheticLine.predAwayPts} – ${event.homeName} ${event.syntheticLine.predHomePts}")
                DetailKeyValue("Model Fair Line", event.syntheticLine.comparisonBarText)
                DetailKeyValue("Model Fair Moneyline", "${event.awayName} ${event.syntheticLine.fairAwayMoneyline.ifBlank { "—" }} / ${event.homeName} ${event.syntheticLine.fairHomeMoneyline} (${event.syntheticLine.trueHomeWinPct}%)")
                event.syntheticLine.playableEntryBadge?.let { targetBadge ->
                    DetailKeyValue("Target Entry (+4% EV Buffer)", targetBadge)
                }
                event.syntheticLine.conditionsAdjustmentNote?.let { condNote ->
                    DetailKeyValue("Conditions Modifier", condNote)
                }
            }
            if (event.homeWinPredictorPct != null) {
                DetailKeyValue("ESPN Home Win Projection", "${event.homeWinPredictorPct}%")
            }
            if (event.weather != null) {
                DetailKeyValue("Venue Conditions", event.weather.summaryBadge)
            }
            if (!event.downDistanceText.isNullOrBlank()) {
                DetailKeyValue("Live Situation", "${event.possessionTeam.orEmpty()} ${event.downDistanceText}")
            }
            if (event.efficiencySummary.isNotBlank()) {
                DetailKeyValue("Box Score Splits", event.efficiencySummary)
            }
            if (event.winProbSwingNote.isNotBlank()) {
                DetailKeyValue("Win Prob Swing", event.winProbSwingNote)
            }
            if (event.officialsCrew.isNotEmpty()) {
                DetailKeyValue("Officials Crew", event.officialsCrew.joinToString(", "))
            }
            if (event.usageRedistributionNote.isNotBlank()) {
                DetailKeyValue("SGP Usage Shift", event.usageRedistributionNote)
            }
            if (event.injuryScratchNotes.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Official Injury / Scratch Report",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error
                )
                event.injuryScratchNotes.forEach { inj ->
                    Text(
                        text = "• $inj",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailKeyValue(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
