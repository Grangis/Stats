package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import com.example.R
import com.example.model.AiDriveMode
import com.example.model.AppSettings
import com.example.model.CoverPlayOption
import com.example.model.CoverStakeOption
import com.example.model.PortfolioTab
import com.example.model.RecommendedComboCard
import com.example.model.SessionCoverPlan
import com.example.model.SessionSplitConfig
import com.example.model.TokenGovernorTelemetry
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Renders an official 24dp ESPN team logo with a crisp circular monogram fallback
 * whenever a team crest URL is unavailable or offline.
 */
@Composable
fun TeamLogoBadge(
    logoUrl: String,
    teamName: String,
    size: Dp = 24.dp,
    modifier: Modifier = Modifier
) {
    val cleanInitials = teamName
        .split(" ")
        .filter { it.isNotBlank() && it.first().isLetter() }
        .let { words ->
            when {
                words.size >= 2 -> "${words.first().first()}${words.last().first()}".uppercase(Locale.US)
                words.size == 1 -> words.first().take(2).uppercase(Locale.US)
                else -> "ZB"
            }
        }

    if (logoUrl.isBlank()) {
        FallbackTeamCrest(initials = cleanInitials, size = size, modifier = modifier)
    } else {
        SubcomposeAsyncImage(
            model = logoUrl,
            contentDescription = "$teamName logo",
            contentScale = ContentScale.Fit,
            modifier = modifier
                .size(size)
                .clip(CircleShape),
            loading = {
                FallbackTeamCrest(initials = cleanInitials, size = size)
            },
            error = {
                FallbackTeamCrest(initials = cleanInitials, size = size)
            }
        )
    }
}

@Composable
private fun FallbackTeamCrest(
    initials: String,
    size: Dp,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer)
    ) {
        Text(
            text = initials,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1
        )
    }
}

/**
 * Compact muted status pill shown when all free-tier Gemini model buckets are cooling down,
 * while local Historical + Conditions Monte Carlo picks remain active without a red error banner.
 */
@Composable
fun AiQuotaCoolingStatusPill(
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.Start
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
            shape = RoundedCornerShape(50),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
            modifier = Modifier.testTag("ai_quota_cooling_pill")
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f))
                )
                Text(
                    text = "Local Sim Active • AI Quota Cooling",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * Pick-First Compact Sportsbook Header Strip:
 * Replaces the 164dp hero banner + separate Drive bar so Cover Your Session and Parlay Picks
 * appear immediately above the fold on both cover screens and Z Fold8 Ultra unfolded screens.
 */
@Composable
fun CompactPickFirstHeader(
    settings: AppSettings,
    tokenTelemetry: TokenGovernorTelemetry,
    ludicrousRemainingMinutes: Int,
    lastSyncedText: String,
    liveCount: Int,
    upcomingCount: Int,
    activeFeedCount: Int,
    isUnfoldedLayout: Boolean,
    onSelectDriveMode: (AiDriveMode) -> Unit,
    onOpenSettings: () -> Unit,
    onToggleNotifications: () -> Unit,
    onSignOut: () -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val isNarrowCover = !isUnfoldedLayout && maxWidth < 480.dp

        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)),
            shape = RoundedCornerShape(bottomStart = 18.dp, bottomEnd = 18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("compact_pick_first_header")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.surface,
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                MaterialTheme.colorScheme.surface
                            )
                        )
                    )
                    .padding(horizontal = if (isUnfoldedLayout) 20.dp else 12.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    // Left: Brand + Live/Upcoming Status Pill
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(
                                    if (liveCount > 0) MaterialTheme.colorScheme.secondary
                                    else if (activeFeedCount > 0) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.tertiary
                                )
                        )
                        Spacer(modifier = Modifier.width(7.dp))
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = if (isNarrowCover) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Surface(
                                    color = if (liveCount > 0) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.primaryContainer
                                    },
                                    shape = RoundedCornerShape(50)
                                ) {
                                    Text(
                                        text = when {
                                            liveCount > 0 && isNarrowCover -> "$liveCount Live"
                                            liveCount > 0 -> "$liveCount Live • $upcomingCount Up"
                                            isNarrowCover -> "$upcomingCount Up"
                                            else -> "$upcomingCount Upcoming"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (liveCount > 0) {
                                            MaterialTheme.colorScheme.secondary
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        },
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            if (lastSyncedText.isNotBlank()) {
                                Text(
                                    text = if (tokenTelemetry.isRateLimitedCooldown) {
                                        "Synced $lastSyncedText • Local Sim Active"
                                    } else {
                                        "Synced $lastSyncedText"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Center (Unfolded Z Fold8 Ultra inline AI Drive pills!)
                    if (isUnfoldedLayout) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        ) {
                            AiDriveMode.entries.forEach { mode ->
                                val selected = settings.aiDriveMode == mode
                                Surface(
                                    onClick = { onSelectDriveMode(mode) },
                                    color = when {
                                        selected && mode == AiDriveMode.LUDICROUS -> MaterialTheme.colorScheme.tertiaryContainer
                                        selected -> MaterialTheme.colorScheme.primaryContainer
                                        else -> MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    shape = RoundedCornerShape(50),
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                    ),
                                    modifier = Modifier.testTag("drive_chip_${mode.name.lowercase()}")
                                ) {
                                    val txt = if (mode == AiDriveMode.LUDICROUS && selected && ludicrousRemainingMinutes > 0) {
                                        "LUDICROUS ${ludicrousRemainingMinutes}m"
                                    } else {
                                        mode.shortLabel
                                    }
                                    Text(
                                        text = txt,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Right: Budget Meter + Sniper Cr + Settings (Notifications & SignOut move to Row 2 on narrow cover screens)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            onClick = onOpenSettings,
                            color = if (tokenTelemetry.isRateLimitedCooldown) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f)
                            },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.testTag("ai_budget_ledger_pill")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Speed,
                                    contentDescription = null,
                                    tint = if (tokenTelemetry.isRateLimitedCooldown) {
                                        MaterialTheme.colorScheme.tertiary
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "$%.2f/$%d",
                                        tokenTelemetry.monthlySpendUsd,
                                        tokenTelemetry.monthlyBudgetUsd
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    color = if (tokenTelemetry.isRateLimitedCooldown) {
                                        MaterialTheme.colorScheme.tertiary
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(5.dp))

                        Surface(
                            onClick = onOpenSettings,
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(50),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f)),
                            modifier = Modifier.testTag("sniper_credits_pill")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Bolt,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(modifier = Modifier.width(2.dp))
                                Text(
                                    text = "${settings.sniperCreditsRemaining} Cr",
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                        }

                        if (!isNarrowCover) {
                            IconButton(
                                onClick = onToggleNotifications,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("notifications_toggle_button")
                            ) {
                                Icon(
                                    imageVector = if (settings.notificationsEnabled) {
                                        Icons.Filled.NotificationsActive
                                    } else {
                                        Icons.Outlined.NotificationsOff
                                    },
                                    contentDescription = stringResource(R.string.cd_notifications_button),
                                    tint = if (settings.notificationsEnabled) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        IconButton(
                            onClick = onOpenSettings,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Tune,
                                contentDescription = stringResource(R.string.cd_settings_button),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        if (!isNarrowCover) {
                            IconButton(
                                onClick = onSignOut,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("sign_out_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Logout,
                                    contentDescription = "Sign out",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                // Compact Cover-Screen Row 2: Inline ECO | AUTO | FSD | LUDICROUS pills + compact utility icons on narrow screens
                if (!isUnfoldedLayout) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Drive:",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            AiDriveMode.entries.forEach { mode ->
                                val selected = settings.aiDriveMode == mode
                                Surface(
                                    onClick = { onSelectDriveMode(mode) },
                                    color = when {
                                        selected && mode == AiDriveMode.LUDICROUS -> MaterialTheme.colorScheme.tertiaryContainer
                                        selected -> MaterialTheme.colorScheme.primaryContainer
                                        else -> MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    shape = RoundedCornerShape(50),
                                    border = BorderStroke(
                                        1.dp,
                                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                    ),
                                    modifier = Modifier.testTag("drive_chip_${mode.name.lowercase()}")
                                ) {
                                    val txt = if (mode == AiDriveMode.LUDICROUS && selected && ludicrousRemainingMinutes > 0) {
                                        "LUDICROUS ${ludicrousRemainingMinutes}m"
                                    } else {
                                        mode.shortLabel
                                    }
                                    Text(
                                        text = txt,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }

                        if (isNarrowCover) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = onToggleNotifications,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("notifications_toggle_button")
                                ) {
                                    Icon(
                                        imageVector = if (settings.notificationsEnabled) {
                                            Icons.Filled.NotificationsActive
                                        } else {
                                            Icons.Outlined.NotificationsOff
                                        },
                                        contentDescription = stringResource(R.string.cd_notifications_button),
                                        tint = if (settings.notificationsEnabled) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = onSignOut,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("sign_out_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.Logout,
                                        contentDescription = "Sign out",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Multi-Tier Parlay Strategy Selector + Combined Day Summary Bar + Moonshot Leg/Bonus-Bet Controls.
 */
@Composable
fun PortfolioStrategyTabsAndSummaryBar(
    selectedTab: PortfolioTab,
    splitConfig: SessionSplitConfig,
    displayedCards: List<RecommendedComboCard>,
    activeCoverPlay: CoverPlayOption?,
    coverStakeUsd: Int,
    parlayRiskUsd: Int,
    moonshotLegCount: Int,
    isBonusBetMode: Boolean,
    onSelectTab: (PortfolioTab) -> Unit,
    onSelectSplit: (SessionSplitConfig) -> Unit,
    onSelectMoonshotLegCount: (Int) -> Unit,
    onToggleBonusBetMode: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val useBonusMath = selectedTab == PortfolioTab.MOONSHOTS_6_10_LEG && isBonusBetMode
    val effectiveCashParlayRisk = if (useBonusMath) 0 else parlayRiskUsd
    val coverNetProfit = activeCoverPlay?.netProfitUsd(coverStakeUsd) ?: 0.0
    val netDayFloorIfCoverHits = ((coverNetProfit - effectiveCashParlayRisk) * 10.0).roundToInt() / 10.0

    val sweepGrossPayout = displayedCards.sumOf { card ->
        val cardStake = card.recommendedStakeUsd ?: splitConfig.unitsPerCard
        card.projectedReturnUnits(cardStake, isBonusBet = useBonusMath)
    }
    val coverTotalReturn = activeCoverPlay?.totalPayoutUsd(coverStakeUsd)?.roundToInt() ?: 0
    val totalCashOutlay = coverStakeUsd + effectiveCashParlayRisk
    val maxSweepNet = (sweepGrossPayout + coverTotalReturn) - totalCashOutlay

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Horizontal Strategy Tabs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PortfolioTab.entries.forEach { tab ->
                val selected = tab == selectedTab
                FilterChip(
                    selected = selected,
                    onClick = { onSelectTab(tab) },
                    label = {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.testTag("portfolio_tab_${tab.name.lowercase()}")
                )
            }
        }

        // Combined Day Summary Bar (Cover Stake + Parlay Stake -> Net Day Floor & Max Sweep)
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("combined_day_summary_bar")
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val stakeDesc = if (useBonusMath) {
                        "Cover $$coverStakeUsd Cash + $$parlayRiskUsd Bonus Bet"
                    } else {
                        "Cover $$coverStakeUsd + Parlays $$parlayRiskUsd ($$totalCashOutlay Day Outlay)"
                    }
                    Text(
                        text = stakeDesc,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    val floorLabel = "${RecommendedComboCard.formatSignedUsdCents(netDayFloorIfCoverHits)} Floor"
                    val sweepLabel = RecommendedComboCard.formatSignedUsd(maxSweepNet.toDouble())
                    Text(
                        text = "If Cover Hits: $floorLabel • Sweep: $sweepLabel",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                // Moonshot Controls: 6 / 8 / 10 Leg selector + Cash vs FanDuel Bonus Bet Toggle
                if (selectedTab == PortfolioTab.MOONSHOTS_6_10_LEG) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf(6, 8, 10).forEach { count ->
                            val active = moonshotLegCount == count
                            FilterChip(
                                selected = active,
                                onClick = { onSelectMoonshotLegCount(count) },
                                label = { Text("$count Legs", style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.secondary
                                ),
                                modifier = Modifier.testTag("moonshot_legs_$count")
                            )
                        }

                        FilterChip(
                            selected = !isBonusBetMode,
                            onClick = { onToggleBonusBetMode(false) },
                            label = { Text("Cash Stake", style = MaterialTheme.typography.labelSmall) },
                            modifier = Modifier.testTag("moonshot_cash_toggle")
                        )

                        FilterChip(
                            selected = isBonusBetMode,
                            onClick = { onToggleBonusBetMode(true) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.CardGiftcard,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                            },
                            label = { Text("FanDuel Bonus Bet", style = MaterialTheme.typography.labelSmall) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.tertiary
                            ),
                            modifier = Modifier.testTag("moonshot_bonus_bet_toggle")
                        )
                    }
                } else if (selectedTab == PortfolioTab.BUILDERS_2_3_LEG || selectedTab == PortfolioTab.HIGH_PAYOUT_UPSIDE) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Slip Sizing:",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        SessionSplitConfig.entries.forEach { opt ->
                            val active = opt == splitConfig
                            Surface(
                                onClick = { onSelectSplit(opt) },
                                color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(
                                    1.dp,
                                    if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                ),
                                modifier = Modifier.testTag("split_option_${opt.name.lowercase()}")
                            ) {
                                Text(
                                    text = opt.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Dedicated "Cover Your Session" (Bet Hedge & Freeroll Shield) Card:
 * Displays Option 1 (Single High-Floor Lock) & Option 2 (2-Leg Anchor Double) side-by-side on
 * wide/unfolded Z Fold8 Ultra displays or via instant toggle on narrow cover screens.
 */
@Composable
fun CoverYourSessionCard(
    coverPlan: SessionCoverPlan,
    selectedStakeOption: CoverStakeOption,
    selectedPlayIndex: Int,
    resolvedStakeUsd: Int,
    parlayRiskUsd: Int,
    onSelectStakeOption: (CoverStakeOption) -> Unit,
    onSelectPlayIndex: (Int) -> Unit,
    onOpenLiveHedgeSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    val opt1 = coverPlan.singleHighFloorLock
    val opt2 = coverPlan.twoLegAnchorDouble
    if (opt1 == null && opt2 == null) return

    val activePlay = if (selectedPlayIndex == 1) (opt2 ?: opt1) else (opt1 ?: opt2)
    val activeNetProfit = activePlay?.netProfitUsd(resolvedStakeUsd) ?: 0.0
    val coveragePct = if (parlayRiskUsd > 0) {
        ((activeNetProfit / parlayRiskUsd.toDouble()) * 100.0).roundToInt().coerceAtLeast(0)
    } else 100

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.2.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f)),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("cover_your_session_card")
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
                        imageVector = Icons.Filled.Shield,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.section_cover_session),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.subtitle_cover_session),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                OutlinedButton(
                    onClick = onOpenLiveHedgeSheet,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.7f)),
                    modifier = Modifier.testTag("cover_open_hedge_calc_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Calculate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Live Hedge",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Cover Stake Selector ($5 | $10 | $15 | $20 | Auto-Match)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CoverStakeOption.entries.forEach { option ->
                    val isSelected = option == selectedStakeOption
                    Surface(
                        onClick = { onSelectStakeOption(option) },
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("cover_stake_${option.name.lowercase()}")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            val pillLabel = if (option == CoverStakeOption.AUTO_MATCH && isSelected) {
                                "Auto-Match ($$resolvedStakeUsd)"
                            } else {
                                option.label
                            }
                            Text(
                                text = pillLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onSecondary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = String.format(
                        Locale.US,
                        "Stake $%d -> Returns $%.2f (%s Net Profit • Covers %d%% of your $%d parlay risk if hit)",
                        resolvedStakeUsd,
                        activePlay?.totalPayoutUsd(resolvedStakeUsd) ?: 0.0,
                        RecommendedComboCard.formatSignedUsdCents(activeNetProfit),
                        coveragePct,
                        parlayRiskUsd
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Responsive Layout: Side-by-Side 2-Column Options when wide (>= 540.dp), Tabbed on Cover Screen
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val showSideBySide = maxWidth >= 540.dp && opt1 != null && opt2 != null
                if (showSideBySide && opt1 != null && opt2 != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CoverPlayOptionSubCard(
                            option = opt1,
                            isSelected = selectedPlayIndex == 0,
                            stakeUsd = opt1Stake(selectedStakeOption, parlayRiskUsd, opt1),
                            onSelect = { onSelectPlayIndex(0) },
                            modifier = Modifier.weight(1f)
                        )
                        CoverPlayOptionSubCard(
                            option = opt2,
                            isSelected = selectedPlayIndex == 1,
                            stakeUsd = opt1Stake(selectedStakeOption, parlayRiskUsd, opt2),
                            onSelect = { onSelectPlayIndex(1) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (opt1 != null && opt2 != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = selectedPlayIndex == 0,
                                    onClick = { onSelectPlayIndex(0) },
                                    label = { Text("Option 1: Single Lock (${opt1.americanOddsLabel})") },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.primary
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                                FilterChip(
                                    selected = selectedPlayIndex == 1,
                                    onClick = { onSelectPlayIndex(1) },
                                    label = { Text("Option 2: 2-Leg Double (${opt2.americanOddsLabel})") },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.primary
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        activePlay?.let { chosen ->
                            CoverPlayOptionSubCard(
                                option = chosen,
                                isSelected = true,
                                stakeUsd = resolvedStakeUsd,
                                onSelect = {}
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun opt1Stake(
    stakeOption: CoverStakeOption,
    parlayRiskUsd: Int,
    play: CoverPlayOption
): Int = stakeOption.resolveStakeUsd(parlayRiskUsd.coerceAtLeast(5), play.decimalOdds)

@Composable
private fun CoverPlayOptionSubCard(
    option: CoverPlayOption,
    isSelected: Boolean,
    stakeUsd: Int,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onSelect,
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                    }
                    Text(
                        text = option.badgeTitle,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "${option.americanOddsLabel} • ${option.simulatedWinPct}% Win",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            option.legs.forEach { leg ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                ) {
                    TeamLogoBadge(
                        logoUrl = leg.homeLogoUrl.ifBlank { leg.awayLogoUrl },
                        teamName = leg.homeTeamFull.ifBlank { leg.selectionLabel },
                        size = 24.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = leg.selectionLabel,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "[${leg.sport.shortBadge}] ${leg.matchup} • ${leg.kickoffLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = String.format(
                    Locale.US,
                    "$%d Stake -> $%.2f Payout (%s Net) • %s EV • Trap %d/100",
                    stakeUsd,
                    option.totalPayoutUsd(stakeUsd),
                    RecommendedComboCard.formatSignedUsdCents(option.netProfitUsd(stakeUsd)),
                    RecommendedComboCard.formatSignedPct(option.evPercent),
                    option.trapRiskScore
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = option.whyShouldHit,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 1-Tap "Live Final-Leg Hedge Calculator" Sheet:
 * Calculates exact opposing FanDuel dollar hedge stake to lock in equal guaranteed net profit
 * regardless of whether the final leg of an active parlay wins or loses.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveFinalLegHedgeSheet(
    card: RecommendedComboCard,
    defaultOriginalStakeUsd: Int,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val effectiveStake = card.recommendedStakeUsd ?: defaultOriginalStakeUsd
    val defaultTotalPayout = ((effectiveStake * card.combinedMultiplier) * 100.0).roundToInt() / 100.0
    val finalLeg = card.legs.lastOrNull()

    var payoutInput by rememberSaveable(card.cardId) {
        mutableStateOf(String.format(Locale.US, "%.2f", defaultTotalPayout))
    }
    var originalStakeInput by rememberSaveable(card.cardId) {
        mutableStateOf(effectiveStake.toString())
    }
    var opposingOddsInput by rememberSaveable(card.cardId) {
        mutableStateOf("-110")
    }

    val parsedPayout = payoutInput.toDoubleOrNull()?.coerceAtLeast(1.0) ?: defaultTotalPayout
    val parsedOrigStake = originalStakeInput.toDoubleOrNull()?.coerceAtLeast(0.0) ?: effectiveStake.toDouble()
    val parsedOpposingAm = opposingOddsInput.trim().removePrefix("+").toIntOrNull()?.let { raw ->
        if (abs(raw) < 100) -110 else raw.coerceIn(-2000, 2500)
    } ?: -110

    val opposingDecimal = RecommendedComboCard.americanToDecimalOdds(parsedOpposingAm)
    // Equal-profit hedge math: ParlayTotalPayout - OrigStake - HedgeStake == (HedgeStake * OpposingDecimal) - HedgeStake - OrigStake
    // => HedgeStake = ParlayTotalPayout / OpposingDecimal
    val exactHedgeStake = parsedPayout / opposingDecimal
    val totalOutlay = parsedOrigStake + exactHedgeStake
    val guaranteedNetProfit = parsedPayout - totalOutlay

    // Breakeven Savers Stake (merely recovers original stake if parlay misses):
    val saverHedgeStake = parsedOrigStake / (opposingDecimal - 1.0).coerceAtLeast(0.1)
    val netIfParlayWinsWithSaver = parsedPayout - parsedOrigStake - saverHedgeStake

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
                .padding(bottom = 32.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Calculate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Live Final-Leg Hedge Calculator",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (finalLeg != null) {
                    "Slip: ${card.title} • Final Leg: ${finalLeg.selectionLabel} (${finalLeg.matchup})"
                } else {
                    "Lock in guaranteed net profit when your parlay is down to its final remaining game."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = originalStakeInput,
                    onValueChange = { originalStakeInput = it },
                    label = { Text("Original Stake ($)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("hedge_orig_stake_input")
                )

                OutlinedTextField(
                    value = payoutInput,
                    onValueChange = { payoutInput = it },
                    label = { Text("Total Parlay Payout ($)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("hedge_payout_input")
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedTextField(
                value = opposingOddsInput,
                onValueChange = { opposingOddsInput = it },
                label = { Text("Opposing Side FanDuel American Odds (e.g. -110, +135)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("hedge_opposing_odds_input")
            )

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("-135", "-115", "-110", "+105", "+125", "+155", "+190").forEach { preset ->
                    FilterChip(
                        selected = opposingOddsInput.trim() == preset,
                        onClick = { opposingOddsInput = preset },
                        label = { Text(preset, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Primary Equal-Profit Lock Card
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "EQUAL-PROFIT HEDGE (100% LOCKED OUTCOME)",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = String.format(Locale.US, "Bet $%.2f on Opposing Side (%s)", exactHedgeStake, RecommendedComboCard.formatAmericanOdds(parsedOpposingAm)),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    val profitSign = if (guaranteedNetProfit >= 0) "+" else "-"
                    Text(
                        text = String.format(
                            Locale.US,
                            "Guaranteed Net Profit Either Way: %s$%.2f (Total Outlay: $%.2f)",
                            profitSign,
                            abs(guaranteedNetProfit),
                            totalOutlay
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.3f))
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = String.format(
                            Locale.US,
                            "• If Parlay Wins: Collects $%.2f - $%.2f total staked = %s$%.2f net\n• If Opposing Hedge Wins: Collects $%.2f - $%.2f total staked = %s$%.2f net",
                            parsedPayout,
                            totalOutlay,
                            profitSign,
                            abs(guaranteedNetProfit),
                            exactHedgeStake * opposingDecimal,
                            totalOutlay,
                            profitSign,
                            abs(guaranteedNetProfit)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Freeroll Stake-Saver Alternative
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "ALTERNATIVE: FREEROLL STAKE-SAVER HEDGE",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = String.format(
                            Locale.US,
                            "Bet $%.2f on Opposing Side -> $0.00 breakeven if parlay loses, or %s net if parlay hits.",
                            saverHedgeStake,
                            RecommendedComboCard.formatSignedUsdCents(netIfParlayWinsWithSaver)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}
