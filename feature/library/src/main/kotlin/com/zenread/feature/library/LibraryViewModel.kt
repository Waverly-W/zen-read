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
import com.zenread.data.library.folder.FolderImportManifest
import com.zenread.data.library.folder.FolderImportProgress
import com.zenread.data.library.folder.FolderImports
import com.zenread.data.library.folder.FolderPlacement
import com.zenread.data.library.folder.FolderScan
import com.zenread.data.library.folder.FolderScanProgress
import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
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
    /** The shelf this is the content of, so the screen can move between shelves as whole pages. */
    val shelf: ShelfFilter = ShelfFilter.Root,
    /** How deep [shelf] is: 0 on the top level, one more for each folder; 1 on the private shelf. */
    val depth: Int = 0,
    /** What the list was filtered and sorted by; a new value starts the list from its top. */
    val order: ShelfOrder = ShelfOrder(),
)

/** The search, order and kind behind a [ShelfContent]. */
@Immutable
data class ShelfOrder(
    val query: String = "",
    val sort: LibrarySort = LibrarySort.RECENT,
    val kind: LibraryKind = LibraryKind.ALL,
)

data class ImportSummary(val imported: Int, val duplicates: Int, val unsupported: Int, val failed: List<String>)

/** Choosing a folder to import, before the import starts (docs/folder-import.md §1.2). */
sealed interface FolderScanState {
    data class Scanning(val progress: FolderScanProgress) : FolderScanState
    data class Ready(val scan: FolderScan, val freeBytes: Long) : FolderScanState
    data class NoBooks(val folder: String) : FolderScanState
    data object Failed : FolderScanState
}

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val repository: BookRepository,
    private val importer: BookImporter,
    private val librarySettings: LibrarySettingsRepository,
    private val groupRepository: BookGroupRepository,
    private val folderImports: FolderImports,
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

    /** Folder import sorts books into shelf folders after the picked folders; the last choice. */
    val folderImportByFolder: StateFlow<Boolean> = librarySettings.folderImportByFolder
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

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
            shelf = shelf,
            depth = when (shelf) {
                ShelfFilter.Root -> 0
                ShelfFilter.Private -> 1
                is ShelfFilter.Folder -> tree.pathTo(shelf.id).size
            },
            order = ShelfOrder(query.trim(), sort, kind),
        )
    }.flowOn(Dispatchers.Default) // filtering and collation stay off the main thread
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // Selecting several books (docs/shelf-selection.md).

    private val selector = ShelfSelector(appScope)

    /** The books picked for a bulk action; null when not selecting. */
    internal val selection: StateFlow<ShelfSelection?> = selector.selection

    /** Bulk actions that ended, for a message. */
    internal val bulkResults = selector.results

    init {
        // Books deleted by sync, or moved to or off the private shelf, drop out. The library is
        // only followed while selecting.
        viewModelScope.launch {
            selection.map { it != null }.distinctUntilChanged().collectLatest { selecting ->
                if (selecting) books.collect { list -> list?.let(selector::prune) }
            }
        }
    }

    /** Starts selecting on the shelf on screen, with [first] already picked. */
    fun startSelection(first: Book? = null) = selector.start(privateShelf = privateOpen.value, first = first)

    fun endSelection() = selector.stop()

    fun toggleSelected(book: Book) = selector.toggle(book)

    /** Picks every book on screen, or drops them when all of them are picked. */
    fun toggleAllShown() = selector.toggleAll(content.value?.shown.orEmpty())

    fun moveSelected(folderId: String?) =
        selector.run(BulkAction.MOVE, books.value) { groupRepository.move(it, folderId) }

    /** Creates a folder inside [parentId] and moves the selected books into it. */
    fun moveSelectedToNewFolder(name: String, parentId: String?) =
        selector.run(BulkAction.MOVE, books.value) { groupRepository.moveToNew(it, name, parentId) }

    fun setSelectedHidden(hidden: Boolean) =
        selector.run(if (hidden) BulkAction.MAKE_PRIVATE else BulkAction.MAKE_PUBLIC, books.value) {
            repository.setHidden(it, hidden)
        }

    fun deleteSelected() = selector.run(BulkAction.DELETE, books.value) { repository.deleteAll(it) }

    fun showShelf(shelf: ShelfFilter) {
        // A selection is of public or of private books; it never crosses over.
        if ((shelf == ShelfFilter.Private) != privateOpen.value) selector.stop()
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
        selector.stop()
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

    /** The shelf folder on screen, where new books go; null at the top level and on the private shelf. */
    private fun openFolderId(): String? = (shelf.value as? ShelfFilter.Folder)?.id

    fun import(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val folder = openFolderId()
        // App scope: leaving the library must not cancel a half-finished import.
        appScope.launch {
            _importing.value = true
            try {
                val outcomes = importer.import(uris)
                // Into the folder on screen, like a folder import (docs/folder-import.md §6 F); a
                // synced book whose file this supplied keeps its place.
                val added = outcomes.filterIsInstance<ImportOutcome.Imported>().filterNot { it.restored }.map { it.bookId }
                if (folder != null && added.isNotEmpty()) groupRepository.move(added, folder)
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

    // Folder import (docs/folder-import.md).

    private val _folderScan = MutableStateFlow<FolderScanState?>(null)
    val folderScan: StateFlow<FolderScanState?> = _folderScan.asStateFlow()
    private var scanJob: Job? = null
    private var scanStop = MutableStateFlow(false)

    /** The folder import running in the background, or null. */
    val folderImport: StateFlow<FolderImportProgress?> = folderImports.progress()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _folderResults = Channel<FolderImportManifest>(Channel.BUFFERED)

    /** Folder imports that ended and have not been reported yet, one at a time. */
    val folderResults = _folderResults.receiveAsFlow()

    private val _folderImportBusy = Channel<Unit>(Channel.CONFLATED)
    val folderImportBusy = _folderImportBusy.receiveAsFlow()

    init {
        // Each time no import is running (and once at start, for one that ended while the app was
        // closed), report the result not shown yet.
        viewModelScope.launch {
            folderImports.progress().map { it == null }.distinctUntilChanged().filter { it }.collect {
                folderImports.takeResult()?.let { _folderResults.send(it) }
            }
        }
    }

    fun scanFolder(treeUri: Uri) {
        scanJob?.cancel()
        val stop = MutableStateFlow(false).also { scanStop = it }
        _folderScan.value = FolderScanState.Scanning(FolderScanProgress())
        scanJob = viewModelScope.launch {
            _folderScan.value = try {
                val scan = folderImports.scan(treeUri, stop) { progress ->
                    // Reported from the scan's threads; a late one must not undo the result.
                    _folderScan.update { if (it is FolderScanState.Scanning) FolderScanState.Scanning(progress) else it }
                }
                if (scan.books.isEmpty()) {
                    FolderScanState.NoBooks(scan.rootName)
                } else {
                    FolderScanState.Ready(scan, folderImports.freeBytes())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("LibraryViewModel", "Folder scan failed", e)
                FolderScanState.Failed
            }
        }
    }

    /** Ends the search now and goes on with the books found so far. */
    fun stopFolderScan() {
        scanStop.value = true
    }

    fun dismissFolderScan() {
        scanJob?.cancel()
        scanJob = null
        _folderScan.value = null
    }

    /**
     * [byFolder]: shelf folders after the picked folder and its subfolders; otherwise the books go
     * straight where the shelf is open.
     */
    fun startFolderImport(scan: FolderScan, includeSubfolders: Boolean, byFolder: Boolean) {
        dismissFolderScan()
        val folder = openFolderId()
        val placement = if (byFolder) FolderPlacement.MIRROR else FolderPlacement.HERE
        appScope.launch {
            librarySettings.setFolderImportByFolder(byFolder)
            if (!folderImports.start(scan, includeSubfolders, placement, folder)) _folderImportBusy.send(Unit)
        }
    }

    fun cancelFolderImport() = folderImports.cancel()

    private companion object {
        const val SHELF_KEY = "shelf"
    }
}
