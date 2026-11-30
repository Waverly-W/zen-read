package com.zenread.feature.reader.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.reader.engine.ReaderController
import com.zenread.reader.engine.ReaderEvent
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Hits of one chapter, in book order. */
data class SearchGroup(val chapter: String, val hits: List<ReaderEvent.SearchHit>)

data class ReaderSearchState(
    /** Text in the search field. */
    val query: String = "",
    /** Query the results belong to; null before the first search. */
    val searchedQuery: String? = null,
    val searching: Boolean = false,
    val progress: Float = 0f,
    val groups: List<SearchGroup> = emptyList(),
    val failed: Boolean = false,
    /** Index into [hits] of the hit last opened; -1 when none. */
    val current: Int = -1,
) {
    val hits: List<ReaderEvent.SearchHit> = groups.flatMap { it.hits }

    /** A search is on: hits are drawn in the page and the result navigator may show. */
    val active: Boolean get() = searchedQuery != null
}

/**
 * Whole-book search. The screen routes the `onSearch` events here and opens hits through
 * the page controller.
 */
@HiltViewModel
class ReaderSearchViewModel @Inject constructor() : ViewModel() {
    private val _state = MutableStateFlow(ReaderSearchState())
    val state: StateFlow<ReaderSearchState> = _state.asStateFlow()

    private var requestId = 0L
    private var job: Job? = null

    fun setQuery(query: String) = _state.update { it.copy(query = query) }

    fun search(controller: ReaderController) {
        val query = _state.value.query.trim()
        if (query.isEmpty()) return
        val id = ++requestId
        job?.cancel()
        _state.update {
            ReaderSearchState(query = it.query, searchedQuery = query, searching = true)
        }
        job = viewModelScope.launch {
            try {
                controller.search(query, id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (id == requestId) _state.update { it.copy(failed = true) }
            } finally {
                if (id == requestId) _state.update { it.copy(searching = false, progress = 1f) }
            }
        }
    }

    fun onEvent(event: ReaderEvent) {
        when (event) {
            is ReaderEvent.SearchHits -> if (event.requestId == requestId && event.hits.isNotEmpty()) {
                _state.update { it.copy(groups = it.groups + SearchGroup(event.chapter, event.hits)) }
            }
            is ReaderEvent.SearchProgress -> if (event.requestId == requestId) {
                _state.update { it.copy(progress = maxOf(it.progress, event.fraction)) }
            }
            is ReaderEvent.SearchFailed -> if (event.requestId == requestId) {
                _state.update { it.copy(failed = true) }
            }
            else -> Unit
        }
    }

    /** Marks hit [index] as current and returns its CFI to open, or null when out of range. */
    fun select(index: Int): String? {
        val hit = _state.value.hits.getOrNull(index) ?: return null
        _state.update { it.copy(current = index) }
        return hit.cfi
    }

    /** The hit after (or before, for [step] < 0) the current one, wrapping around. */
    fun step(step: Int): String? {
        val count = _state.value.hits.size
        if (count == 0) return null
        val current = _state.value.current
        val next = if (current < 0) (if (step > 0) 0 else count - 1) else Math.floorMod(current + step, count)
        return select(next)
    }

    /** Ends the search: stops it and removes the hits drawn in the page. */
    fun clear(controller: ReaderController?) {
        requestId++
        job?.cancel()
        job = null
        controller?.clearSearch()
        _state.value = ReaderSearchState()
    }
}
