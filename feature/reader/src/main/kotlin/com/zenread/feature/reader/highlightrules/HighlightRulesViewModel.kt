package com.zenread.feature.reader.highlightrules

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.datastore.HighlightRulesRepository
import com.zenread.core.model.HighlightRuleSettings
import com.zenread.data.ai.lookup.GlossaryRepository
import com.zenread.feature.reader.lookup.glossaryLanguage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The in-text highlight rules of the open book (docs/highlight-rules.md). */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HighlightRulesViewModel @Inject constructor(
    private val repository: HighlightRulesRepository,
    glossaries: GlossaryRepository,
) : ViewModel() {
    /** Where the reader is: the page start, which no glossary used may lie past. */
    private data class Place(val bookId: Long = 0L, val cfi: String? = null, val fraction: Float = 0f)

    private val place = MutableStateFlow(Place())
    private val sheetOpen = MutableStateFlow(false)

    /** Null until loaded. */
    val settings: StateFlow<HighlightRuleSettings?> =
        repository.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * People from the saved glossary usable here; null when there is none. Only read while the names
     * rule is on or the sheet shows it, and never generated from here.
     */
    val names: StateFlow<GlossaryNames?> = combine(
        settings.map { it?.names?.enabled == true },
        sheetOpen,
        place.map { it.bookId }.distinctUntilChanged(),
    ) { enabled, open, bookId -> bookId.takeIf { enabled || open } ?: 0L }
        .distinctUntilChanged()
        .flatMapLatest { bookId ->
            if (bookId == 0L) return@flatMapLatest flowOf(null)
            combine(glossaries.observe(bookId, glossaryLanguage()), place) { saved, here ->
                here.cfi?.takeIf { here.bookId == bookId }?.let { GlossaryNames.choose(saved, it, here.fraction) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _status = MutableStateFlow<String?>(null)

    /** What the page last reported (`HighlightRulesStatus`), until the rules change. */
    val status: StateFlow<String?> = _status.asStateFlow()

    fun onPlace(bookId: Long, cfi: String?, fraction: Float) {
        place.value = Place(bookId, cfi, fraction)
    }

    fun onSheetOpen(open: Boolean) {
        sheetOpen.value = open
    }

    fun onStatus(status: String) {
        _status.value = status
    }

    fun update(transform: (HighlightRuleSettings) -> HighlightRuleSettings) {
        _status.value = null
        viewModelScope.launch { repository.update(transform) }
    }
}
