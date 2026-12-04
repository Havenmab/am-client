package com.ljyh.mei.ui.screen.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ljyh.mei.R
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.mediaId
import com.ljyh.mei.data.model.room.HistoryItem
import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.di.repository.HistoryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ListeningHistoryEntry(
    val key: String,
    val song: MediaMetadata,
    val playedAt: Long?,
)

data class HistoryUiState(
    val items: List<ListeningHistoryEntry> = emptyList(),
    val isRefreshing: Boolean = false,
    val error: String? = null,
    val canClearLocalHistory: Boolean = false,
) {
    val emptyDescriptionRes: Int get() = R.string.no_listening_history_description_generic
}

@HiltViewModel
class HistoryViewModel internal constructor(
    private val localRepository: HistoryRepository,
) : ViewModel() {
    @Inject constructor(localRepository: HistoryRepository) : this(localRepository)
    private val _state = MutableStateFlow(HistoryUiState(isRefreshing = true))
    val state: StateFlow<HistoryUiState> = _state

    private var localEntries: List<ListeningHistoryEntry> = emptyList()

    init {
        viewModelScope.launch {
            localRepository.getHistoryStream().collect { history ->
                localEntries = history.toListeningHistoryEntries()
                _state.value = _state.value.copy(isRefreshing = false)
                publish()
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch { localRepository.clearHistory() }
    }

    private fun publish() {
        _state.value = _state.value.copy(
            items = mergeHistoryEntries(localEntries),
            canClearLocalHistory = localEntries.isNotEmpty(),
        )
    }
}

internal fun mergeHistoryEntries(local: List<ListeningHistoryEntry>): List<ListeningHistoryEntry> {
    data class Candidate(
        val entry: ListeningHistoryEntry,
        val firstIndex: Int,
    )

    val selected = LinkedHashMap<String, Candidate>()
    local.forEachIndexed { index, entry ->
        val existing = selected[entry.song.mediaId]
        if (existing == null || entry.playedAt.isNewerThan(existing.entry.playedAt)) {
            selected[entry.song.mediaId] = Candidate(
                entry = entry,
                firstIndex = existing?.firstIndex ?: index,
            )
        }
    }
    return selected.values
        .sortedWith { left, right ->
            when {
                left.entry.playedAt == null && right.entry.playedAt == null ->
                    left.firstIndex.compareTo(right.firstIndex)
                left.entry.playedAt == null -> 1
                right.entry.playedAt == null -> -1
                left.entry.playedAt != right.entry.playedAt ->
                    right.entry.playedAt.compareTo(left.entry.playedAt)
                else -> left.firstIndex.compareTo(right.firstIndex)
            }
        }
        .map(Candidate::entry)
}

private fun Long?.isNewerThan(other: Long?): Boolean = when {
    this == null -> false
    other == null -> true
    else -> this > other
}

private fun List<HistoryItem>.toListeningHistoryEntries(): List<ListeningHistoryEntry> = map { item ->
    ListeningHistoryEntry(
        key = "local-${item.historyId}",
        song = item.song.toMediaMetadata(),
        playedAt = item.playedAt,
    )
}
