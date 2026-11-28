package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import com.example.R
import com.example.model.AiDriveMode
import com.example.model.AppSettings
import com.example.model.AutoRefreshInterval
import com.example.model.BuyLowCandidate
import com.example.model.EngineMode
import com.example.model.GameState
import com.example.model.LiveGameEvent
import com.example.model.RecommendedComboCard
import com.example.model.SessionSplitConfig
import com.example.model.SportLeague
import com.example.model.TokenGovernorTelemetry
import java.util.Locale

@Composable
fun HeroTelemetryHeader(
    settings: AppSettings,
    lastSyncedText: String,
    liveCount: Int,
    activeFeedCount: Int,
    onOpenSettings: () -> Unit,
    onToggleNotifications: () -> Unit,
    onSignOut: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(bottomStart = 22.dp, bottomEnd = 22.dp))
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_hero_stadium_1795587626134),
            contentDescription = stringResource(R.string.cd_hero_banner),
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(164.dp)
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(164.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0x99070B12),
                            Color(0xE6070B12),
                            MaterialTheme.colorScheme.background
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (activeFeedCount > 0) MaterialTheme.colorScheme.secondary
                                    else MaterialTheme.colorScheme.tertiary
                                )
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Text(
                        text = if (lastSyncedText.isNotBlank()) {
                            "Last Synced $lastSyncedText • $activeFeedCount ESPN Feeds • $liveCount Live"
                        } else {
                            stringResource(R.string.label_syncing)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Compact Sniper Credits Remaining Pill
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(50),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .clickable(onClick = onOpenSettings)
                            .testTag("sniper_credits_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Bolt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            val apiRemSuffix = settings.oddsApiHeadersRemaining?.let { " • API:$it" }.orEmpty()
                            Text(
                                text = "${settings.sniperCreditsRemaining}/${settings.dailySniperBudget} Cr$apiRemSuffix",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                    }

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
                            }
                        )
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
                            tint = MaterialTheme.colorScheme.onSurface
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
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Mode Selector + Auto-Refresh Chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.college_rule_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier
                        .background(
                            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                            RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
    }
}

@Composable
fun SportAndModeControlBar(
    enabledLeagues: Set<SportLeague>,
    selectedTickerFilter: SportLeague?,
    activeCountsBySport: Map<SportLeague, Int> = emptyMap(),
    engineMode: EngineMode,
    autoRefreshInterval: AutoRefreshInterval,
    onSelectTickerSport: (SportLeague?) -> Unit,
    onOpenMoreSports: () -> Unit,
    onSelectMode: (EngineMode) -> Unit,
    onCycleAutoRefresh: () -> Unit
) {
    val totalActiveGames = activeCountsBySport.values.sum()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Sport Filter Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = selectedTickerFilter == null,
                onClick = { onSelectTickerSport(null) },
                label = {
                    Text(
                        text = if (totalActiveGames > 0) "All ($totalActiveGames)" else "All (${enabledLeagues.size})",
                        style = MaterialTheme.typography.labelMedium
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier.testTag("sport_chip_all")
            )

            SportLeague.entries
                .filter { it in enabledLeagues }
                .sortedBy { it.priorityTier }
                .forEach { league ->
                    val count = activeCountsBySport[league] ?: 0
                    val chipText = if (count > 0) "${league.shortBadge} ($count)" else league.shortBadge
                    FilterChip(
                        selected = selectedTickerFilter == league,
                        onClick = { onSelectTickerSport(league) },
                        label = {
                            Text(
                                text = chipText,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (league.priorityTier == 1 || selectedTickerFilter == league) {
                                    FontWeight.Bold
                                } else {
                                    FontWeight.Medium
                                }
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier.testTag("sport_chip_${league.name.lowercase()}")
                    )
                }

            FilterChip(
                selected = false,
                onClick = onOpenMoreSports,
                label = {
                    Text(
                        text = stringResource(R.string.btn_more_sports),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                },
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = false,
                    borderColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)
                ),
                modifier = Modifier.testTag("more_sports_button")
            )
        }

        // Engine Mode + Auto-Refresh Selector
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            EngineMode.entries.forEach { mode ->
                val isSelected = engineMode == mode
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelectMode(mode) },
                    label = {
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.secondary
                    ),
                    modifier = Modifier.testTag("mode_chip_${mode.name.lowercase()}")
                )
            }

            FilterChip(
                selected = autoRefreshInterval != AutoRefreshInterval.OFF,
                onClick = onCycleAutoRefresh,
                label = {
                    Text(
                        text = "Auto: ${autoRefreshInterval.label}",
                        style = MaterialTheme.typography.labelMedium
                    )
                },
                modifier = Modifier.testTag("auto_refresh_chip")
            )
        }
    }
}

@Composable
fun LiveEdgeTickerRow(
    events: List<LiveGameEvent>,
    onEventClick: (LiveGameEvent) -> Unit
) {
    if (events.isEmpty()) return

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.section_live_ticker),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "${events.size} Games",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("live_edge_ticker_row")
        ) {
            items(events, key = { "${it.sport.name}_${it.eventId}" }) { event ->
                TickerGameCard(event = event, onClick = { onEventClick(event) })
            }
        }
    }
}

@Composable
private fun TickerGameCard(
    event: LiveGameEvent,
    onClick: () -> Unit
) {
    MatchupGameCardContent(
        event = event,
        isSelected = false,
        onClick = onClick,
        modifier = Modifier
            .width(276.dp)
            .testTag("ticker_card_${event.eventId}")
    )
}

/**
 * Full-width Matchup Board Card used on the Left Pane when the Galaxy Z Fold8 Ultra is unfolded.
 */
@Composable
fun MatchupBoardCard(
    event: LiveGameEvent,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    MatchupGameCardContent(
        event = event,
        isSelected = isSelected,
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .testTag("unfolded_matchup_card_${event.eventId}")
    )
}

@Composable
private fun MatchupGameCardContent(
    event: LiveGameEvent,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLive = event.state == GameState.IN
    val timeOrStatus = if (isLive) {
        event.statusDetail.ifBlank { "Live" }
    } else {
        event.localKickoffLabel.ifBlank { event.statusDetail }
    }

    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.surfaceContainerHigh
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        ),
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = when {
                isSelected -> MaterialTheme.colorScheme.primary
                event.isHighAlertEdge -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.75f)
                isLive -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f)
                else -> MaterialTheme.colorScheme.outline
            }
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = event.sport.shortBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                Text(
                    text = timeOrStatus,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isLive) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Away Team (24dp Logo + Full Name + Record + Live Score)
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
                        text = buildString {
                            append(event.awayName)
                            if (event.awayRecord.isNotBlank()) append(" (${event.awayRecord})")
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (event.state != GameState.PRE) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = event.awayScore.toString(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Home Team (24dp Logo + Full Name + Record + Live Score)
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
                        text = buildString {
                            append(event.homeName)
                            if (event.homeRecord.isNotBlank()) append(" (${event.homeRecord})")
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (event.state != GameState.PRE) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = event.homeScore.toString(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            val lineSummary = if (event.hasAnyLiveBookmakerOdds) {
                buildString {
                    val mlFallback = if (event.homeMoneylineOdds != null || event.awayMoneylineOdds != null) {
                        "ML ${event.awayName} ${event.awayMoneylineOdds?.let { RecommendedComboCard.formatAmericanOdds(it) } ?: "—"} / ${event.homeName} ${event.homeMoneylineOdds?.let { RecommendedComboCard.formatAmericanOdds(it) } ?: "—"}"
                    } else {
                        "Bookmaker Priced"
                    }
                    append(event.baselineMarginText ?: mlFallback)
                    if (event.baselineTotalValue != null) {
                        append(" • O/U ${event.baselineTotalValue}")
                    }
                }
            } else {
                event.syntheticLine?.playableEntryBadge ?: "Unpriced Market • No Bookmaker Line Posted"
            }
            Text(
                text = lineSummary,
                style = MaterialTheme.typography.labelSmall,
                color = if (event.hasAnyLiveBookmakerOdds) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.tertiary
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (event.syntheticLine != null) {
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = event.syntheticLine.comparisonBarText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (event.edgeTags.isNotEmpty() || event.weather != null) {
                Spacer(modifier = Modifier.height(6.dp))
                val topBadge = event.edgeTags.firstOrNull() ?: event.weather?.summaryBadge.orEmpty()
                if (topBadge.isNotBlank()) {
                    val isAlert = topBadge.contains("ALERT") || topBadge.contains("WIND") || topBadge.contains("SPIKE")
                    Surface(
                        color = if (isAlert) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = topBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isAlert) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SessionSplitStickyBar(
    splitConfig: SessionSplitConfig,
    averageMultiplier: Double,
    onSelectSplit: (SessionSplitConfig) -> Unit
) {
    val safeMult = if (averageMultiplier >= 1.5) averageMultiplier else 6.96
    val singleHitReturn = kotlin.math.round(splitConfig.unitsPerCard * safeMult).toInt()
    val singleHitNet = singleHitReturn - splitConfig.totalSessionUnits
    val sweepReturn = singleHitReturn * splitConfig.cardCount
    val sweepNet = sweepReturn - splitConfig.totalSessionUnits

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("session_split_bar")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$20 Session Split -> ~$80+ Net",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                val netStr = RecommendedComboCard.formatSignedUsd(singleHitNet.toDouble())
                val sweepStr = RecommendedComboCard.formatSignedUsd(sweepNet.toDouble())
                Text(
                    text = if (splitConfig.cardCount == 1) {
                        "Hit -> $netStr Net ($$singleHitReturn)"
                    } else {
                        "1 Hit -> $netStr | Sweep -> $sweepStr"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SessionSplitConfig.entries.forEach { option ->
                    val selected = option == splitConfig
                    Surface(
                        onClick = { onSelectSplit(option) },
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(
                            1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("split_option_${option.name.lowercase()}")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp)
                        ) {
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.labelMedium,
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
fun TeslaDriveModeBar(
    requestedMode: AiDriveMode,
    telemetry: TokenGovernorTelemetry,
    ludicrousRemainingMinutes: Int,
    onSelectDriveMode: (AiDriveMode) -> Unit,
    onOpenLedgerSettings: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            1.dp,
            if (requestedMode == AiDriveMode.LUDICROUS) {
                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.7f)
            } else {
                MaterialTheme.colorScheme.outline
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("tesla_drive_mode_bar")
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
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
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    val effectiveLabel = if (telemetry.isDownshifted) {
                        "AI Drive: ${telemetry.effectiveDriveMode.shortLabel} (Downshifted)"
                    } else if (requestedMode == AiDriveMode.LUDICROUS && ludicrousRemainingMinutes > 0) {
                        "AI Drive: LUDICROUS (${ludicrousRemainingMinutes}m left)"
                    } else {
                        "AI Drive: ${requestedMode.title}"
                    }
                    Text(
                        text = effectiveLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Surface(
                    onClick = onOpenLedgerSettings,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.testTag("ai_budget_ledger_pill")
                ) {
                    Text(
                        text = String.format(
                            Locale.US,
                            "$%.2f / $%d mo",
                            telemetry.monthlySpendUsd,
                            telemetry.monthlyBudgetUsd
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AiDriveMode.entries.forEach { mode ->
                    val isSelected = requestedMode == mode
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectDriveMode(mode) },
                        label = {
                            val chipTxt = if (mode == AiDriveMode.LUDICROUS && isSelected && ludicrousRemainingMinutes > 0) {
                                "LUDICROUS ${ludicrousRemainingMinutes}m"
                            } else {
                                mode.shortLabel
                            }
                            Text(
                                text = chipTxt,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = if (mode == AiDriveMode.LUDICROUS) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            },
                            selectedLabelColor = if (mode == AiDriveMode.LUDICROUS) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.primary
                            }
                        ),
                        modifier = Modifier.testTag("drive_chip_${mode.name.lowercase()}")
                    )
                }
            }
        }
    }
}

@Composable
fun OffHoursLookaheadHomeCard(
    upcomingCount: Int,
    buyLowCandidates: List<BuyLowCandidate>,
    onOpenBuyLowTab: () -> Unit,
    onBuildEarlyLockNow: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("off_hours_lookahead_home_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.TrendingUp,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Upcoming Lookahead & Bounce-Back Mode",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "No live games in progress right now. Scanning $upcomingCount upcoming matchups & recent finals (${buyLowCandidates.size} cold-shooting bounce-back spots flagged).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (buyLowCandidates.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                val topSpot = buyLowCandidates.first()
                Text(
                    text = "Top Bounce-Back Spot: [${topSpot.sport.shortBadge}] ${topSpot.targetTeamName} (${topSpot.marketLineLabel} vs Fair ${topSpot.syntheticFairLineLabel}, +${topSpot.lineDiscountPts}pt edge)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onOpenBuyLowTab,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary,
                        contentColor = MaterialTheme.colorScheme.onSecondary
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("off_hours_open_buy_low_button")
                ) {
                    Text(
                        text = "Open Buy-Low (${buyLowCandidates.size})",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                if (buyLowCandidates.size >= 2) {
                    OutlinedButton(
                        onClick = onBuildEarlyLockNow,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("off_hours_build_early_lock_button")
                    ) {
                        Text(
                            text = "Lock 2-5d Early Slip",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }
    }
}
