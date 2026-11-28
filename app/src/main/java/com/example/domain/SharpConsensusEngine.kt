package com.example.domain

import com.example.model.BookmakerMarketPrice
import com.example.model.MarketGroup
import com.example.model.MultiBookEventQuotes
import com.example.model.RecommendedComboCard
import com.example.model.SelectionSide
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt

data class SharpMarketEvaluation(
    val sharpProb: Double,
    val fanduelOdds: Int?,
    val fanduelLine: Double?,
    val bestRetailBookKey: String?,
    val bestRetailBookTitle: String?,
    val bestRetailOdds: Int?,
    val bestRetailLine: Double?,
    val bestLineBadge: String?,
    val hasSteamLag: Boolean,
    val steamLagDeltaPct: Double,
    val opposingBestBookTitle: String?,
    val opposingBestOdds: Int?,
    val perBookDecimalOdds: Map<String, Double>
)

object SharpConsensusEngine {

    /**
     * Exact 10-book single-quota-unit list on The Odds API v4 (`ceil(10 / 10) = 1` credit per market when `regions` is omitted).
     */
    const val TEN_BOOKMAKERS_CSV: String =
        "fanduel,draftkings,betmgm,betrivers,ballybet,espnbet,hardrockbet,pinnacle,lowvig,kalshi"

    val SHARPNESS_WEIGHTS: Map<String, Double> = mapOf(
        "pinnacle" to 3.2,
        "kalshi" to 2.8,
        "lowvig" to 2.6,
        "fanduel" to 1.2,
        "draftkings" to 1.2,
        "betmgm" to 0.7,
        "espnbet" to 0.5,
        "betrivers" to 0.5,
        "ballybet" to 0.4,
        "hardrockbet" to 0.4
    )

    val COLORADO_LEGAL_BOOKS: List<String> = listOf(
        "fanduel",
        "draftkings",
        "betmgm",
        "betrivers",
        "ballybet",
        "espnbet",
        "hardrockbet"
    )

    val BOOK_DISPLAY_NAMES: Map<String, String> = mapOf(
        "fanduel" to "FanDuel",
        "draftkings" to "DraftKings",
        "betmgm" to "BetMGM",
        "betrivers" to "BetRivers",
        "ballybet" to "Bally Bet",
        "espnbet" to "ESPN BET",
        "hardrockbet" to "Hard Rock Bet",
        "pinnacle" to "Pinnacle",
        "lowvig" to "LowVig",
        "kalshi" to "Kalshi"
    )

    const val STEAM_LAG_THRESHOLD: Double = 0.035 // 3.5% edge over soft retail raw implied prob
    const val LIVE_ODDS_FRESHNESS_MAX_AGE_MS: Long = 90_000L // 90 seconds for GameState.IN

    fun displayBookName(key: String): String =
        BOOK_DISPLAY_NAMES[key.lowercase()] ?: key.replaceFirstChar { it.uppercase() }

    /**
     * Kickoff-proximity cache TTL enforcement:
     * - Commence > 6h away -> 45 minutes
     * - Commence 1h..6h away -> 15 minutes
     * - Commence <= 60m away -> 5 minutes
     * - Live in-progress -> 90 seconds
     */
    fun computeKickoffProximityTtlMs(
        earliestCommenceMs: Long?,
        hasInProgressEvent: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        if (hasInProgressEvent) return LIVE_ODDS_FRESHNESS_MAX_AGE_MS
        val commence = earliestCommenceMs ?: return 15L * 60_000L
        val deltaMs = commence - nowMs
        return when {
            deltaMs > 6L * 3_600_000L -> 45L * 60_000L
            deltaMs > 1L * 3_600_000L -> 15L * 60_000L
            else -> 5L * 60_000L
        }
    }

    fun rawImpliedProbability(americanOdds: Int): Double {
        return if (americanOdds >= 100) {
            100.0 / (americanOdds + 100.0)
        } else {
            val absVal = abs(americanOdds).coerceAtLeast(100).toDouble()
            absVal / (absVal + 100.0)
        }
    }

    /**
     * Power de-vigging solves for exponent k >= 1 such that (q1^k + q2^k) = 1.0,
     * properly accounting for favorite-longshot bias. Falls back cleanly to multiplicative
     * normalization if odds are degenerate or lack vig.
     */
    fun deVigTwoWayPower(oddsSideA: Int, oddsSideB: Int): Pair<Double, Double> {
        val qA = rawImpliedProbability(oddsSideA).coerceIn(0.005, 0.995)
        val qB = rawImpliedProbability(oddsSideB).coerceIn(0.005, 0.995)
        val sum = qA + qB
        if (sum <= 1.000001) {
            val pA = (qA / sum).coerceIn(0.01, 0.99)
            return pA to (1.0 - pA)
        }

        var lo = 1.0
        var hi = 8.0
        repeat(36) {
            val mid = 0.5 * (lo + hi)
            val f = qA.pow(mid) + qB.pow(mid)
            if (f > 1.0) {
                lo = mid
            } else {
                hi = mid
            }
        }
        val k = 0.5 * (lo + hi)
        val pAPower = qA.pow(k)
        val pBPower = qB.pow(k)
        val norm = (pAPower + pBPower).takeIf { it > 1e-9 } ?: sum
        val fairA = (pAPower / norm).coerceIn(0.01, 0.99)
        return fairA to (1.0 - fairA)
    }

    /**
     * Evaluates a specific 2-way market (Moneyline, Spread, or Total) across all available
     * sharp + legal Colorado retail books on an event.
     * For Spread/Total when book lines differ by 0.5–1.5 pts from the reference line, applies
     * a smooth half-point log-odds translation (~3.2% per half-point on basketball/football,
     * ~4.5% on NHL/MLB/Tennis) so Pinnacle/LowVig/Kalshi consensus aligns accurately to the target number.
     */
    fun evaluateMarketSide(
        quotes: MultiBookEventQuotes?,
        marketGroup: MarketGroup,
        selectionSide: SelectionSide,
        referenceLine: Double?,
        isLowScoringSport: Boolean = false
    ): SharpMarketEvaluation? {
        val books = quotes?.books?.takeIf { it.isNotEmpty() } ?: return null
        val probPerPoint = if (isLowScoringSport) 0.085 else 0.062

        var weightedProbSum = 0.0
        var totalSharpWeight = 0.0

        val retailCandidates = mutableListOf<Triple<String, Double?, Int>>()
        val opposingCandidates = mutableListOf<Pair<String, Int>>()
        val perBookDecimals = LinkedHashMap<String, Double>()

        for ((rawKey, book) in books) {
            val key = rawKey.lowercase()
            val weight = SHARPNESS_WEIGHTS[key] ?: 0.4

            when (marketGroup) {
                MarketGroup.MATCH_WINNER -> {
                    val hOdds = book.homeMoneylineOdds
                    val aOdds = book.awayMoneylineOdds
                    if (hOdds != null && aOdds != null) {
                        val (fairHome, fairAway) = deVigTwoWayPower(hOdds, aOdds)
                        val sideFair = if (selectionSide == SelectionSide.HOME) fairHome else fairAway
                        weightedProbSum += weight * sideFair
                        totalSharpWeight += weight

                        val sideOdds = if (selectionSide == SelectionSide.HOME) hOdds else aOdds
                        val oppOdds = if (selectionSide == SelectionSide.HOME) aOdds else hOdds
                        if (key in COLORADO_LEGAL_BOOKS) {
                            retailCandidates += Triple(key, null, sideOdds)
                            perBookDecimals[key] = RecommendedComboCard.americanToDecimalOdds(sideOdds)
                            opposingCandidates += key to oppOdds
                        } else if (opposingCandidates.isEmpty()) {
                            opposingCandidates += key to oppOdds
                        }
                    }
                }

                MarketGroup.SPREAD -> {
                    val hLine = book.homeSpreadPoint
                    val hOdds = book.homeSpreadOdds
                    val aOdds = book.awaySpreadOdds
                    if (hLine != null && hOdds != null && aOdds != null) {
                        val bookSideLine = if (selectionSide == SelectionSide.HOME) {
                            hLine
                        } else {
                            book.awaySpreadPoint ?: -hLine
                        }
                        val (fairHome, fairAway) = deVigTwoWayPower(hOdds, aOdds)
                        val rawFair = if (selectionSide == SelectionSide.HOME) fairHome else fairAway
                        val targetLine = referenceLine ?: bookSideLine
                        // Higher spread number (e.g., +4.5 vs +3.5, or -2.5 vs -3.5) has higher cover prob
                        val lineDiff = (targetLine - bookSideLine).coerceIn(-3.0, 3.0)
                        val adjustedFair = (rawFair + lineDiff * probPerPoint).coerceIn(0.03, 0.97)
                        weightedProbSum += weight * adjustedFair
                        totalSharpWeight += weight

                        val sideOdds = if (selectionSide == SelectionSide.HOME) hOdds else aOdds
                        val oppOdds = if (selectionSide == SelectionSide.HOME) aOdds else hOdds
                        if (key in COLORADO_LEGAL_BOOKS) {
                            retailCandidates += Triple(key, bookSideLine, sideOdds)
                            if (abs(bookSideLine - targetLine) <= 0.51) {
                                perBookDecimals[key] = RecommendedComboCard.americanToDecimalOdds(sideOdds)
                            }
                            opposingCandidates += key to oppOdds
                        }
                    }
                }

                MarketGroup.TOTAL, MarketGroup.TEAM_TOTAL, MarketGroup.PLAYER_PROP -> {
                    val tLine = book.totalPoint
                    val oOdds = book.overOdds
                    val uOdds = book.underOdds
                    if (tLine != null && oOdds != null && uOdds != null) {
                        val (fairOver, fairUnder) = deVigTwoWayPower(oOdds, uOdds)
                        val rawFair = if (selectionSide == SelectionSide.OVER) fairOver else fairUnder
                        val targetLine = referenceLine ?: tLine
                        // For OVER: lower total line means higher hit prob; for UNDER: higher total line means higher hit prob
                        val favorablePts = if (selectionSide == SelectionSide.OVER) {
                            (tLine - targetLine)
                        } else {
                            (targetLine - tLine)
                        }.coerceIn(-3.0, 3.0)
                        val adjustedFair = (rawFair + favorablePts * probPerPoint).coerceIn(0.03, 0.97)
                        weightedProbSum += weight * adjustedFair
                        totalSharpWeight += weight

                        val sideOdds = if (selectionSide == SelectionSide.OVER) oOdds else uOdds
                        val oppOdds = if (selectionSide == SelectionSide.OVER) uOdds else oOdds
                        if (key in COLORADO_LEGAL_BOOKS) {
                            retailCandidates += Triple(key, tLine, sideOdds)
                            if (abs(tLine - targetLine) <= 0.51) {
                                perBookDecimals[key] = RecommendedComboCard.americanToDecimalOdds(sideOdds)
                            }
                            opposingCandidates += key to oppOdds
                        }
                    }
                }
            }
        }

        if (totalSharpWeight <= 0.0) return null
        val pSharp = (weightedProbSum / totalSharpWeight).coerceIn(0.02, 0.98)

        val fdEntry = retailCandidates.firstOrNull { it.first == "fanduel" }
        val fdLine = fdEntry?.second ?: referenceLine
        val fdOdds = fdEntry?.third

        // Scan legal Colorado books for best price / number improvement
        val bestRetail = retailCandidates.maxByOrNull { (_, line, odds) ->
            val dec = RecommendedComboCard.americanToDecimalOdds(odds)
            val lineAdvantagePts = when {
                line == null || fdLine == null -> 0.0
                marketGroup == MarketGroup.SPREAD -> line - fdLine
                selectionSide == SelectionSide.OVER -> fdLine - line
                selectionSide == SelectionSide.UNDER -> line - fdLine
                else -> 0.0
            }
            // Combine decimal payout value + point value in EV space
            pSharp * dec + lineAdvantagePts * 0.09
        }

        val bestKey = bestRetail?.first
        val bestLine = bestRetail?.second
        val bestOdds = bestRetail?.third
        val bestTitle = bestKey?.let { displayBookName(it) }

        val bestLineBadge = if (bestKey != null && bestOdds != null && bestKey != "fanduel") {
            val lineGainPts = when {
                bestLine == null || fdLine == null -> 0.0
                marketGroup == MarketGroup.SPREAD -> bestLine - fdLine
                selectionSide == SelectionSide.OVER -> fdLine - bestLine
                selectionSide == SelectionSide.UNDER -> bestLine - fdLine
                else -> 0.0
            }
            val fdDec = fdOdds?.let { RecommendedComboCard.americanToDecimalOdds(it) }
            val bestDec = RecommendedComboCard.americanToDecimalOdds(bestOdds)
            val netPayoutGainRatio = if (fdDec != null && fdDec > 1.01) {
                ((bestDec - 1.0) - (fdDec - 1.0)) / (fdDec - 1.0)
            } else {
                0.0
            }
            if (lineGainPts >= 0.5 - 1e-6) {
                val formattedLine = formatLineForBadge(marketGroup, selectionSide, bestLine)
                "BEST LINE: $bestTitle ($formattedLine ${RecommendedComboCard.formatAmericanOdds(bestOdds)})"
            } else if (netPayoutGainRatio >= 0.12) {
                "BEST LINE: $bestTitle (${RecommendedComboCard.formatAmericanOdds(bestOdds)})"
            } else {
                null
            }
        } else {
            null
        }

        // Steam Lag Detector: p_sharp beats a soft retail book's raw implied probability by >= 3.5%
        var maxSteamLag = 0.0
        for ((key, line, odds) in retailCandidates) {
            val sameLine = line == null || fdLine == null || abs(line - (referenceLine ?: fdLine)) <= 1e-5
            if (sameLine && key in COLORADO_LEGAL_BOOKS) {
                val softImplied = rawImpliedProbability(odds)
                val lag = pSharp - softImplied
                if (lag > maxSteamLag) {
                    maxSteamLag = lag
                }
            }
        }
        val hasSteamLag = maxSteamLag >= STEAM_LAG_THRESHOLD

        val bestOpposing = opposingCandidates.maxByOrNull { (_, odds) ->
            RecommendedComboCard.americanToDecimalOdds(odds)
        }

        return SharpMarketEvaluation(
            sharpProb = pSharp,
            fanduelOdds = fdOdds,
            fanduelLine = fdLine,
            bestRetailBookKey = bestKey,
            bestRetailBookTitle = bestTitle,
            bestRetailOdds = bestOdds,
            bestRetailLine = bestLine,
            bestLineBadge = bestLineBadge,
            hasSteamLag = hasSteamLag,
            steamLagDeltaPct = ((maxSteamLag * 100.0) * 10.0).roundToInt() / 10.0,
            opposingBestBookTitle = bestOpposing?.first?.let { displayBookName(it) },
            opposingBestOdds = bestOpposing?.second,
            perBookDecimalOdds = perBookDecimals
        )
    }

    /**
     * Scans Colorado legal books across all legs of a parlay: if an alternate Colorado book
     * prices every leg and yields >= +12% higher combined parlay net payout than FanDuel,
     * returns `BEST LINE: {BookName} ({AmericanOdds})`.
     */
    fun detectBestParlayBookBanner(
        perLegBookDecimals: List<Map<String, Double>>,
        fanduelCombinedMultiplier: Double
    ): String? {
        if (perLegBookDecimals.isEmpty() || fanduelCombinedMultiplier <= 1.05) return null
        val fdNet = fanduelCombinedMultiplier - 1.0
        var bestBook: String? = null
        var bestMultiplier = fanduelCombinedMultiplier

        for (bookKey in COLORADO_LEGAL_BOOKS) {
            if (bookKey == "fanduel") continue
            var prod = 1.0
            var coversAllLegs = true
            for (legMap in perLegBookDecimals) {
                val dec = legMap[bookKey]
                if (dec == null || dec <= 1.0) {
                    coversAllLegs = false
                    break
                }
                prod *= dec
            }
            if (coversAllLegs) {
                val altNet = prod - 1.0
                if (altNet >= fdNet * 1.12 && prod > bestMultiplier) {
                    bestMultiplier = prod
                    bestBook = bookKey
                }
            }
        }

        return bestBook?.let { key ->
            val american = RecommendedComboCard.decimalToAmericanOdds(bestMultiplier)
            "BEST LINE: ${displayBookName(key)} ($american)"
        }
    }

    private fun formatLineForBadge(
        marketGroup: MarketGroup,
        selectionSide: SelectionSide,
        line: Double?
    ): String {
        if (line == null) return ""
        val clean = if (abs(line - line.roundToInt()) < 1e-6) {
            line.roundToInt().toString()
        } else {
            String.format(java.util.Locale.US, "%.1f", line)
        }
        return when (marketGroup) {
            MarketGroup.SPREAD -> if (line > 0) "+$clean" else clean
            MarketGroup.TOTAL, MarketGroup.TEAM_TOTAL, MarketGroup.PLAYER_PROP -> {
                val prefix = if (selectionSide == SelectionSide.OVER) "O" else "U"
                "$prefix $clean"
            }
            MarketGroup.MATCH_WINNER -> ""
        }
    }

    fun estimateCreditsCost(marketCsv: String, bookmakersCsv: String = TEN_BOOKMAKERS_CSV): Int {
        val marketCount = marketCsv.split(',').count { it.isNotBlank() }.coerceAtLeast(1)
        val bookCount = bookmakersCsv.split(',').count { it.isNotBlank() }.coerceAtLeast(1)
        val regionEquiv = ceil(bookCount / 10.0).toInt().coerceAtLeast(1)
        return marketCount * regionEquiv
    }
}
