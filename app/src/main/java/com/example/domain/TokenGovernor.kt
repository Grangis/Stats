package com.example.domain

import com.example.data.local.TokenLedgerEntity
import com.example.data.local.ZeroBiasDao
import com.example.model.AiDriveMode
import com.example.model.AppSettings
import com.example.model.TokenGovernorTelemetry
import com.google.firebase.ai.type.GenerateContentResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

/**
 * Tesla-Style AI Drive Mode Governor, Global 429 Circuit Breaker & $30/Month Token Ledger.
 * Captures Firebase AI Logic usageMetadata (with character-based token estimation fallback when
 * SDK metadata reports 0), tracks monthly Google Search Grounding against the 5,000 free/month cap,
 * enforces a 90-second cooldown circuit breaker on HTTP 429 / RESOURCE_EXHAUSTED errors,
 * and downshifts FSD -> AUTOPILOT -> ECO on daily/monthly allowance thresholds.
 */
class TokenGovernor(
    private val dao: ZeroBiasDao?
) {
    companion object {
        const val FREE_MONTHLY_GROUNDING_CAP = 5_000
        const val DEFAULT_RATE_LIMIT_COOLDOWN_MS = 90_000L
        const val PER_MODEL_COOLDOWN_MS = 60_000L

        val FSD_CASCADE = listOf(
            "gemini-4-argon",
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite"
        )

        val ECO_AUTO_CASCADE = listOf(
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite"
        )

        // Standard per-1M token rates for transparent local budget accounting
        private const val FLASH_LITE_INPUT_PER_1M = 0.075
        private const val FLASH_LITE_CACHED_PER_1M = 0.01875
        private const val FLASH_LITE_OUTPUT_PER_1M = 0.30
        private const val FLASH_INPUT_PER_1M = 0.15
        private const val FLASH_CACHED_PER_1M = 0.0375
        private const val FLASH_OUTPUT_PER_1M = 0.60
        private const val ARGON_INPUT_PER_1M = 1.25
        private const val ARGON_CACHED_PER_1M = 0.3125
        private const val ARGON_OUTPUT_PER_1M = 10.00
        private const val OVER_CAP_GROUNDING_COST = 0.035 // $35 / 1,000 grounded queries only after 5,000 free/mo

        fun currentYearMonth(nowMs: Long = System.currentTimeMillis()): String {
            val sdf = SimpleDateFormat("yyyy-MM", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("America/New_York")
            }
            return sdf.format(Date(nowMs))
        }

        fun currentEpochDay(nowMs: Long = System.currentTimeMillis()): Long {
            return nowMs / 86_400_000L
        }

        fun isQuotaOrRateLimitError(t: Throwable?): Boolean {
            var cur = t
            var depth = 0
            while (cur != null && depth < 6) {
                val msg = (cur.message ?: cur.localizedMessage ?: "").lowercase(Locale.US)
                val cls = cur.javaClass.simpleName.lowercase(Locale.US)
                if (msg.contains("429") ||
                    msg.contains("resource_exhausted") ||
                    msg.contains("exceeded your current quota") ||
                    msg.contains("quota") ||
                    msg.contains("rate limit") ||
                    msg.contains("rate-limit") ||
                    msg.contains("too many requests") ||
                    cls.contains("quota")
                ) {
                    return true
                }
                cur = cur.cause
                depth++
            }
            return false
        }
        fun shouldCascadeModelError(t: Throwable?): Boolean {
            var cur = t
            var depth = 0
            while (cur != null && depth < 6) {
                val msg = (cur.message ?: cur.localizedMessage).orEmpty().lowercase(Locale.US)
                val cls = cur.javaClass.simpleName.lowercase(Locale.US)
                if (msg.contains("429") ||
                    msg.contains("quota") ||
                    msg.contains("resource_exhausted") ||
                    msg.contains("rate") ||
                    msg.contains("not found") ||
                    msg.contains("unsupported") ||
                    msg.contains("billing") ||
                    cls.contains("quota")
                ) {
                    return true
                }
                cur = cur.cause
                depth++
            }
            return false
        }
    }

    private val cooldownUntilMsFlow = MutableStateFlow(0L)
    private val perModelCooldownUntilMs = ConcurrentHashMap<String, Long>()

    fun isQuotaOrRateLimitError(t: Throwable?): Boolean = Companion.isQuotaOrRateLimitError(t)

    fun isModelCoolingDown(modelName: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val until = perModelCooldownUntilMs[modelName] ?: 0L
        return nowMs < until
    }

    suspend fun generateWithQuotaCascade(
        isHeavyDriveMode: Boolean, // true for FSD/LUDICROUS, false for ECO/AUTO
        invokeModel: suspend (modelName: String) -> String
    ): Result<String> {
        var lastError: Throwable? = null
        val baseModels = if (isHeavyDriveMode) FSD_CASCADE else ECO_AUTO_CASCADE
        val nowMs = System.currentTimeMillis()
        val models = baseModels.sortedBy { model -> if (isModelCoolingDown(model, nowMs)) 1 else 0 }

        for (model in models) {
            try {
                val output = invokeModel(model)
                perModelCooldownUntilMs.remove(model)
                if (isInRateLimitCooldown()) {
                    clearRateLimitCircuitBreaker()
                }
                return Result.success(output)
            } catch (e: CancellationException) {
                if (e !is TimeoutCancellationException) {
                    throw e
                }
                lastError = e
                break
            } catch (e: Throwable) {
                lastError = e
                val msg = (e.message ?: e.localizedMessage).orEmpty().lowercase(Locale.US)
                val shouldCascade = msg.contains("429") ||
                    msg.contains("quota") ||
                    msg.contains("resource_exhausted") ||
                    msg.contains("rate") ||
                    msg.contains("not found") ||
                    msg.contains("unsupported") ||
                    shouldCascadeModelError(e)
                if (shouldCascade) {
                    perModelCooldownUntilMs[model] = System.currentTimeMillis() + PER_MODEL_COOLDOWN_MS
                    continue
                } else {
                    break
                }
            }
        }

        if (lastError != null && (isQuotaOrRateLimitError(lastError) || shouldCascadeModelError(lastError))) {
            tripRateLimitCircuitBreaker()
        }
        return Result.failure(lastError ?: Exception("All free-tier model buckets cooling down"))
    }

    fun tripRateLimitCircuitBreaker(
        cooldownMs: Long = DEFAULT_RATE_LIMIT_COOLDOWN_MS,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val targetUntil = nowMs + cooldownMs.coerceAtLeast(15_000L)
        if (targetUntil > cooldownUntilMsFlow.value) {
            cooldownUntilMsFlow.value = targetUntil
        }
    }

    fun clearRateLimitCircuitBreaker() {
        cooldownUntilMsFlow.value = 0L
    }

    fun isInRateLimitCooldown(nowMs: Long = System.currentTimeMillis()): Boolean {
        return nowMs < cooldownUntilMsFlow.value
    }

    fun remainingCooldownSeconds(nowMs: Long = System.currentTimeMillis()): Long {
        val remMs = cooldownUntilMsFlow.value - nowMs
        if (remMs <= 0L) return 0L
        return ceil(remMs / 1000.0).toLong().coerceAtLeast(1L)
    }

    fun observeTelemetry(settingsFlow: Flow<AppSettings>): Flow<TokenGovernorTelemetry>? {
        val localDao = dao ?: return null
        val ym = currentYearMonth()
        return combine(
            localDao.observeMonthlyTokenLedger(ym),
            settingsFlow,
            cooldownUntilMsFlow
        ) { entries, settings, cooldownUntilMs ->
            val nowMs = System.currentTimeMillis()
            val today = currentEpochDay(nowMs)
            val monthlySpend = entries.sumOf { it.estimatedCostUsd }
            val dailySpend = entries.filter { it.epochDay == today }.sumOf { it.estimatedCostUsd }
            val groundingUsed = entries.count { it.usedSearchGrounding }
            val promptSum = entries.sumOf { it.promptTokens }
            val candSum = entries.sumOf { it.candidateTokens }
            val thoughtSum = entries.sumOf { it.thoughtTokens }
            val cachedSum = entries.sumOf { it.cachedTokens }

            val (effectiveMode, downshiftNote) = resolveEffectiveDriveModeSync(
                requestedMode = settings.aiDriveMode,
                monthlyBudgetUsd = settings.monthlyAiBudgetUsd,
                monthlySpendUsd = monthlySpend,
                dailySpendUsd = dailySpend,
                manualOverride = settings.manualDriveOverride,
                ludicrousExpiresAtMs = settings.ludicrousExpiresAtMs,
                nowMs = nowMs
            )

            val inCooldown = nowMs < cooldownUntilMs
            val remSec = if (inCooldown) ceil((cooldownUntilMs - nowMs) / 1000.0).toLong().coerceAtLeast(1L) else 0L

            TokenGovernorTelemetry(
                monthlySpendUsd = monthlySpend,
                dailySpendUsd = dailySpend,
                dailyAllowanceUsd = (settings.monthlyAiBudgetUsd / 30.0).coerceAtLeast(0.03),
                monthlyBudgetUsd = settings.monthlyAiBudgetUsd,
                monthlyGroundingUsed = groundingUsed,
                monthlyGroundingCap = FREE_MONTHLY_GROUNDING_CAP,
                totalPromptTokens = promptSum,
                totalCandidateTokens = candSum,
                totalThoughtTokens = thoughtSum,
                totalCachedTokens = cachedSum,
                effectiveDriveMode = effectiveMode,
                isDownshifted = effectiveMode != settings.aiDriveMode,
                downshiftReason = downshiftNote,
                isRateLimitedCooldown = inCooldown,
                cooldownRemainingSeconds = remSec
            )
        }
    }

    suspend fun resolveEffectiveModeForRun(settings: AppSettings): Pair<AiDriveMode, String?> {
        val localDao = dao ?: return settings.aiDriveMode to null
        val nowMs = System.currentTimeMillis()
        val ym = currentYearMonth(nowMs)
        val today = currentEpochDay(nowMs)
        val monthlySpend = localDao.getMonthlySpendUsd(ym)
        val dailySpend = localDao.getDailySpendUsd(today)
        return resolveEffectiveDriveModeSync(
            requestedMode = settings.aiDriveMode,
            monthlyBudgetUsd = settings.monthlyAiBudgetUsd,
            monthlySpendUsd = monthlySpend,
            dailySpendUsd = dailySpend,
            manualOverride = settings.manualDriveOverride,
            ludicrousExpiresAtMs = settings.ludicrousExpiresAtMs,
            nowMs = nowMs
        )
    }

    suspend fun canUseSearchGrounding(
        effectiveMode: AiDriveMode,
        manualOverride: Boolean = false
    ): Boolean {
        if (isInRateLimitCooldown()) return false
        if (effectiveMode == AiDriveMode.ECO) return false
        val localDao = dao ?: return true
        val used = localDao.getMonthlyGroundingCallCount(currentYearMonth())
        return manualOverride || used < FREE_MONTHLY_GROUNDING_CAP
    }

    suspend fun recordResponseUsage(
        response: GenerateContentResponse?,
        modelName: String,
        operationType: String,
        driveMode: AiDriveMode,
        usedSearchGrounding: Boolean,
        promptTextForEstimate: String = "",
        responseTextForEstimate: String = ""
    ) {
        val localDao = dao ?: return
        val usage = response?.usageMetadata
        val rawPromptTokens = usage?.promptTokenCount ?: 0
        val promptTokens = when {
            rawPromptTokens > 0 -> rawPromptTokens
            promptTextForEstimate.isNotBlank() -> (promptTextForEstimate.length / 4).coerceAtLeast(1)
            else -> 0
        }

        val fallbackOutputText = responseTextForEstimate.ifBlank {
            runCatching { response?.text.orEmpty() }.getOrDefault("")
        }
        val rawCandidateTokens = usage?.candidatesTokenCount ?: 0
        val candidateTokens = when {
            rawCandidateTokens > 0 -> rawCandidateTokens
            fallbackOutputText.isNotBlank() -> (fallbackOutputText.length / 4).coerceAtLeast(1)
            else -> 0
        }

        val thoughtTokens = usage?.thoughtsTokenCount ?: 0
        val cachedTokens = (usage?.cachedContentTokenCount ?: 0).coerceAtMost(promptTokens)

        val nowMs = System.currentTimeMillis()
        val ym = currentYearMonth(nowMs)
        val groundingSoFar = if (usedSearchGrounding) localDao.getMonthlyGroundingCallCount(ym) else 0

        val isArgon = modelName.contains("argon", ignoreCase = true) || modelName.contains("pro", ignoreCase = true)
        val isFlashLite = modelName.contains("lite", ignoreCase = true)
        val uncachedPrompt = (promptTokens - cachedTokens).coerceAtLeast(0)
        val billableOutput = candidateTokens + thoughtTokens

        val tokenCost = when {
            isArgon -> {
                (uncachedPrompt / 1_000_000.0) * ARGON_INPUT_PER_1M +
                    (cachedTokens / 1_000_000.0) * ARGON_CACHED_PER_1M +
                    (billableOutput / 1_000_000.0) * ARGON_OUTPUT_PER_1M
            }
            isFlashLite -> {
                (uncachedPrompt / 1_000_000.0) * FLASH_LITE_INPUT_PER_1M +
                    (cachedTokens / 1_000_000.0) * FLASH_LITE_CACHED_PER_1M +
                    (billableOutput / 1_000_000.0) * FLASH_LITE_OUTPUT_PER_1M
            }
            else -> {
                (uncachedPrompt / 1_000_000.0) * FLASH_INPUT_PER_1M +
                    (cachedTokens / 1_000_000.0) * FLASH_CACHED_PER_1M +
                    (billableOutput / 1_000_000.0) * FLASH_OUTPUT_PER_1M
            }
        }
        val searchSurcharge = if (usedSearchGrounding && groundingSoFar >= FREE_MONTHLY_GROUNDING_CAP) {
            OVER_CAP_GROUNDING_COST
        } else {
            0.0
        }

        localDao.insertTokenLedgerEntry(
            TokenLedgerEntity(
                timestampMs = nowMs,
                yearMonth = ym,
                epochDay = currentEpochDay(nowMs),
                modelName = modelName,
                operationType = operationType,
                driveMode = driveMode.name,
                promptTokens = promptTokens,
                candidateTokens = candidateTokens,
                thoughtTokens = thoughtTokens,
                cachedTokens = cachedTokens,
                usedSearchGrounding = usedSearchGrounding,
                estimatedCostUsd = tokenCost + searchSurcharge
            )
        )
    }

    private fun resolveEffectiveDriveModeSync(
        requestedMode: AiDriveMode,
        monthlyBudgetUsd: Int,
        monthlySpendUsd: Double,
        dailySpendUsd: Double,
        manualOverride: Boolean,
        ludicrousExpiresAtMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<AiDriveMode, String?> {
        val activeRequested = if (requestedMode == AiDriveMode.LUDICROUS && ludicrousExpiresAtMs in 1 until nowMs) {
            AiDriveMode.FSD_SYNDICATE
        } else {
            requestedMode
        }

        if (manualOverride) {
            return activeRequested to null
        }

        if (monthlyBudgetUsd <= 1 || monthlySpendUsd >= monthlyBudgetUsd.toDouble()) {
            return if (activeRequested != AiDriveMode.ECO) {
                AiDriveMode.ECO to "Auto-downshifted to ECO (Monthly $$monthlyBudgetUsd cap reached; enable Override to bypass)"
            } else {
                AiDriveMode.ECO to null
            }
        }

        val dailyAllowance = (monthlyBudgetUsd / 30.0).coerceAtLeast(0.05)
        if (dailySpendUsd >= dailyAllowance * 1.20) {
            return AiDriveMode.ECO to String.format(
                Locale.US,
                "Auto-downshifted to ECO (Daily $%.2f / $%.2f allowance used)",
                dailySpendUsd,
                dailyAllowance
            )
        }
        if (dailySpendUsd >= dailyAllowance * 0.80 &&
            (activeRequested == AiDriveMode.FSD_SYNDICATE || activeRequested == AiDriveMode.LUDICROUS)
        ) {
            return AiDriveMode.AUTOPILOT to String.format(
                Locale.US,
                "Auto-downshifted FSD -> AUTOPILOT (80%% of $%.2f daily allowance used)",
                dailyAllowance
            )
        }

        return activeRequested to null
    }
}
