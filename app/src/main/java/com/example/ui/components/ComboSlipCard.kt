package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.BookmarkAdded
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ComboLeg
import com.example.model.LegArchetype
import com.example.model.ProfitBoostOption
import com.example.model.RecommendedComboCard
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ComboSlipCard(
    card: RecommendedComboCard,
    allocatedUnits: Int,
    totalSessionUnits: Int,
    isTrackedInHistory: Boolean,
    isSavingToHistory: Boolean,
    sniperCreditsRemaining: Int,
    isBonusBetMode: Boolean = false,
    isLockedInBankroll: Boolean = false,
    onLockBetToBankroll: ((stakeUsd: Double, profitBoost: ProfitBoostOption) -> Unit)? = null,
    onSnipeClick: () -> Unit,
    onOpenBreakdown: () -> Unit,
    onSaveToHistory: () -> Unit,
    onOpenHedgeCalculator: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val allVerified = card.legs.isNotEmpty() && card.legs.all { it.isSniperVerified }
    val effectiveStake = card.recommendedStakeUsd ?: allocatedUnits
    val effectiveSessionTotal = if (card.recommendedStakeUsd != null) effectiveStake else totalSessionUnits
    val projectedReturn = card.projectedReturnUnits(effectiveStake, isBonusBet = isBonusBetMode)
    val projectedNet = card.projectedNetGainUnits(effectiveStake, effectiveSessionTotal, isBonusBet = isBonusBetMode)

    var selectedStakeUsd by rememberSaveable(card.cardId, effectiveStake) {
        mutableIntStateOf(effectiveStake.coerceIn(5, 250))
    }
    var selectedBoostName by rememberSaveable(card.cardId) {
        mutableStateOf(ProfitBoostOption.NONE.name)
    }
    val selectedBoost = runCatching { ProfitBoostOption.valueOf(selectedBoostName) }
        .getOrDefault(ProfitBoostOption.NONE)

    val isNegEv = card.isNegativeEvWarning || card.evPercent < 0.0

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(
            width = 1.dp,
            color = when {
                isLockedInBankroll -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.85f)
                isNegEv -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.72f)
                allVerified -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.7f)
                card.isBestAvailableFallback -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
                else -> MaterialTheme.colorScheme.outline
            }
        ),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 7.dp)
            .testTag("combo_slip_card_${card.cardId}")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Card Top Strategy Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val useAmberBadge = isNegEv || card.hasUnpricedModelLeans || card.isBestAvailableFallback
                        Surface(
                            color = if (useAmberBadge) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            },
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = card.strategyTag.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (useAmberBadge) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }

                        if (card.hasSteamLagLeg) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = "STEAM LAG",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = card.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                // Multiplier & Session Return Pill
                Surface(
                    color = if (isNegEv) {
                        MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.75f)
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        1.dp,
                        if (isNegEv) MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f)
                        else MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f)
                    )
                ) {
                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "${card.americanOddsLabel} (${card.combinedMultiplier}x)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (isNegEv) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary
                        )
                        if (isBonusBetMode) {
                            val bonusEv = card.bonusBetConversionEvUsd(effectiveStake)
                            val bonusNetStr = RecommendedComboCard.formatSignedUsd(projectedReturn.toDouble())
                            Text(
                                text = "$$effectiveStake Bonus -> $bonusNetStr Net",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Bonus EV: ${RecommendedComboCard.formatSignedUsdCents(bonusEv)}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        } else {
                            val netLabel = RecommendedComboCard.formatSignedUsd(projectedNet.toDouble())
                            Text(
                                text = "$$effectiveStake -> $$projectedReturn ($netLabel Net)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            // V7 10-Book Best Line Parlay Banner (Colorado Legal Books)
            if (!card.bestBookParlayBanner.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)),
                    modifier = Modifier.testTag("best_parlay_book_banner_${card.cardId}")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.TrendingUp,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = card.bestBookParlayBanner,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }

            // What Changed & Why Live Refresh Diff Banner
            if (!card.whatChangedBanner.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SwapHoriz,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = card.whatChangedBanner,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }

            if (!card.redTeamSummary.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                    modifier = Modifier.testTag("red_team_badge_${card.cardId}")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.VerifiedUser,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = card.redTeamSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Model Projected Hit %, Expected Value & Quarter-Kelly Log-Growth Bar
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Implied Odds: ${card.coinFlipBaselinePct}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Model: ${card.modelProjectedHitPct}% (${RecommendedComboCard.formatSignedPct(card.evPercent)} EV)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (isNegEv) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { (card.modelProjectedHitPct / 50.0).toFloat().coerceIn(0.06f, 1.0f) },
                        color = if (isNegEv) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary,
                        trackColor = MaterialTheme.colorScheme.outline,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )
                    if (card.expectedLogGrowth > 0.0 || !card.copulaMethodNote.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        val kellyText = String.format(
                            Locale.US,
                            "1/4 Kelly Sizing: %.1f%% Bankroll • Log-Growth G: %+.3f%%",
                            card.quarterKellyFraction * 100.0,
                            card.expectedLogGrowth * 100.0
                        )
                        Text(
                            text = if (!card.copulaMethodNote.isNullOrBlank()) {
                                "$kellyText • ${card.copulaMethodNote}"
                            } else {
                                kellyText
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (isNegEv) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Negative EV Warning (${RecommendedComboCard.formatSignedPct(card.evPercent)} EV): Compounding bookmaker vig outweighs raw model edge on this multi-leg ticket.",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.testTag("neg_ev_warning_${card.cardId}")
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = card.correlationSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Legs List (2 to 10 Legs with 24dp Logos + Full Readable Names)
            card.legs.forEachIndexed { index, leg ->
                LegRowItem(leg = leg)
                if (index < card.legs.lastIndex) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                        modifier = Modifier.padding(vertical = 10.dp)
                    )
                }
            }

            // V7 One-Tap [ Lock Bet ($ Stake) ] + Profit Boost % Bankroll Bar
            if (onLockBetToBankroll != null && !card.hasUnpricedModelLeans) {
                Spacer(modifier = Modifier.height(14.dp))
                val boostFactor = 1.0 + (selectedBoost.boostPct / 100.0)
                val boostedMult = 1.0 + (card.combinedMultiplier - 1.0).coerceAtLeast(0.0) * boostFactor
                val boostedGross = ((selectedStakeUsd * boostedMult) * 100.0).roundToInt() / 100.0
                val boostedNet = ((boostedGross - selectedStakeUsd) * 100.0).roundToInt() / 100.0

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        1.dp,
                        if (isLockedInBankroll) MaterialTheme.colorScheme.secondary.copy(alpha = 0.7f)
                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Real Bankroll Placement (Auto-Settles)",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "$$selectedStakeUsd -> $${String.format(Locale.US, "%.2f", boostedGross)} (${RecommendedComboCard.formatSignedUsdCents(boostedNet)})",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(5, 10, 15, 20, 25, 50).forEach { amt ->
                                FilterChip(
                                    selected = selectedStakeUsd == amt,
                                    onClick = { selectedStakeUsd = amt },
                                    label = { Text("$$amt", style = MaterialTheme.typography.labelSmall) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.primary
                                    )
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ProfitBoostOption.entries.forEach { opt ->
                                FilterChip(
                                    selected = selectedBoost == opt,
                                    onClick = { selectedBoostName = opt.name },
                                    label = { Text(opt.label, style = MaterialTheme.typography.labelSmall) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                        selectedLabelColor = MaterialTheme.colorScheme.tertiary
                                    )
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        Button(
                            onClick = {
                                onLockBetToBankroll(selectedStakeUsd.toDouble(), selectedBoost)
                            },
                            enabled = !isLockedInBankroll,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isLockedInBankroll) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.secondary
                                },
                                contentColor = if (isLockedInBankroll) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.onSecondary
                                }
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("lock_bet_button_${card.cardId}")
                        ) {
                            Icon(
                                imageVector = if (isLockedInBankroll) Icons.Filled.CheckCircle else Icons.Filled.Lock,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isLockedInBankroll) {
                                    "Locked in Real Bankroll • Auto-Settles on Final"
                                } else {
                                    val boostTag = if (selectedBoost.boostPct > 0) " (${selectedBoost.label})" else ""
                                    "Lock Bet ($$selectedStakeUsd)$boostTag"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Action Footer Row 1: Snipe FanDuel Odds + Hedge Final Leg + Track Slip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onSnipeClick,
                    enabled = !card.isSniping && !allVerified && sniperCreditsRemaining >= 1,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (allVerified) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        },
                        contentColor = if (allVerified) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.onTertiary
                        }
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("snipe_button_${card.cardId}")
                ) {
                    if (card.isSniping) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onTertiary
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Sniping…", style = MaterialTheme.typography.labelMedium)
                    } else if (allVerified) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Sniped",
                            style = MaterialTheme.typography.labelMedium
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Bolt,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Snipe (-1 Cr)",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                OutlinedButton(
                    onClick = onOpenHedgeCalculator,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.65f)),
                    modifier = Modifier.testTag("hedge_final_leg_button_${card.cardId}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Calculate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.btn_hedge_final_leg),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                OutlinedButton(
                    onClick = onSaveToHistory,
                    enabled = !isTrackedInHistory && !isSavingToHistory,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        1.dp,
                        if (isTrackedInHistory) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier.testTag("save_history_button_${card.cardId}")
                ) {
                    Icon(
                        imageVector = if (isTrackedInHistory) {
                            Icons.Filled.BookmarkAdded
                        } else {
                            Icons.Outlined.BookmarkAdd
                        },
                        contentDescription = null,
                        tint = if (isTrackedInHistory) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (isTrackedInHistory) "Tracked" else "Cloud",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isTrackedInHistory) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            TextButton(
                onClick = onOpenBreakdown,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("why_beats_5050_button_${card.cardId}")
            ) {
                Icon(
                    imageVector = Icons.Filled.Insights,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.btn_why_beats_5050),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LegRowItem(leg: ComboLeg) {
    val picksAway = leg.awayTeamFull.isNotBlank() &&
        leg.selectionLabel.contains(leg.awayTeamFull, ignoreCase = true)
    val primaryLogo = if (picksAway) {
        leg.awayLogoUrl.ifBlank { leg.homeLogoUrl }
    } else {
        leg.homeLogoUrl.ifBlank { leg.awayLogoUrl }
    }
    val primaryTeamName = if (picksAway) {
        leg.awayTeamFull.ifBlank { leg.selectionLabel }
    } else {
        leg.homeTeamFull.ifBlank { leg.selectionLabel }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // Matchup & Kickoff Header Row with Dual 20dp Team Logos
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
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = leg.sport.shortBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = buildString {
                        append(leg.matchup)
                        if (leg.kickoffLabel.isNotBlank()) append(" • ${leg.kickoffLabel}")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            val isLegAmber = !leg.hasBookmakerOdds || leg.evPercent < 0.0
            Surface(
                color = if (isLegAmber) {
                    MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.75f)
                } else {
                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f)
                },
                shape = RoundedCornerShape(6.dp)
            ) {
                Text(
                    text = if (leg.hasBookmakerOdds) {
                        "${leg.estimatedLegHitPct}% • ${RecommendedComboCard.formatSignedPct(leg.evPercent)} EV"
                    } else {
                        "UNPRICED • ${leg.estimatedLegHitPct}% Fair"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isLegAmber) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Main Pick Row: 24dp Official Team Logo + Full Selection Label + FanDuel American Odds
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
                    logoUrl = primaryLogo,
                    teamName = primaryTeamName,
                    size = 24.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = leg.selectionLabel,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = leg.marketCategory.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = leg.benchmarkLine,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }

        Spacer(modifier = Modifier.height(5.dp))

        // Archetype + Catalyst + Best Line + Steam Lag + Sniper Badges
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Surface(
                color = when (leg.archetype) {
                    LegArchetype.HIGH_FLOOR_ANCHOR -> MaterialTheme.colorScheme.primaryContainer
                    LegArchetype.REASONABLE_SUSPICION_SWING -> MaterialTheme.colorScheme.tertiaryContainer
                    LegArchetype.BEST_AVAILABLE_LEAN -> MaterialTheme.colorScheme.surfaceContainerHigh
                    LegArchetype.CORE_VALUE -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                },
                shape = RoundedCornerShape(6.dp)
            ) {
                Text(
                    text = leg.archetype.shortTag,
                    style = MaterialTheme.typography.labelSmall,
                    color = when (leg.archetype) {
                        LegArchetype.HIGH_FLOOR_ANCHOR -> MaterialTheme.colorScheme.primary
                        LegArchetype.REASONABLE_SUSPICION_SWING -> MaterialTheme.colorScheme.tertiary
                        LegArchetype.BEST_AVAILABLE_LEAN -> MaterialTheme.colorScheme.onSurfaceVariant
                        LegArchetype.CORE_VALUE -> MaterialTheme.colorScheme.secondary
                    },
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }

            if (leg.hasSteamLag) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f))
                ) {
                    Text(
                        text = "STEAM LAG ≥3.5%",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }

            if (!leg.bestLineBadge.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = leg.bestLineBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }

            if (!leg.catalystBadge.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f))
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.LocalFireDepartment,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = leg.catalystBadge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
            }

            if (leg.trapRiskScore != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "Trap ${leg.trapRiskScore}/100",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .background(
                        color = when {
                            leg.isSniperVerified -> MaterialTheme.colorScheme.tertiaryContainer
                            !leg.hasBookmakerOdds -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.75f)
                            else -> MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        shape = RoundedCornerShape(6.dp)
                    )
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = when {
                        leg.isSniperVerified -> "Verified Live FanDuel Odds"
                        !leg.hasBookmakerOdds -> leg.targetEntryBadge ?: "Model-Only Unpriced Lean"
                        else -> "Verified .0/.5 Book Line"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (leg.isSniperVerified || !leg.hasBookmakerOdds) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }

        if (!leg.sniperDeltaBadge.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = leg.sniperDeltaBadge,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }

        if (!leg.syntheticComparisonText.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(5.dp))
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                shape = RoundedCornerShape(6.dp)
            ) {
                Text(
                    text = leg.syntheticComparisonText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = leg.zeroBiasRationale,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
