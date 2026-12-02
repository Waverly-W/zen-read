package com.zenread.feature.library

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.common.ApplicationScope
import com.zenread.core.datastore.LibrarySettingsRepository
import com.zenread.core.model.Book
import com.zenread.core.model.BookGroup
import com.zenread.core.model.LibraryLayout
import com.zenread.core.model.LibrarySort
import com.zenread.data.library.BookGroupRepository
import com.zenread.data.library.BookImporter
import com.zenread.data.library.BookRepository
import com.zenread.data.library.ImportOutcome
import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A folder as listed on the shelf: how many books are in it (subfolders included) and how many subfolders. */
data class FolderEntry(val group: BookGroup, val books: Int, val folders: Int)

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

    /** The folders as a tree; rebuilt (off the main thread) when any folder changes. */
    internal val tree: StateFlow<FolderTree> = groups.map { FolderTree(it) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FolderTree.EMPTY)

    val layout: StateFlow<LibraryLayout> = librarySettings.layout
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryLayout.GRID)

    /** The private shelf is open (and was unlocked). In memory only: a restored process starts locked. */
    private val privateOpen = MutableStateFlow(false)

    /** The shelf on screen; falls back to the top level when its folder is deleted. */
    val shelf: StateFlow<ShelfFilter> = combine(
        savedState.getStateFlow<String?>(SHELF_KEY, null),
        tree,
        privateOpen,
    ) { key, tree, private ->
        val shelf = ShelfFilter.fromKey(key)
        when {
            private -> ShelfFilter.Private
            shelf is ShelfFilter.Folder && !tree.contains(shelf.id) -> ShelfFilter.Root
            else -> shelf
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ShelfFilter.Root)

    /** Folders from the top level down to the one on screen; empty at the top level. */
    val path: StateFlow<List<BookGroup>> = combine(shelf, tree) { shelf, tree ->
        (shelf as? ShelfFilter.Folder)?.let { tree.pathTo(it.id) }.orEmpty()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val privateShelfLocked: StateFlow<Boolean> = librarySettings.privateShelfLocked
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** [books] on the current [shelf], filtered by [query] and in [sort] order; null while loading. */
    val shown: StateFlow<List<Book>?> = combine(books, _query, sort, shelf, tree) { list, query, sort, shelf, tree ->
        list?.arrange(query, sort, shelf, tree)
    }.flowOn(Dispatchers.Default) // filtering and collation stay off the main thread
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Subfolders of the folder on screen (top-level folders at the top level); none while searching. */
    val folders: StateFlow<List<FolderEntry>> = combine(books, _query, shelf, tree) { list, query, shelf, tree ->
        val parent = when (shelf) {
            ShelfFilter.Root -> null
            is ShelfFilter.Folder -> shelf.id
            ShelfFilter.Private -> return@combine emptyList()
        }
        if (query.isNotBlank()) return@combine emptyList()
        val direct = HashMap<String, Int>()
        list.orEmpty().forEach { book -> if (!book.hidden) tree.folderOf(book)?.let { direct.merge(it, 1, Int::plus) } }
        tree.childrenOf(parent).map { group ->
            val below = tree.subtree(group.id)
            FolderEntry(
                group = group,
                books = below.sumOf { direct[it] ?: 0 },
                folders = below.size - 1,
            )
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun showShelf(shelf: ShelfFilter) {
        if (shelf == ShelfFilter.Private) {
            privateOpen.value = true
        } else {
            privateOpen.value = false
            savedState[SHELF_KEY] = shelf.key
        }
    }

    fun openFolder(id: String?) {
        showShelf(if (id == null) ShelfFilter.Root else ShelfFilter.Folder(id))
    }

    /** From a folder to the folder it is in (or the top level). */
    fun goUp() {
        val current = shelf.value as? ShelfFilter.Folder ?: return
        openFolder(tree.value.parentOf(current.id))
    }

    /** Leaves the private shelf for the shelf shown before it. */
    fun closePrivateShelf() {
        privateOpen.value = false
    }

    fun setPrivateShelfLocked(locked: Boolean) {
        viewModelScope.launch { librarySettings.setPrivateShelfLocked(locked) }
    }

    fun setLayout(layout: LibraryLayout) {
        viewModelScope.launch { librarySettings.setLayout(layout) }
    }

    /** Makes [book] private or public again. */
    fun setHidden(book: Book, hidden: Boolean) {
        viewModelScope.launch { repository.setHidden(listOf(book.id), hidden) }
    }

    /** Moves the books into folder [folderId] (null: the top level). */
    fun moveBooks(bookIds: Collection<Long>, folderId: String?) {
        viewModelScope.launch { groupRepository.move(bookIds.toList(), folderId) }
    }

    /** Creates a folder inside [parentId] and moves [book] into it. */
    fun moveToNewFolder(book: Book, name: String, parentId: String?) {
        viewModelScope.launch {
            val group = runCatching { groupRepository.create(name, parentId) }.getOrNull() ?: return@launch
            groupRepository.move(listOf(book.id), group.id)
        }
    }

    /** Creates a folder inside the one on screen (or at the top level). */
    fun createFolder(name: String) {
        val parent = (shelf.value as? ShelfFilter.Folder)?.id
        viewModelScope.launch { runCatching { groupRepository.create(name, parent) } }
    }

    fun renameFolder(group: BookGroup, name: String) {
        viewModelScope.launch { runCatching { groupRepository.rename(group.id, name) } }
    }

    /** Moves folder [group] into [parentId] (null: the top level). */
    fun moveFolder(group: BookGroup, parentId: String?) {
        viewModelScope.launch { groupRepository.moveFolder(group.id, parentId) }
    }

    /** Deletes the folder; what it held moves up a level. */
    fun deleteFolder(group: BookGroup) {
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
