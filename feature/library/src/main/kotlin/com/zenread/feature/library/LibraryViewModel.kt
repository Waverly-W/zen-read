package com.zenread.feature.library

import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.common.ApplicationScope
import com.zenread.core.datastore.LibrarySettingsRepository
import com.zenread.core.model.Book
import com.zenread.core.model.BookGroup
import com.zenread.core.model.LibraryKind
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

/**
 * A folder as listed on the shelf: how many books are in it (subfolders included), how many
 * subfolders, and the books its cover shows.
 */
@Immutable // read-only, never mutated after it is built
data class FolderEntry(val group: BookGroup, val books: Int, val folders: Int, val covers: List<Book> = emptyList())

/**
 * What the shelf on screen lists, built in one pass so one change to the books is one update on
 * screen. [hasBooks]: the library holds any book at all, on any shelf.
 */
@Immutable // read-only, never mutated after it is built
data class ShelfContent(
    val hasBooks: Boolean,
    val shown: List<Book>,
    val folders: List<FolderEntry>,
    val recent: List<Book>,
)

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

    /** Whether any saved web article is in the library; the books / articles filter shows only then. */
    val hasArticles: StateFlow<Boolean> = books.map { list -> list?.any { it.isArticle } == true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Everything, books or articles; always [LibraryKind.ALL] while the library has no article. */
    val kind: StateFlow<LibraryKind> = combine(librarySettings.kind, hasArticles) { kind, any ->
        if (any) kind else LibraryKind.ALL
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryKind.ALL)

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

    /** Whether the library holds any book; null while loading. Changes far less often than [books]. */
    val hasBooks: StateFlow<Boolean?> = books.map { it?.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * [books] on the current [shelf], filtered by [query] and in [sort] order; the subfolders of
     * the folder on screen (top-level folders at the top level; none while searching or on the
     * private shelf); and the recently read books from every folder. Null while loading.
     */
    val content: StateFlow<ShelfContent?> = combine(
        // The recently read row only depends on the books and the kind, not on the search or the shelf.
        combine(books, kind) { list, kind -> list?.let { Triple(it, it.recentlyRead(kind = kind), kind) } },
        _query,
        sort,
        shelf,
        tree,
    ) { loaded, query, sort, shelf, tree ->
        val (list, recent, kind) = loaded ?: return@combine null
        val folders = when {
            shelf == ShelfFilter.Private || query.isNotBlank() -> emptyList()
            else -> list.folderEntries(tree, (shelf as? ShelfFilter.Folder)?.id, kind = kind)
        }
        ShelfContent(
            hasBooks = list.isNotEmpty(),
            shown = list.arrange(query, sort, shelf, tree, kind = kind),
            folders = folders,
            recent = recent,
        )
    }.flowOn(Dispatchers.Default) // filtering and collation stay off the main thread
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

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

    fun setKind(kind: LibraryKind) {
        viewModelScope.launch { librarySettings.setKind(kind) }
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
