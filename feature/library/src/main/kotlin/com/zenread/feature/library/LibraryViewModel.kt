package com.zenread.feature.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.common.ApplicationScope
import com.zenread.core.datastore.LibrarySettingsRepository
import com.zenread.core.model.Book
import com.zenread.core.model.BookGroup
import com.zenread.core.model.LibrarySort
import com.zenread.data.library.BookGroupRepository
import com.zenread.data.library.BookImporter
import com.zenread.data.library.BookRepository
import com.zenread.data.library.ImportOutcome
import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ImportSummary(val imported: Int, val duplicates: Int, val unsupported: Int, val failed: List<String>)

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val repository: BookRepository,
    private val importer: BookImporter,
    private val librarySettings: LibrarySettingsRepository,
    private val groupRepository: BookGroupRepository,
    private val savedState: SavedStateHandle,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {

    /** null until the first database emission, so the UI can tell "loading" from "empty". */
    val books: StateFlow<List<Book>?> = repository.observeBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val sort: StateFlow<LibrarySort> = librarySettings.sort
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibrarySort.RECENT)

    private val _query = MutableStateFlow("")

    /** Text in the search field; empty shows every book. */
    val query: StateFlow<String> = _query.asStateFlow()

    val groups: StateFlow<List<BookGroup>> = groupRepository.observeGroups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The shelf on screen; falls back to everything when its group is deleted. */
    val shelf: StateFlow<ShelfFilter> = combine(savedState.getStateFlow<String?>(SHELF_KEY, null), groups) { key, groups ->
        val shelf = ShelfFilter.fromKey(key)
        if (shelf is ShelfFilter.Group && groups.none { it.id == shelf.id }) ShelfFilter.All else shelf
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ShelfFilter.All)

    /** [books] on the current [shelf], filtered by [query] and in [sort] order; null while loading. */
    val shown: StateFlow<List<Book>?> = combine(books, _query, sort, shelf, groups) { list, query, sort, shelf, groups ->
        list?.arrange(query, sort, shelf, groups.mapTo(HashSet()) { it.id })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun showShelf(shelf: ShelfFilter) {
        savedState[SHELF_KEY] = shelf.key
    }

    /** Moves [book] to [groupId] (null: no group). */
    fun moveToGroup(book: Book, groupId: String?) {
        viewModelScope.launch { groupRepository.move(listOf(book.id), groupId) }
    }

    /** Creates a group and moves [book] into it. */
    fun moveToNewGroup(book: Book, name: String) {
        viewModelScope.launch {
            val group = runCatching { groupRepository.create(name) }.getOrNull() ?: return@launch
            groupRepository.move(listOf(book.id), group.id)
        }
    }

    fun renameGroup(group: BookGroup, name: String) {
        viewModelScope.launch { runCatching { groupRepository.rename(group.id, name) } }
    }

    fun deleteGroup(group: BookGroup) {
        viewModelScope.launch { groupRepository.delete(group.id) }
    }

    fun setQuery(query: String) {
        _query.value = query
    }

    fun setSort(sort: LibrarySort) {
        viewModelScope.launch { librarySettings.setSort(sort) }
    }

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    private val _summaries = Channel<ImportSummary>(Channel.BUFFERED)
    val summaries = _summaries.receiveAsFlow()

    fun import(uris: List<Uri>) {
        if (uris.isEmpty()) return
        // App scope: leaving the library must not cancel a half-finished import.
        appScope.launch {
            _importing.value = true
            try {
                val outcomes = importer.import(uris)
                _summaries.send(
                    ImportSummary(
                        imported = outcomes.count { it is ImportOutcome.Imported },
                        duplicates = outcomes.count { it is ImportOutcome.Duplicate },
                        unsupported = outcomes.count { it is ImportOutcome.Unsupported },
                        failed = outcomes.filterIsInstance<ImportOutcome.Failed>().map { it.fileName },
                    ),
                )
            } finally {
                _importing.value = false
            }
        }
    }

    fun delete(book: Book) {
        viewModelScope.launch { repository.delete(book) }
    }

    private companion object {
        const val SHELF_KEY = "shelf"
    }
}
