package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.R
import com.example.data.ComboHistoryRecord
import com.example.data.ComboHistoryRepository
import com.example.model.EngineMode
import com.example.model.RecommendedComboCard
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

enum class HistoryFilter(val label: String) {
    ALL("All"),
    PENDING("Pending"),
    WON("Won"),
    LOST("Lost")
}

data class AggregatePerformanceReport(
    val totalTracked: Int = 0,
    val settledCount: Int = 0,
    val pendingCount: Int = 0,
    val wonCount: Int = 0,
    val lostCount: Int = 0,
    val totalNetUnits: Double = 0.0,
    val totalUnitsWonGross: Double = 0.0,
    val winPercentage: Double = 0.0,
    val averageRoiPct: Double = 0.0,
    val cumulativeNetSeries: List<Double> = emptyList()
)

sealed interface HistoryStreamState {
    data object Loading : HistoryStreamState
    data class Success(
        val records: List<ComboHistoryRecord>,
        val filteredRecords: List<ComboHistoryRecord>,
        val trackedIds: Set<String>,
        val report: AggregatePerformanceReport,
        val activeFilter: HistoryFilter,
        val actionError: String? = null
    ) : HistoryStreamState
    data class Error(val message: String) : HistoryStreamState
}

class HistoryViewModel(
    private val repository: ComboHistoryRepository,
    private val currentUserId: String
) : ViewModel() {

    companion object {
        private const val TAG = "HistoryVM"
        private const val STOP_TIMEOUT_MS = 5000L

        fun provideFactory(currentUserId: String): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                HistoryViewModel(
                    repository = ComboHistoryRepository(db),
                    currentUserId = currentUserId
                )
            }
        }
    }

    private val _selectedFilter = MutableStateFlow(HistoryFilter.ALL)
    private val _actionError = MutableStateFlow<String?>(null)

    private val _savingCardIds = MutableStateFlow<Set<String>>(emptySet())
    val savingCardIds: StateFlow<Set<String>> = _savingCardIds.asStateFlow()

    val uiState: StateFlow<HistoryStreamState> = combine(
        repository.observeHistory(currentUserId),
        _selectedFilter,
        _actionError
    ) { records, filter, actionErr ->
        val filtered = when (filter) {
            HistoryFilter.ALL -> records
            HistoryFilter.PENDING -> records.filter { it.outcomeStatus == "PENDING" }
            HistoryFilter.WON -> records.filter { it.outcomeStatus == "WON" }
            HistoryFilter.LOST -> records.filter { it.outcomeStatus == "LOST" }
        }
        val report = computeReport(records)
        HistoryStreamState.Success(
            records = records,
            filteredRecords = filtered,
            trackedIds = records.map { it.id }.toSet(),
            report = report,
            activeFilter = filter,
            actionError = actionErr
        ) as HistoryStreamState
    }
        .map { it }
        .catch { error ->
            val firestoreError = generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
            if (firestoreError == null && error is CancellationException) throw error
            val rootError = firestoreError ?: error
            Log.w(TAG, "Error observing combo history", rootError)
            emit(HistoryStreamState.Error(rootError.message ?: "Failed to load historical performance."))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            initialValue = HistoryStreamState.Loading
        )

    fun recordIdForCard(card: RecommendedComboCard): String {
        return repository.deterministicRecordId(card)
    }

    fun selectFilter(filter: HistoryFilter) {
        _selectedFilter.value = filter
    }

    fun clearActionError() {
        _actionError.value = null
    }

    fun saveCardToHistory(
        card: RecommendedComboCard,
        engineMode: EngineMode,
        allocatedUnits: Int
    ) {
        val detId = repository.deterministicRecordId(card)
        if (detId in _savingCardIds.value) return

        viewModelScope.launch {
            _savingCardIds.value = _savingCardIds.value + detId
            val result = repository.saveRecommendation(
                userId = currentUserId,
                card = card,
                engineMode = engineMode,
                allocatedUnits = allocatedUnits
            )
            _savingCardIds.value = _savingCardIds.value - detId
            result.onFailure { err ->
                _actionError.value = err.localizedMessage ?: "Could not save recommendation."
            }
        }
    }

    fun autoArchiveCards(
        cards: List<RecommendedComboCard>,
        engineMode: EngineMode,
        allocatedUnits: Int
    ) {
        if (cards.isEmpty()) return
        viewModelScope.launch {
            for (card in cards) {
                repository.saveRecommendation(
                    userId = currentUserId,
                    card = card,
                    engineMode = engineMode,
                    allocatedUnits = allocatedUnits
                )
            }
        }
    }

    fun markOutcome(record: ComboHistoryRecord, won: Boolean) {
        viewModelScope.launch {
            val result = repository.settleRecommendation(
                userId = currentUserId,
                record = record,
                won = won
            )
            result.onFailure { err ->
                _actionError.value = err.localizedMessage ?: "Failed to update settlement status."
            }
        }
    }

    fun deleteRecord(recordId: String) {
        viewModelScope.launch {
            val result = repository.deleteRecommendation(
                userId = currentUserId,
                recordId = recordId
            )
            result.onFailure { err ->
                _actionError.value = err.localizedMessage ?: "Failed to delete recommendation."
            }
        }
    }

    private fun computeReport(records: List<ComboHistoryRecord>): AggregatePerformanceReport {
        if (records.isEmpty()) return AggregatePerformanceReport()

        val settled = records.filter { it.outcomeStatus == "WON" || it.outcomeStatus == "LOST" }
        val pendingCount = records.count { it.outcomeStatus == "PENDING" }
        val wonList = settled.filter { it.outcomeStatus == "WON" }
        val lostList = settled.filter { it.outcomeStatus == "LOST" }

        val netUnits = settled.sumOf { it.netUnitsResult }
        val grossUnitsWon = wonList.sumOf { it.netUnitsResult }
        val totalRiskedOnSettled = settled.sumOf { it.allocatedUnits }

        val winPct = if (settled.isNotEmpty()) {
            (wonList.size.toDouble() / settled.size.toDouble()) * 100.0
        } else {
            0.0
        }

        val avgRoi = if (totalRiskedOnSettled > 0.0) {
            (netUnits / totalRiskedOnSettled) * 100.0
        } else {
            0.0
        }

        // Chronological cumulative net units series (oldest -> newest settled)
        val chronologicalSettled = settled.sortedBy { it.updatedAt ?: it.createdAt ?: Timestamp(0, 0) }
        val cumulative = mutableListOf<Double>()
        if (chronologicalSettled.isNotEmpty()) {
            var running = 0.0
            cumulative.add(0.0)
            for (item in chronologicalSettled) {
                running += item.netUnitsResult
                cumulative.add((running * 10.0).roundToInt() / 10.0)
            }
        }

        return AggregatePerformanceReport(
            totalTracked = records.size,
            settledCount = settled.size,
            pendingCount = pendingCount,
            wonCount = wonList.size,
            lostCount = lostList.size,
            totalNetUnits = (netUnits * 10.0).roundToInt() / 10.0,
            totalUnitsWonGross = (grossUnitsWon * 10.0).roundToInt() / 10.0,
            winPercentage = (winPct * 10.0).roundToInt() / 10.0,
            averageRoiPct = (avgRoi * 10.0).roundToInt() / 10.0,
            cumulativeNetSeries = cumulative
        )
    }
}
