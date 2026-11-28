package com.example.data

import android.content.Context
import androidx.annotation.Keep
import com.example.R
import com.example.model.EngineMode
import com.example.model.RecommendedComboCard
import com.example.util.OperationType
import com.example.util.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlin.math.abs
import kotlin.math.roundToInt

@Keep
@IgnoreExtraProperties
data class ComboHistoryRecord(
    @com.google.firebase.firestore.DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val strategyTag: String = "",
    val engineMode: String = "MIXED_SGC_CROSS",
    val legCount: Long = 2L,
    val legsSummary: List<String> = emptyList(),
    val sportsBadges: List<String> = emptyList(),
    val allocatedUnits: Double = 10.0,
    val combinedMultiplier: Double = 6.5,
    val modelProjectedHitPct: Double = 20.0,
    val sniperVerified: Boolean = false,
    val outcomeStatus: String = "PENDING",
    val netUnitsResult: Double = 0.0,
    val roiPct: Double = 0.0,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

class ComboHistoryRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    fun deterministicRecordId(card: RecommendedComboCard): String {
        val signature = card.legs
            .sortedBy { it.eventId }
            .joinToString("|") { "${it.eventId}:${it.selectionLabel}" }
        val hash = abs(signature.hashCode()).toString(16)
        return "rec_$hash"
    }

    fun observeHistory(userId: String): Flow<List<ComboHistoryRecord>> = flow {
        require(userId.isNotBlank()) { "Authenticated userId is required." }
        val path = "users/$userId/combo_history"
        emitAll(
            db.collection("users")
                .document(userId)
                .collection("combo_history")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ComboHistoryRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun saveRecommendation(
        userId: String,
        card: RecommendedComboCard,
        engineMode: EngineMode,
        allocatedUnits: Int
    ): Result<String> {
        var docPath = "users/$userId/combo_history"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch; refusing write." }

            require(card.legs.size >= 2) { "Combo must contain at least 2 legs." }
            val validLegs = card.legs.take(4)

            val recordId = deterministicRecordId(card)
            val docRef = db.collection("users")
                .document(uid)
                .collection("combo_history")
                .document(recordId)
            docPath = docRef.path

            // Check if already tracked so we don't overwrite an already settled record
            val existingSnap = docRef.get().await()
            if (existingSnap.exists()) {
                return Result.success(recordId)
            }

            val legsSummary = if (card.legs.size <= 4) {
                validLegs.map { leg ->
                    "[${leg.sport.shortBadge}] ${leg.matchup} • ${leg.selectionLabel} (${leg.estimatedLegHitPct}%)"
                        .take(240)
                }
            } else {
                val headThree = card.legs.take(3).map { leg ->
                    "[${leg.sport.shortBadge}] ${leg.matchup} • ${leg.selectionLabel} (${leg.estimatedLegHitPct}%)"
                        .take(240)
                }
                val tailSummary = "+${card.legs.size - 3} Legs: " + card.legs.drop(3).joinToString(" | ") { leg ->
                    "${leg.sport.shortBadge} ${leg.selectionLabel}"
                }
                headThree + listOf(tailSummary.take(240))
            }
            val sportsBadges = card.legs.map { it.sport.shortBadge.take(16) }.distinct().take(4)
            val effectiveStake = (card.recommendedStakeUsd ?: allocatedUnits).toDouble().coerceIn(1.0, 100.0)
            val safeMultiplier = card.combinedMultiplier.coerceIn(1.5, 50.0)
            val safeHitPct = card.modelProjectedHitPct.coerceIn(1.0, 99.0)
            val anySniped = card.legs.any { it.isSniperVerified }
            val enrichedTitle = if (card.combinedMultiplier > 50.0) {
                "${card.title} (${card.americanOddsLabel})".take(120)
            } else {
                card.title.ifBlank { "ZeroBias +EV Slip" }.take(120)
            }

            // Never write `@DocumentId` `id` inside payload map
            val payload = mapOf(
                "userId" to uid,
                "title" to enrichedTitle,
                "strategyTag" to card.strategyTag.ifBlank { "WIDE-SPECTRUM +EV" }.take(80),
                "engineMode" to engineMode.name,
                "legCount" to legsSummary.size.toLong(),
                "legsSummary" to legsSummary,
                "sportsBadges" to sportsBadges,
                "allocatedUnits" to effectiveStake,
                "combinedMultiplier" to safeMultiplier,
                "modelProjectedHitPct" to safeHitPct,
                "sniperVerified" to anySniped,
                "outcomeStatus" to "PENDING",
                "netUnitsResult" to 0.0,
                "roiPct" to 0.0,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )

            docRef.set(payload).await()
            Result.success(recordId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun settleRecommendation(
        userId: String,
        record: ComboHistoryRecord,
        won: Boolean
    ): Result<Unit> {
        var docPath = "users/$userId/combo_history/${record.id}"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch; refusing update." }
            require(record.id.isNotBlank()) { "Record ID must not be blank." }
            require(record.outcomeStatus == "PENDING") { "Recommendation is already settled." }

            val docRef = db.collection("users")
                .document(uid)
                .collection("combo_history")
                .document(record.id)
            docPath = docRef.path

            val safeUnits = record.allocatedUnits.coerceIn(1.0, 100.0)
            val safeMult = record.combinedMultiplier.coerceIn(1.5, 50.0)

            val netUnitsRaw = if (won) {
                safeUnits * (safeMult - 1.0)
            } else {
                -safeUnits
            }
            val roiRaw = if (won) {
                (safeMult - 1.0) * 100.0
            } else {
                -100.0
            }

            val roundedNetUnits = ((netUnitsRaw * 10.0).roundToInt() / 10.0).coerceIn(-100.0, 5000.0)
            val roundedRoi = ((roiRaw * 10.0).roundToInt() / 10.0).coerceIn(-100.0, 5000.0)
            val newStatus = if (won) "WON" else "LOST"

            docRef.update(
                mapOf(
                    "outcomeStatus" to newStatus,
                    "netUnitsResult" to roundedNetUnits,
                    "roiPct" to roundedRoi,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteRecommendation(
        userId: String,
        recordId: String
    ): Result<Unit> {
        var docPath = "users/$userId/combo_history/$recordId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user mismatch; refusing delete." }
            require(recordId.isNotBlank()) { "Record ID must not be blank." }

            val docRef = db.collection("users")
                .document(uid)
                .collection("combo_history")
                .document(recordId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }
}
