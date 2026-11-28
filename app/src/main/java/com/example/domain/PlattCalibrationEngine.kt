package com.example.domain

import com.example.data.local.GlobalModifierWeightsEntity
import com.example.data.local.ModelCalibrationEntity
import com.example.model.MarketGroup
import kotlin.math.exp
import kotlin.math.ln

object PlattCalibrationEngine {

    private const val PROB_FLOOR: Double = 1e-5
    private const val PROB_CEIL: Double = 1.0 - 1e-5
    private const val LEARNING_RATE: Double = 0.03
    private const val L2_LAMBDA: Double = 0.05
    private const val MODIFIER_LR: Double = 0.025

    const val LIQUID_MAX_PROB_SHIFT: Double = 0.035
    const val THIN_PROP_MAX_PROB_SHIFT: Double = 0.050

    const val MODIFIER_WEIGHT_MIN: Double = 0.25
    const val MODIFIER_WEIGHT_MAX: Double = 1.75

    fun buildCalibrationKey(
        sportKey: String,
        marketGroup: MarketGroup,
        isLive: Boolean
    ): String {
        val cleanSport = sportKey.trim().lowercase().ifEmpty { "unknown" }
        val regime = if (isLive) "LIVE" else "PRE"
        return "${cleanSport}_${marketGroup.name}_$regime"
    }

    fun logit(p: Double): Double {
        val clamped = p.coerceIn(PROB_FLOOR, PROB_CEIL)
        return ln(clamped / (1.0 - clamped))
    }

    fun sigmoid(z: Double): Double {
        return when {
            z >= 35.0 -> PROB_CEIL
            z <= -35.0 -> PROB_FLOOR
            else -> (1.0 / (1.0 + exp(-z))).coerceIn(PROB_FLOOR, PROB_CEIL)
        }
    }

    /**
     * Bounds raw contextual model adjustments (weather, slump, rest, efficiency) relative to
     * the vig-free sharp consensus anchor (`p_sharp`) so local simulation signals refine
     * rather than wildly override liquid market pricing:
     * - Liquid markets (ML / Spread / Game Total): bounded to [-0.035, +0.035]
     * - Props / Team Totals / Unpriced Challenger markets: bounded to [-0.050, +0.050]
     */
    fun boundContextualProbability(
        anchorSharpProb: Double?,
        uncalibratedModelProb: Double,
        isThinOrPropMarket: Boolean
    ): Double {
        val safeModel = uncalibratedModelProb.coerceIn(0.02, 0.98)
        val anchor = anchorSharpProb ?: return safeModel
        val maxShift = if (isThinOrPropMarket) THIN_PROP_MAX_PROB_SHIFT else LIQUID_MAX_PROB_SHIFT
        val boundedDelta = (safeModel - anchor).coerceIn(-maxShift, maxShift)
        return (anchor + boundedDelta).coerceIn(0.02, 0.98)
    }

    /**
     * Platt logistic calibration: p_cal = sigmoid(alpha * logit(p_raw) + beta)
     */
    fun calibrateProbability(
        rawProb: Double,
        calibration: ModelCalibrationEntity?
    ): Double {
        val safeRaw = rawProb.coerceIn(0.01, 0.99)
        val alpha = calibration?.alpha ?: 1.0
        val beta = calibration?.beta ?: 0.0
        return sigmoid(alpha * logit(safeRaw) + beta).coerceIn(0.01, 0.99)
    }

    /**
     * Online L2-regularized logistic gradient descent executed idempotently ONCE per settled
     * ShadowLeg (`WON` -> y = 1.0, `LOST` -> y = 0.0; `PUSH` and `VOID` are skipped by caller).
     *
     * Formulas:
     * err = y - p_cal
     * beta  += lr * (err - lambda * beta)
     * alpha += lr * (err * logit(p_raw) - lambda * (alpha - 1.0))
     */
    fun updateCalibrationOnline(
        existing: ModelCalibrationEntity?,
        calibrationKey: String,
        rawProb: Double,
        outcomeBinary: Double, // 1.0 for WON, 0.0 for LOST
        clvDelta: Double? = null,
        nowMs: Long = System.currentTimeMillis()
    ): ModelCalibrationEntity {
        val current = existing ?: ModelCalibrationEntity(
            calibrationKey = calibrationKey,
            alpha = 1.0,
            beta = 0.0,
            gradedCount = 0,
            winsCount = 0,
            brierSum = 0.0,
            clvSum = 0.0,
            clvSampleCount = 0,
            updatedAtMs = nowMs
        )

        val y = outcomeBinary.coerceIn(0.0, 1.0)
        val zRaw = logit(rawProb.coerceIn(0.01, 0.99))
        val pCal = sigmoid(current.alpha * zRaw + current.beta)
        val err = y - pCal
        val brier = (pCal - y) * (pCal - y)

        val updatedBeta = (current.beta + LEARNING_RATE * (err - L2_LAMBDA * current.beta))
            .coerceIn(-1.50, 1.50)
        val updatedAlpha = (
            current.alpha + LEARNING_RATE * (err * zRaw - L2_LAMBDA * (current.alpha - 1.0))
            ).coerceIn(0.35, 2.50)

        val newClvSum = if (clvDelta != null && !clvDelta.isNaN()) {
            current.clvSum + clvDelta
        } else {
            current.clvSum
        }
        val newClvCount = if (clvDelta != null && !clvDelta.isNaN()) {
            current.clvSampleCount + 1
        } else {
            current.clvSampleCount
        }

        return current.copy(
            alpha = updatedAlpha,
            beta = updatedBeta,
            gradedCount = current.gradedCount + 1,
            winsCount = current.winsCount + if (y >= 0.5) 1 else 0,
            brierSum = current.brierSum + brier,
            clvSum = newClvSum,
            clvSampleCount = newClvCount,
            updatedAtMs = nowMs
        )
    }

    /**
     * Computes Closing Line Value delta in probability space:
     * clvDelta = p_sharp_close - p_implied_at_bet
     */
    fun computeClvDelta(
        sharpCloseProb: Double,
        americanOddsAtBet: Int
    ): Double {
        val impliedAtBet = SharpConsensusEngine.rawImpliedProbability(americanOddsAtBet)
        return (sharpCloseProb - impliedAtBet).coerceIn(-0.35, 0.35)
    }

    /**
     * Nudges global contextual modifier weights (`weatherWeight`, `slumpWeight`, `restWeight`)
     * using a 60% binary outcome error + 40% Closing Line Value (CLV) feedback signal,
     * strictly clamped to [0.25, 1.75].
     */
    fun updateGlobalModifierWeights(
        existing: GlobalModifierWeightsEntity?,
        outcomeError: Double, // y - p_cal in [-1, +1]
        clvDelta: Double?,    // p_sharp_close - p_implied_at_bet
        hadWeatherSignal: Boolean,
        hadSlumpSignal: Boolean,
        hadRestSignal: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): GlobalModifierWeightsEntity {
        val base = existing ?: GlobalModifierWeightsEntity(updatedAtMs = nowMs)
        // Scale CLV delta (typically -0.05..+0.05) onto a comparable [-1, +1] unit signal
        val scaledClvSignal = ((clvDelta ?: 0.0) * 8.0).coerceIn(-1.0, 1.0)
        val blendedSignal = if (clvDelta != null) {
            0.60 * outcomeError + 0.40 * scaledClvSignal
        } else {
            outcomeError
        }

        fun nudgeWeight(w: Double, active: Boolean): Double {
            if (!active) return w.coerceIn(MODIFIER_WEIGHT_MIN, MODIFIER_WEIGHT_MAX)
            val decayed = w + MODIFIER_LR * (blendedSignal - 0.04 * (w - 1.0))
            return decayed.coerceIn(MODIFIER_WEIGHT_MIN, MODIFIER_WEIGHT_MAX)
        }

        return base.copy(
            weatherWeight = nudgeWeight(base.weatherWeight, hadWeatherSignal),
            slumpWeight = nudgeWeight(base.slumpWeight, hadSlumpSignal),
            restWeight = nudgeWeight(base.restWeight, hadRestSignal),
            updatesCount = base.updatesCount + 1,
            updatedAtMs = nowMs
        )
    }
}
