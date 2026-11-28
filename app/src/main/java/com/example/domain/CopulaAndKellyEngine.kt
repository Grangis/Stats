package com.example.domain

import com.example.model.ComboLeg
import com.example.model.MarketCategory
import com.example.model.MarketGroup
import com.example.model.SelectionSide
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sqrt

data class CopulaPricingResult(
    val jointProbability: Double,
    val independentProbability: Double,
    val averagePairwiseRho: Double,
    val methodLabel: String
)

data class KellyGrowthMetrics(
    val quarterKellyFraction: Double,
    val expectedLogGrowth: Double,
    val evPercent: Double
)

object CopulaAndKellyEngine {

    /**
     * Hold Fire Gate threshold: candidate parlays must exceed +2.0% EV to be recommended as
     * positive-edge action; otherwise the board enters HOLD FIRE mode.
     */
    const val HOLD_FIRE_MIN_EV_PCT: Double = 2.0

    /**
     * Maps both `MATCH_WINNER` (`h2h`) and Pick'em `SPREAD` (`point == 0.0`) to the exact same
     * canonical `MATCH_WINNER` mutex group so `ML` + `Spread 0.0` on the same game can NEVER
     * co-exist in any parlay.
     */
    fun canonicalMutexGroup(
        marketGroup: MarketGroup,
        numericLine: Double?
    ): MarketGroup {
        if (marketGroup == MarketGroup.SPREAD && numericLine != null && abs(numericLine) < 1e-6) {
            return MarketGroup.MATCH_WINNER
        }
        return marketGroup
    }

    fun canonicalMutexGroupForLeg(leg: ComboLeg): MarketGroup {
        val inferredLine = leg.numericLine ?: extractFirstNumericToken(leg.benchmarkLine)
        val rawGroup = when {
            leg.marketGroup != MarketGroup.MATCH_WINNER -> leg.marketGroup
            leg.marketCategory == MarketCategory.MARGIN_SPREAD -> MarketGroup.SPREAD
            leg.marketCategory == MarketCategory.TOTAL_OVER_UNDER -> MarketGroup.TOTAL
            leg.marketCategory == MarketCategory.PRO_PLAYER_BENCHMARK -> MarketGroup.PLAYER_PROP
            else -> MarketGroup.MATCH_WINNER
        }
        return canonicalMutexGroup(rawGroup, inferredLine)
    }

    /**
     * Verified `.0` / `.5` Bookmaker Lines Gate:
     * Spreads, Totals, Team Totals, and Player Props MUST be an exact half-unit or whole-unit
     * bookmaker number (`abs(line * 2.0 - round(line * 2.0)) < 1e-6`), rejecting synthetic
     * model decimals like `24.4` or `3.7`.
     */
    fun isVerifiedBookmakerHalfOrWholeLine(
        line: Double?,
        hasBookmakerOdds: Boolean = true
    ): Boolean {
        if (!hasBookmakerOdds || line == null || line.isNaN() || line.isInfinite()) return false
        return abs(line * 2.0 - round(line * 2.0)) < 1e-6
    }

    /**
     * Validates that a pair of legs on the SAME `eventId` neither collides in canonical mutex
     * group (including `h2h` + `Spread 0.0` Pick'em) nor backs contradictory game outcomes.
     */
    fun areSameGameLegsCompatible(legA: ComboLeg, legB: ComboLeg): Boolean {
        if (legA.eventId != legB.eventId) return true
        val groupA = canonicalMutexGroupForLeg(legA)
        val groupB = canonicalMutexGroupForLeg(legB)

        // Strict same-group mutex (except distinct player props for different players/stats)
        if (groupA == groupB) {
            if (groupA != MarketGroup.PLAYER_PROP) return false
            val sameParticipant = legA.participantName.isNotBlank() &&
                legA.participantName.equals(legB.participantName, ignoreCase = true)
            if (sameParticipant || legA.selectionLabel.equals(legB.selectionLabel, ignoreCase = true)) {
                return false
            }
        }

        // Forbid contradictory sides across ML and non-zero Spread on the same game
        val isWinOrSpreadA = groupA == MarketGroup.MATCH_WINNER || groupA == MarketGroup.SPREAD
        val isWinOrSpreadB = groupB == MarketGroup.MATCH_WINNER || groupB == MarketGroup.SPREAD
        if (isWinOrSpreadA && isWinOrSpreadB && legA.selectionSide != legB.selectionSide) {
            return false
        }

        // Forbid Team Total Over + Game Under with tight compression, or contradictory Over/Under on same total
        if (groupA == MarketGroup.TEAM_TOTAL && groupB == MarketGroup.TOTAL) {
            if (legA.selectionSide == SelectionSide.OVER && legB.selectionSide == SelectionSide.UNDER) return false
        }
        if (groupB == MarketGroup.TEAM_TOTAL && groupA == MarketGroup.TOTAL) {
            if (legB.selectionSide == SelectionSide.OVER && legA.selectionSide == SelectionSide.UNDER) return false
        }

        return true
    }

    /**
     * Domain-grounded pairwise Gaussian Copula correlation matrix for Same-Game Parlay legs:
     * - QB Pass Yds Over + WR Rec Yds Over (same team): rho = +0.48
     * - Pace Up Team Total Over + Game Total Over: rho = +0.55
     * - Player Pts Over + Game Total Over: rho = +0.34
     * - Favorite ML/Spread + Game Over: rho = +0.18
     * - Underdog Spread + Game Under: rho = +0.22
     * - Negative anti-correlations properly penalized when opposing scripts are paired.
     */
    fun estimateSameGamePairwiseRho(legA: ComboLeg, legB: ComboLeg): Double {
        if (legA.eventId != legB.eventId) return 0.0

        val gA = canonicalMutexGroupForLeg(legA)
        val gB = canonicalMutexGroupForLeg(legB)
        val labelA = legA.selectionLabel.lowercase()
        val labelB = legB.selectionLabel.lowercase()

        // 1. QB Pass Yds Over + WR/TE Rec Yds Over
        val isPassPropA = gA == MarketGroup.PLAYER_PROP && (labelA.contains("pass") || labelA.contains("qb"))
        val isPassPropB = gB == MarketGroup.PLAYER_PROP && (labelB.contains("pass") || labelB.contains("qb"))
        val isRecPropA = gA == MarketGroup.PLAYER_PROP && (labelA.contains("rec") || labelA.contains("receiving"))
        val isRecPropB = gB == MarketGroup.PLAYER_PROP && (labelB.contains("rec") || labelB.contains("receiving"))
        if ((isPassPropA && isRecPropB) || (isPassPropB && isRecPropA)) {
            return if (legA.selectionSide == legB.selectionSide) 0.48 else -0.36
        }

        // 2. Pace-Up Team Total + Game Total
        if ((gA == MarketGroup.TEAM_TOTAL && gB == MarketGroup.TOTAL) ||
            (gB == MarketGroup.TEAM_TOTAL && gA == MarketGroup.TOTAL)
        ) {
            return if (legA.selectionSide == legB.selectionSide) 0.55 else -0.45
        }

        // 3. Player Points / Scoring Prop Over + Game Total Over
        if ((gA == MarketGroup.PLAYER_PROP && gB == MarketGroup.TOTAL) ||
            (gB == MarketGroup.PLAYER_PROP && gA == MarketGroup.TOTAL)
        ) {
            val propLeg = if (gA == MarketGroup.PLAYER_PROP) legA else legB
            val totalLeg = if (gA == MarketGroup.TOTAL) legA else legB
            val propText = propLeg.selectionLabel.lowercase()
            val isScoringProp = propText.contains("pts") || propText.contains("point") ||
                propText.contains("goal") || propText.contains("td") || propText.contains("yard")
            if (isScoringProp) {
                return if (propLeg.selectionSide == totalLeg.selectionSide) 0.34 else -0.26
            }
            return if (propLeg.selectionSide == totalLeg.selectionSide) 0.20 else -0.15
        }

        // 4. Side (ML or Spread) + Game Total
        val isSideA = gA == MarketGroup.MATCH_WINNER || gA == MarketGroup.SPREAD
        val isSideB = gB == MarketGroup.MATCH_WINNER || gB == MarketGroup.SPREAD
        if ((isSideA && gB == MarketGroup.TOTAL) || (isSideB && gA == MarketGroup.TOTAL)) {
            val sideLeg = if (isSideA) legA else legB
            val totalLeg = if (gA == MarketGroup.TOTAL) legA else legB
            val line = sideLeg.numericLine ?: extractFirstNumericToken(sideLeg.benchmarkLine)
            val isUnderdogSide = when {
                line != null && line > 0.25 -> true
                line != null && line < -0.25 -> false
                else -> sideLeg.americanOdds >= 105
            }
            return when {
                !isUnderdogSide && totalLeg.selectionSide == SelectionSide.OVER -> 0.18
                isUnderdogSide && totalLeg.selectionSide == SelectionSide.UNDER -> 0.22
                !isUnderdogSide && totalLeg.selectionSide == SelectionSide.UNDER -> -0.10
                else -> -0.12
            }
        }

        // 5. Side (ML/Spread) + Player Prop
        if ((isSideA && gB == MarketGroup.PLAYER_PROP) || (isSideB && gA == MarketGroup.PLAYER_PROP)) {
            val propLeg = if (gA == MarketGroup.PLAYER_PROP) legA else legB
            return if (propLeg.selectionSide == SelectionSide.OVER) 0.24 else -0.14
        }

        // 6. Two distinct player props in the same game
        if (gA == MarketGroup.PLAYER_PROP && gB == MarketGroup.PLAYER_PROP) {
            return if (legA.selectionSide == legB.selectionSide) 0.22 else -0.12
        }

        return 0.12
    }

    /**
     * Prices arbitrary parlays where cross-game clusters are independent and any 2-leg or 3-leg
     * Same-Game Parlay cluster is priced via a Gaussian Copula (`probit` thresholds + correlated
     * multivariate normal tail probability `P(Z_1 <= z_1, ..., Z_k <= z_k)`).
     */
    fun priceParlayJointProbability(legs: List<ComboLeg>): CopulaPricingResult {
        if (legs.isEmpty()) {
            return CopulaPricingResult(0.0, 0.0, 0.0, "Empty")
        }

        val marginalProbs = legs.map { resolveLegCalibratedProb(it) }
        val independentProb = marginalProbs.fold(1.0) { acc, p -> acc * p }.coerceIn(0.0001, 0.98)

        val byEvent = legs.groupBy { it.eventId }
        val hasSgpCluster = byEvent.values.any { it.size >= 2 }
        if (!hasSgpCluster) {
            return CopulaPricingResult(
                jointProbability = independentProb,
                independentProbability = independentProb,
                averagePairwiseRho = 0.0,
                methodLabel = "Independent Cross-Event"
            )
        }

        var jointProduct = 1.0
        val rhos = mutableListOf<Double>()

        for ((_, cluster) in byEvent) {
            when (cluster.size) {
                1 -> {
                    jointProduct *= resolveLegCalibratedProb(cluster[0])
                }
                2 -> {
                    val p1 = resolveLegCalibratedProb(cluster[0])
                    val p2 = resolveLegCalibratedProb(cluster[1])
                    val rho = estimateSameGamePairwiseRho(cluster[0], cluster[1]).coerceIn(-0.85, 0.85)
                    rhos += rho
                    val z1 = probit(p1)
                    val z2 = probit(p2)
                    val copulaProb = bivariateNormalCdf(z1, z2, rho).coerceIn(0.0005, minOf(p1, p2, 0.97))
                    jointProduct *= copulaProb
                }
                else -> {
                    // 3+ leg SGP cluster via exact Cholesky Gaussian Copula quasi-deterministic sampling
                    val k = cluster.size
                    val probs = cluster.map { resolveLegCalibratedProb(it) }
                    val thresholds = probs.map { probit(it) }
                    val corr = Array(k) { DoubleArray(k) }
                    for (i in 0 until k) {
                        corr[i][i] = 1.0
                        for (j in i + 1 until k) {
                            val r = estimateSameGamePairwiseRho(cluster[i], cluster[j]).coerceIn(-0.80, 0.80)
                            corr[i][j] = r
                            corr[j][i] = r
                            rhos += r
                        }
                    }
                    val chol = choleskyPositiveSemiDefinite(corr)
                    val seed = cluster.fold(17L) { acc, leg -> acc * 31L + leg.legId.hashCode() }
                    val copulaProb = multivariateNormalCdfMonteCarlo(
                        thresholds = thresholds,
                        choleskyLower = chol,
                        samples = 6_000,
                        seed = seed
                    ).coerceIn(0.0002, probs.minOrNull() ?: 0.95)
                    jointProduct *= copulaProb
                }
            }
        }

        val avgRho = if (rhos.isNotEmpty()) rhos.average() else 0.0
        return CopulaPricingResult(
            jointProbability = jointProduct.coerceIn(0.0001, 0.98),
            independentProbability = independentProb,
            averagePairwiseRho = avgRho,
            methodLabel = "Gaussian Copula (avg ρ=${String.format(java.util.Locale.US, "%+.2f", avgRho)})"
        )
    }

    /**
     * Quarter-Kelly Expected Log-Bankroll Growth (`G`):
     * b = combinedDecimalOdds - 1.0
     * f = max(0.0, 0.25 * ((p_joint * b - (1.0 - p_joint)) / b))
     * G = p_joint * ln(1.0 + f * b) + (1.0 - p_joint) * ln(1.0 - f)
     */
    fun computeQuarterKellyLogGrowth(
        jointProbability: Double,
        combinedDecimalOdds: Double
    ): KellyGrowthMetrics {
        val p = jointProbability.coerceIn(0.0001, 0.99)
        val dec = combinedDecimalOdds.coerceAtLeast(1.02)
        val b = (dec - 1.0).coerceAtLeast(0.02)
        val fullKelly = (p * b - (1.0 - p)) / b
        val quarterKelly = max(0.0, 0.25 * fullKelly).coerceAtMost(0.25)
        val evPct = ((p * dec) - 1.0) * 100.0
        val logGrowth = if (quarterKelly <= 1e-9) {
            0.0
        } else {
            p * ln(1.0 + quarterKelly * b) + (1.0 - p) * ln((1.0 - quarterKelly).coerceAtLeast(1e-6))
        }
        return KellyGrowthMetrics(
            quarterKellyFraction = quarterKelly,
            expectedLogGrowth = logGrowth,
            evPercent = evPct
        )
    }

    fun shouldHoldFireBoard(candidateEvPercents: List<Double>): Boolean {
        if (candidateEvPercents.isEmpty()) return true
        return candidateEvPercents.none { it > HOLD_FIRE_MIN_EV_PCT }
    }

    /**
     * Acklam high-precision rational approximation for the inverse standard normal CDF (`probit`),
     * accurate to < 1.15e-9 across (0, 1).
     */
    fun probit(pInput: Double): Double {
        val p = pInput.coerceIn(1e-7, 1.0 - 1e-7)
        val a1 = -39.69683028665376
        val a2 = 220.9460984245205
        val a3 = -275.9285104469687
        val a4 = 138.3577518672690
        val a5 = -30.66479806614716
        val a6 = 2.506628277459239

        val b1 = -54.47609879822406
        val b2 = 161.5858368580409
        val b3 = -155.6989798598866
        val b4 = 66.80131188771972
        val b5 = -13.28068155288572

        val c1 = -0.007784894002430293
        val c2 = -0.3223964580411365
        val c3 = -2.400758277161838
        val c4 = -2.549732539343734
        val c5 = 4.374664141464968
        val c6 = 2.938163982698783

        val d1 = 0.007784695709041462
        val d2 = 0.3224671290700398
        val d3 = 2.445134137142996
        val d4 = 3.754408661907416

        val pLow = 0.02425
        val pHigh = 1.0 - pLow

        return when {
            p < pLow -> {
                val q = sqrt(-2.0 * ln(p))
                (((((c1 * q + c2) * q + c3) * q + c4) * q + c5) * q + c6) /
                    ((((d1 * q + d2) * q + d3) * q + d4) * q + 1.0)
            }
            p <= pHigh -> {
                val q = p - 0.5
                val r = q * q
                (((((a1 * r + a2) * r + a3) * r + a4) * r + a5) * r + a6) * q /
                    (((((b1 * r + b2) * r + b3) * r + b4) * r + b5) * r + 1.0)
            }
            else -> {
                val q = sqrt(-2.0 * ln(1.0 - p))
                val num = (((((c1 * q + c2) * q + c3) * q + c4) * q + c5) * q + c6)
                val den = ((((d1 * q + d2) * q + d3) * q + d4) * q + 1.0)
                -(num / den)
            }
        }
    }

    fun standardNormalCdf(x: Double): Double {
        if (x > 8.0) return 1.0
        if (x < -8.0) return 0.0
        val sign = if (x < 0.0) -1.0 else 1.0
        val z = abs(x) / sqrt(2.0)
        val t = 1.0 / (1.0 + 0.3275911 * z)
        val erf = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-z * z)
        return (0.5 * (1.0 + sign * erf)).coerceIn(0.0, 1.0)
    }

    /**
     * Exact 12-point Gauss-Legendre integration of Drezner-Wesolowsky's identity for the
     * bivariate standard normal cumulative distribution function `Phi_2(h, k; rho)`.
     */
    fun bivariateNormalCdf(h: Double, k: Double, rhoInput: Double): Double {
        val rho = rhoInput.coerceIn(-0.999, 0.999)
        if (abs(rho) < 1e-8) {
            return standardNormalCdf(h) * standardNormalCdf(k)
        }

        // 12-point Gauss-Legendre nodes and weights on [-1, 1] mapped to [0, rho]
        val nodes = doubleArrayOf(
            -0.9815606342467192, -0.9041172563704749, -0.7699026741943047,
            -0.5873179542866175, -0.3678314989981802, -0.1252334085114689,
            0.1252334085114689, 0.3678314989981802, 0.5873179542866175,
            0.7699026741943047, 0.9041172563704749, 0.9815606342467192
        )
        val weights = doubleArrayOf(
            0.0471753363865118, 0.1069393259953184, 0.1600783285433462,
            0.2031674267230659, 0.2334925365383548, 0.2491470458134028,
            0.2491470458134028, 0.2334925365383548, 0.2031674267230659,
            0.1600783285433462, 0.1069393259953184, 0.0471753363865118
        )

        val hk = h * k
        val h2k2 = h * h + k * k
        var integral = 0.0
        val halfRho = 0.5 * rho
        for (i in nodes.indices) {
            val r = halfRho * (nodes[i] + 1.0)
            val oneMinusR2 = (1.0 - r * r).coerceAtLeast(1e-8)
            val exponent = -(h2k2 - 2.0 * r * hk) / (2.0 * oneMinusR2)
            integral += weights[i] * exp(exponent) / sqrt(oneMinusR2)
        }
        integral *= halfRho / (2.0 * Math.PI)

        val base = standardNormalCdf(h) * standardNormalCdf(k)
        return (base + integral).coerceIn(0.0, 1.0)
    }

    private fun choleskyPositiveSemiDefinite(matrix: Array<DoubleArray>): Array<DoubleArray> {
        val n = matrix.size
        // Regularize slightly if 3+ pairwise heuristic correlations induce near-boundary eigenvalues
        var jitter = 0.0
        repeat(6) {
            val lower = Array(n) { DoubleArray(n) }
            var ok = true
            for (i in 0 until n) {
                for (j in 0..i) {
                    var sum = if (i == j) matrix[i][j] + jitter else matrix[i][j]
                    for (p in 0 until j) {
                        sum -= lower[i][p] * lower[j][p]
                    }
                    if (i == j) {
                        if (sum <= 1e-7) {
                            ok = false
                            break
                        }
                        lower[i][j] = sqrt(sum)
                    } else {
                        lower[i][j] = sum / lower[j][j]
                    }
                }
                if (!ok) break
            }
            if (ok) {
                // Re-normalize rows to unit variance so marginal distributions stay N(0, 1)
                for (i in 0 until n) {
                    var rowSq = 0.0
                    for (j in 0..i) rowSq += lower[i][j] * lower[i][j]
                    val norm = sqrt(rowSq.coerceAtLeast(1e-8))
                    for (j in 0..i) lower[i][j] /= norm
                }
                return lower
            }
            jitter = if (jitter == 0.0) 0.05 else jitter * 2.0
        }
        return Array(n) { i -> DoubleArray(n) { j -> if (i == j) 1.0 else 0.0 } }
    }

    private fun multivariateNormalCdfMonteCarlo(
        thresholds: List<Double>,
        choleskyLower: Array<DoubleArray>,
        samples: Int,
        seed: Long
    ): Double {
        val k = thresholds.size
        val rng = Random(seed)
        val zIndep = DoubleArray(k)
        var hits = 0
        val halfSamples = (samples / 2).coerceAtLeast(500)

        // Antithetic variates (+Z and -Z) cut simulation variance dramatically
        for (s in 0 until halfSamples) {
            for (i in 0 until k) {
                zIndep[i] = rng.nextGaussian()
            }
            var hitPos = true
            var hitNeg = true
            for (i in 0 until k) {
                var corrVal = 0.0
                for (j in 0..i) {
                    corrVal += choleskyLower[i][j] * zIndep[j]
                }
                if (corrVal > thresholds[i]) hitPos = false
                if (-corrVal > thresholds[i]) hitNeg = false
                if (!hitPos && !hitNeg) break
            }
            if (hitPos) hits++
            if (hitNeg) hits++
        }
        return hits.toDouble() / (halfSamples * 2).toDouble()
    }

    private fun resolveLegCalibratedProb(leg: ComboLeg): Double {
        val fromCalibrated = leg.calibratedProb
        return if (fromCalibrated in 0.02..0.98 && abs(fromCalibrated - 0.5) > 1e-6) {
            fromCalibrated
        } else {
            (leg.estimatedLegHitPct / 100.0).coerceIn(0.02, 0.98)
        }
    }

    fun extractFirstNumericToken(text: String): Double? {
        val match = Regex("""[+-]?\d+(?:\.\d+)?""").find(text) ?: return null
        return match.value.toDoubleOrNull()
    }
}
