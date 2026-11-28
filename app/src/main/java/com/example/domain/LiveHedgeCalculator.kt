package com.example.domain

import com.example.data.local.GradedSlipLeg
import com.example.model.LegSettlementStatus
import com.example.model.RecommendedComboCard
import kotlin.math.abs
import kotlin.math.roundToInt

data class RepricedSlipSettlement(
    val overallStatus: LegSettlementStatus,
    val effectiveDecimalMultiplier: Double,
    val grossPayoutUsd: Double,
    val netProfitUsd: Double,
    val activeWonCount: Int,
    val pendingCount: Int,
    val pushOrVoidCount: Int
)

data class LastLegHedgeOpportunity(
    val slipId: String,
    val remainingLeg: GradedSlipLeg,
    val originalStakeUsd: Double,
    val activeGrossPayoutUsd: Double,
    val opposingSelectionLabel: String,
    val opposingAmericanOdds: Int,
    val opposingDecimalOdds: Double,
    val bestOpposingSportsbook: String,
    val equalProfitHedgeStakeUsd: Double,
    val lockedNetRiskFreeProfitUsd: Double,
    val breakevenFreerollStakeUsd: Double,
    val freerollMaxUpsideNetUsd: Double
)

object LiveHedgeCalculator {

    /**
     * Full Push/Void + Profit Boost Parlay Repricing:
     * - Any `LOST` leg settles the entire parlay immediately as `LOST` (`netProfit = -stakeUsd`, `grossPayout = 0.0`).
     * - Any `PENDING` leg (with zero `LOST` legs) keeps the parlay `PENDING`, while computing the
     *   reduced potential payout after setting any `PUSH`/`VOID` legs to `1.00x`.
     * - When all legs are settled with zero `LOST` legs:
     *   - If every leg is `PUSH` or `VOID`, overall status is `PUSH` (`grossPayout = stakeUsd`, `netProfit = 0.0`).
     *   - Otherwise (`>= 1` `WON` leg), `PUSH` and `VOID` legs drop to `1.00x`, remaining `WON` legs
     *     multiply together (`baseDec`), optional `profitBoostPct` (`0`, `25`, `30`, `50`) boosts net profit
     *     (`effectiveDec = 1.0 + (baseDec - 1.0) * (1.0 + profitBoostPct / 100.0)`), and exact net payout settles.
     */
    fun repriceSlipWithPushVoid(
        legs: List<GradedSlipLeg>,
        stakeUsd: Double,
        profitBoostPct: Int = 0
    ): RepricedSlipSettlement {
        val safeStake = stakeUsd.coerceAtLeast(0.0)
        if (legs.isEmpty()) {
            return RepricedSlipSettlement(
                overallStatus = LegSettlementStatus.PENDING,
                effectiveDecimalMultiplier = 1.0,
                grossPayoutUsd = safeStake,
                netProfitUsd = 0.0,
                activeWonCount = 0,
                pendingCount = 0,
                pushOrVoidCount = 0
            )
        }

        var hasLost = false
        var wonCount = 0
        var pendingCount = 0
        var pushVoidCount = 0
        var baseActiveMultiplier = 1.0

        for (leg in legs) {
            when (leg.settlementStatus) {
                LegSettlementStatus.LOST -> hasLost = true
                LegSettlementStatus.WON -> {
                    wonCount++
                    baseActiveMultiplier *= leg.decimalOdds.coerceAtLeast(1.01)
                }
                LegSettlementStatus.PENDING -> {
                    pendingCount++
                    baseActiveMultiplier *= leg.decimalOdds.coerceAtLeast(1.01)
                }
                LegSettlementStatus.PUSH, LegSettlementStatus.VOID -> {
                    pushVoidCount++
                    // Multiplier strictly repriced to 1.00x
                }
            }
        }

        if (hasLost) {
            return RepricedSlipSettlement(
                overallStatus = LegSettlementStatus.LOST,
                effectiveDecimalMultiplier = 0.0,
                grossPayoutUsd = 0.0,
                netProfitUsd = roundCents(-safeStake),
                activeWonCount = wonCount,
                pendingCount = pendingCount,
                pushOrVoidCount = pushVoidCount
            )
        }

        if (pendingCount == 0 && wonCount == 0) {
            val allVoid = legs.all { it.settlementStatus == LegSettlementStatus.VOID }
            return RepricedSlipSettlement(
                overallStatus = if (allVoid) LegSettlementStatus.VOID else LegSettlementStatus.PUSH,
                effectiveDecimalMultiplier = 1.0,
                grossPayoutUsd = roundCents(safeStake),
                netProfitUsd = 0.0,
                activeWonCount = 0,
                pendingCount = 0,
                pushOrVoidCount = pushVoidCount
            )
        }

        val boostFactor = 1.0 + (profitBoostPct.coerceIn(0, 200) / 100.0)
        val effectiveDec = if (baseActiveMultiplier > 1.0) {
            1.0 + (baseActiveMultiplier - 1.0) * boostFactor
        } else {
            1.0
        }
        val gross = roundCents(safeStake * effectiveDec)
        val net = roundCents(gross - safeStake)
        val status = if (pendingCount > 0) LegSettlementStatus.PENDING else LegSettlementStatus.WON

        return RepricedSlipSettlement(
            overallStatus = status,
            effectiveDecimalMultiplier = effectiveDec,
            grossPayoutUsd = gross,
            netProfitUsd = net,
            activeWonCount = wonCount,
            pendingCount = pendingCount,
            pushOrVoidCount = pushVoidCount
        )
    }

    /**
     * Automatic Live Last-Leg Hedge Calculator:
     * Triggers whenever an active slip has zero `LOST` legs, at least 1 `WON` leg (`N - 1` active legs WON),
     * and EXACTLY `1` leg remaining `PENDING`.
     *
     * Formulas:
     * (a) Equal-Profit Hedge Stake:  H = parlayGrossPayout / opposingDecimalOdds
     * (b) Locked Net Risk-Free Profit: lockedProfit = parlayGrossPayout - originalStake - H
     * (c) Breakeven / Free-Roll Stake: H_freeroll = originalStake / (opposingDecimalOdds - 1.0)
     */
    fun evaluateLastLegHedge(
        slipId: String,
        legs: List<GradedSlipLeg>,
        stakeUsd: Double,
        profitBoostPct: Int = 0,
        liveOpposingBookOverride: String? = null,
        liveOpposingOddsOverride: Int? = null
    ): LastLegHedgeOpportunity? {
        if (legs.size < 2 || stakeUsd <= 0.0) return null
        if (legs.any { it.settlementStatus == LegSettlementStatus.LOST }) return null

        val pendingLegs = legs.filter { it.settlementStatus == LegSettlementStatus.PENDING }
        val wonLegs = legs.filter { it.settlementStatus == LegSettlementStatus.WON }
        if (pendingLegs.size != 1 || wonLegs.isEmpty()) return null

        val finalLeg = pendingLegs.first()
        val repriced = repriceSlipWithPushVoid(
            legs = legs,
            stakeUsd = stakeUsd,
            profitBoostPct = profitBoostPct
        )
        val parlayGrossPayout = repriced.grossPayoutUsd
        if (parlayGrossPayout <= stakeUsd) return null

        val oppAmerican = liveOpposingOddsOverride
            ?: finalLeg.opposingBestAmericanOdds
            ?: inferFairWithVigOpposingOdds(finalLeg.americanOdds)
        val oppDecimal = RecommendedComboCard.americanToDecimalOdds(oppAmerican).coerceAtLeast(1.04)
        val bestBook = liveOpposingBookOverride
            ?: finalLeg.opposingBestBookName?.takeIf { it.isNotBlank() }
            ?: "FanDuel / Colorado Best Book"

        val equalProfitHedgeStake = parlayGrossPayout / oppDecimal
        val lockedNetProfit = parlayGrossPayout - stakeUsd - equalProfitHedgeStake
        val freerollStake = stakeUsd / (oppDecimal - 1.0).coerceAtLeast(0.04)
        val freerollUpsideNet = parlayGrossPayout - stakeUsd - freerollStake

        return LastLegHedgeOpportunity(
            slipId = slipId,
            remainingLeg = finalLeg,
            originalStakeUsd = roundCents(stakeUsd),
            activeGrossPayoutUsd = roundCents(parlayGrossPayout),
            opposingSelectionLabel = buildOpposingSelectionLabel(finalLeg),
            opposingAmericanOdds = oppAmerican,
            opposingDecimalOdds = oppDecimal,
            bestOpposingSportsbook = bestBook,
            equalProfitHedgeStakeUsd = roundCents(equalProfitHedgeStake),
            lockedNetRiskFreeProfitUsd = roundCents(lockedNetProfit),
            breakevenFreerollStakeUsd = roundCents(freerollStake),
            freerollMaxUpsideNetUsd = roundCents(freerollUpsideNet)
        )
    }

    private fun inferFairWithVigOpposingOdds(legAmericanOdds: Int): Int {
        // Standard ~4.5% two-way bookmaker hold estimate when live opposing price wasn't cached yet
        val legImplied = SharpConsensusEngine.rawImpliedProbability(legAmericanOdds)
        val oppImplied = (1.045 - legImplied).coerceIn(0.08, 0.92)
        return if (oppImplied <= 0.5) {
            (((1.0 - oppImplied) / oppImplied) * 100.0).roundToInt().coerceAtLeast(100)
        } else {
            (-((oppImplied / (1.0 - oppImplied)) * 100.0).roundToInt()).coerceAtMost(-102)
        }
    }

    private fun buildOpposingSelectionLabel(leg: GradedSlipLeg): String {
        val sideUpper = leg.selectionSide.uppercase()
        val lineStr = leg.numericLine?.let { line ->
            if (abs(line - line.roundToInt()) < 1e-6) line.roundToInt().toString()
            else String.format(java.util.Locale.US, "%.1f", line)
        }
        return when (sideUpper) {
            "OVER" -> "Under ${lineStr ?: ""} (${leg.matchup})".trim()
            "UNDER" -> "Over ${lineStr ?: ""} (${leg.matchup})".trim()
            "HOME" -> {
                val oppTeam = leg.matchup.substringBefore("@").substringBefore("vs").trim().ifEmpty { "Away" }
                if (leg.marketGroup == "SPREAD" && leg.numericLine != null) {
                    val oppLine = -leg.numericLine
                    val fmt = if (oppLine > 0) "+${formatHalf(oppLine)}" else formatHalf(oppLine)
                    "$oppTeam $fmt"
                } else {
                    "$oppTeam ML"
                }
            }
            "AWAY" -> {
                val oppTeam = leg.matchup.substringAfter("@", leg.matchup.substringAfter("vs", "Home")).trim()
                if (leg.marketGroup == "SPREAD" && leg.numericLine != null) {
                    val oppLine = -leg.numericLine
                    val fmt = if (oppLine > 0) "+${formatHalf(oppLine)}" else formatHalf(oppLine)
                    "$oppTeam $fmt"
                } else {
                    "$oppTeam ML"
                }
            }
            else -> "Opposite Side of ${leg.selectionLabel}"
        }
    }

    private fun formatHalf(v: Double): String {
        return if (abs(v - v.roundToInt()) < 1e-6) {
            v.roundToInt().toString()
        } else {
            String.format(java.util.Locale.US, "%.1f", v)
        }
    }

    private fun roundCents(value: Double): Double =
        (value * 100.0).roundToInt() / 100.0
}
