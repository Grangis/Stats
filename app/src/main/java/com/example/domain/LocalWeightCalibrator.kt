package com.example.domain

import com.example.data.local.ModelWeightsEntity
import com.example.data.local.NormalizedFeatureVector
import com.example.data.local.PredictionSnapshotEntity
import com.example.util.LenientJson
import kotlin.math.abs
import kotlin.math.sign

object LocalWeightCalibrator {

    const val COLD_START_MIN_GAMES = 15
    private const val LEARNING_RATE = 0.008f
    private const val L2_RIDGE_LAMBDA = 0.02f
    private const val MIN_WEIGHT = 0.40f
    private const val MAX_WEIGHT = 1.85f
    private const val MAX_ABS_BIAS = 3.5f

    fun defaultWeights(sport: String): ModelWeightsEntity {
        return ModelWeightsEntity(sport = sport)
    }

    /**
     * Applies empirical probability shrinkage across the 52-56%, 56-60%, and 60%+ calibration buckets
     * once sufficient graded observations exist, preventing overconfident raw Monte Carlo probabilities.
     */
    fun calibrateHitProbability(
        rawProbPct: Double,
        weights: ModelWeightsEntity?
    ): Double {
        if (weights == null || weights.gradedCount < COLD_START_MIN_GAMES) {
            return rawProbPct.coerceIn(50.5, 67.5)
        }
        val (bucketCount, bucketHits) = when {
            rawProbPct >= 60.0 -> weights.bucket60Count to weights.bucket60Hits
            rawProbPct >= 56.0 -> weights.bucket56Count to weights.bucket56Hits
            else -> weights.bucket52Count to weights.bucket52Hits
        }
        if (bucketCount < 6) {
            return rawProbPct.coerceIn(50.5, 67.5)
        }
        val empiricalPct = (bucketHits.toDouble() / bucketCount.toDouble()) * 100.0
        val blendWeight = (bucketCount.coerceAtMost(30) / 60.0) // Up to 50% empirical shrinkage
        val calibrated = rawProbPct * (1.0 - blendWeight) + empiricalPct * blendWeight
        return calibrated.coerceIn(51.0, 67.0)
    }

    /**
     * Updates rolling MAE, Brier score, signed CLV, win/loss counters, empirical calibration buckets,
     * and—once gradedCount >= 15—applies Huber-loss gradient descent + L2 Ridge regularization.
     */
    fun updateWeightsFromGradedSnapshot(
        current: ModelWeightsEntity,
        graded: PredictionSnapshotEntity
    ): ModelWeightsEntity {
        val actualHome = graded.actualHomePts ?: return current
        val actualAway = graded.actualAwayPts ?: return current

        val actualMargin = (actualHome - actualAway).toFloat() // Home - Away
        val actualTotal = (actualHome + actualAway).toFloat()
        val predHomeMargin = -graded.syntheticSpread
        val spreadError = actualMargin - predHomeMargin
        val totalError = actualTotal - graded.syntheticTotal

        val absSpreadErr = abs(spreadError)
        val marketPredHomeMargin = -(graded.marketSpreadAtLock ?: graded.syntheticSpread)
        val absMarketErr = abs(actualMargin - marketPredHomeMargin)

        val newCount = current.gradedCount + 1
        val emaAlpha = if (newCount <= 10) (1f / newCount) else 0.08f

        val nextSpreadMae = if (current.gradedCount == 0) {
            absSpreadErr
        } else {
            current.rollingSpreadMae * (1f - emaAlpha) + absSpreadErr * emaAlpha
        }
        val nextMarketMae = if (current.gradedCount == 0) {
            absMarketErr
        } else {
            current.rollingMarketSpreadMae * (1f - emaAlpha) + absMarketErr * emaAlpha
        }

        val brier = graded.brierScore ?: current.rollingBrierScore
        val nextBrier = if (current.gradedCount == 0) {
            brier
        } else {
            current.rollingBrierScore * (1f - emaAlpha) + brier * emaAlpha
        }

        val clvSample = graded.clvSpreadDelta ?: current.rollingClvPts
        val nextClvPts = if (current.gradedCount == 0) {
            clvSample
        } else {
            current.rollingClvPts * (1f - emaAlpha) + clvSample * emaAlpha
        }

        val modelLeanedHomeCover = graded.simHomeCoverProb >= 0.5f
        val spreadPickWon = when (graded.spreadOutcome) {
            "HOME_COVER" -> modelLeanedHomeCover
            "AWAY_COVER" -> !modelLeanedHomeCover
            else -> null
        }
        val modelLeanedOver = graded.simOverProb >= 0.5f
        val totalPickWon = when (graded.totalOutcome) {
            "OVER" -> modelLeanedOver
            "UNDER" -> !modelLeanedOver
            else -> null
        }

        val nextSpreadWins = current.spreadWins + (if (spreadPickWon == true) 1 else 0)
        val nextSpreadLosses = current.spreadLosses + (if (spreadPickWon == false) 1 else 0)
        val nextTotalWins = current.totalWins + (if (totalPickWon == true) 1 else 0)
        val nextTotalLosses = current.totalLosses + (if (totalPickWon == false) 1 else 0)

        val bestSpreadProbPct = maxOf(graded.simHomeCoverProb, 1f - graded.simHomeCoverProb) * 100f
        var b52C = current.bucket52Count
        var b52H = current.bucket52Hits
        var b56C = current.bucket56Count
        var b56H = current.bucket56Hits
        var b60C = current.bucket60Count
        var b60H = current.bucket60Hits
        if (spreadPickWon != null && bestSpreadProbPct >= 52f) {
            when {
                bestSpreadProbPct >= 60f -> {
                    b60C++
                    if (spreadPickWon) b60H++
                }
                bestSpreadProbPct >= 56f -> {
                    b56C++
                    if (spreadPickWon) b56H++
                }
                else -> {
                    b52C++
                    if (spreadPickWon) b52H++
                }
            }
        }

        if (newCount < COLD_START_MIN_GAMES) {
            return current.copy(
                gradedCount = newCount,
                spreadWins = nextSpreadWins,
                spreadLosses = nextSpreadLosses,
                totalWins = nextTotalWins,
                totalLosses = nextTotalLosses,
                rollingSpreadMae = nextSpreadMae,
                rollingMarketSpreadMae = nextMarketMae,
                rollingBrierScore = nextBrier,
                rollingClvPts = nextClvPts,
                bucket52Count = b52C,
                bucket52Hits = b52H,
                bucket56Count = b56C,
                bucket56Hits = b56H,
                bucket60Count = b60C,
                bucket60Hits = b60H,
                updatedAtMs = System.currentTimeMillis()
            )
        }

        val features = try {
            LenientJson.decodeFromString<NormalizedFeatureVector>(graded.featureVectorJson)
        } catch (_: Exception) {
            NormalizedFeatureVector()
        }

        val huberDelta = if (graded.sport == "NBA") 12.0f else 10.0f
        val marginGrad = huberGradient(spreadError, huberDelta)
        val totalGrad = huberGradient(totalError, huberDelta * 1.25f)

        fun stepWeight(w: Float, featureVal: Float, errGrad: Float): Float {
            val l2Pull = L2_RIDGE_LAMBDA * (w - 1.0f)
            val updated = w + LEARNING_RATE * (errGrad * featureVal.coerceIn(-2.5f, 2.5f) - l2Pull)
            return updated.coerceIn(MIN_WEIGHT, MAX_WEIGHT)
        }

        val nextWEwma = stepWeight(current.wEwmaRecent, features.ewmaRecentDiff, marginGrad)
        val nextWSeason = stepWeight(current.wSeasonEff, features.seasonAdjEffDiff, marginGrad)
        val nextWHomeAlt = stepWeight(current.wHomeAltitude, features.homeAltitudeEdge, marginGrad)
        val nextWRest = stepWeight(current.wRestFatigue, features.restDensityDiff, marginGrad)
        val nextWInj = stepWeight(current.wInjury, features.injuryImpactDiff, marginGrad)
        val nextWWeather = stepWeight(current.wWeather, features.weatherCompression, totalGrad)

        val nextBiasHome = (current.biasHomePts + LEARNING_RATE * 0.5f * marginGrad)
            .coerceIn(-MAX_ABS_BIAS, MAX_ABS_BIAS)
        val nextBiasTotal = (current.biasTotalPts + LEARNING_RATE * 0.5f * totalGrad)
            .coerceIn(-MAX_ABS_BIAS, MAX_ABS_BIAS)

        val baseExpectedMad = if (graded.sport == "NBA") 10.8f else 9.2f
        val observedRatio = (absSpreadErr / baseExpectedMad).coerceIn(0.65f, 1.50f)
        val nextSigmaScale = (current.sigmaScale * 0.92f + observedRatio * 0.08f)
            .coerceIn(0.75f, 1.35f)

        return current.copy(
            wEwmaRecent = nextWEwma,
            wSeasonEff = nextWSeason,
            wHomeAltitude = nextWHomeAlt,
            wRestFatigue = nextWRest,
            wInjury = nextWInj,
            wWeather = nextWWeather,
            biasHomePts = nextBiasHome,
            biasTotalPts = nextBiasTotal,
            sigmaScale = nextSigmaScale,
            gradedCount = newCount,
            spreadWins = nextSpreadWins,
            spreadLosses = nextSpreadLosses,
            totalWins = nextTotalWins,
            totalLosses = nextTotalLosses,
            rollingSpreadMae = nextSpreadMae,
            rollingMarketSpreadMae = nextMarketMae,
            rollingBrierScore = nextBrier,
            rollingClvPts = nextClvPts,
            bucket52Count = b52C,
            bucket52Hits = b52H,
            bucket56Count = b56C,
            bucket56Hits = b56H,
            bucket60Count = b60C,
            bucket60Hits = b60H,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    private fun huberGradient(error: Float, delta: Float): Float {
        return if (abs(error) <= delta) {
            error / delta
        } else {
            sign(error)
        }
    }
}
