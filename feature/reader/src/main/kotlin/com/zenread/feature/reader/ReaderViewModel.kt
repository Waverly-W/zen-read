package com.zenread.feature.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.datastore.ReaderSettingsRepository
import com.zenread.core.model.Annotation
import com.zenread.core.model.ArticlePreview
import com.zenread.core.model.ArticlePreviewPromoter
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.core.model.HighlightColor
import com.zenread.core.model.ReaderSettings
import com.zenread.core.model.TocItem
import com.zenread.data.library.AnnotationRepository
import com.zenread.data.library.BookFileState
import com.zenread.data.library.BookRepository
import com.zenread.data.library.ComicBookSettingsRepository
import com.zenread.feature.reader.stats.ReadingTimeTracker
import com.zenread.reader.engine.BookFileRegistry
import com.zenread.reader.engine.Cfi
import com.zenread.reader.engine.PageRect
import com.zenread.reader.engine.ReaderEvent
import com.zenread.reader.engine.ReaderWebViewFactory
import com.zenread.reader.engine.ReaderWebViewPool
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.util.Optional
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ReaderUiState(
    val book: Book? = null,
    /** URL the page fetches the book from; null until registered. */
    val bookUrl: String? = null,
    /** Position to open at. Captured once so re-creating the WebView resumes in place. */
    val initialLocation: String? = null,
    val error: ReaderError? = null,
    val ready: Boolean = false,
    val toc: List<TocItem> = emptyList(),
    val location: ReaderEvent.Relocated? = null,
    val chromeVisible: Boolean = false,
    /** Current text selection; drives the selection menu. */
    val selection: ReaderEvent.SelectionEnd? = null,
    /** Highlight or underline the user tapped; drives the annotation menu. */
    val tapped: TappedAnnotation? = null,
    /** Annotation whose note is being edited. */
    val editingNoteId: Long? = null,
    /** Where the reader was before jumping away (progress bar, contents, search…). */
    val returnPoint: ReturnPoint? = null,
    /** Bumped on every user interaction; keeps the screen on while it changes. */
    val interactions: Int = 0,
    /** Whole days since the book was last read, when that is long enough to offer a recap (§22). */
    val recapAfterDays: Int? = null,
    /** The book's pages turn right to left (reported by the page once it has loaded). */
    val rightToLeft: Boolean = false,
    /** The web article being previewed (docs/feeds.md §8); null for a book and once it is saved. */
    val preview: ArticlePreview? = null,
    /** The preview can be saved to the library (a promoter is installed): shows 「收进书架」. */
    val canSaveToLibrary: Boolean = false,
    /** The preview is being saved to the library. */
    val savingToLibrary: Boolean = false,
    /** Saving the preview failed; the preview stays open. Cleared by [ReaderViewModel.dismissSaveError]. */
    val saveToLibraryFailed: Boolean = false,
    /** The preview was saved as a book; the screen reports it so navigation can switch to the book. */
    val savedAs: SavedArticle? = null,
)

/** A previewed article saved to the library as [bookId], read at [cfi]. */
data class SavedArticle(val bookId: Long, val cfi: String?)

/** A position to go back to: a collapsed CFI and the book fraction it is at. */
data class ReturnPoint(val cfi: String, val fraction: Float)

data class TappedAnnotation(val annotation: Annotation, val rect: PageRect)

enum class ReaderError { BOOK_MISSING, WEBVIEW_UNSUPPORTED, LOAD_FAILED, RENDERER_GONE, DOWNLOAD_FAILED }

/** Instructions for the page, applied by the screen through its `ReaderController`. */
sealed interface PageCommand {
    data class ReplaceAnnotations(val annotations: List<Annotation>) : PageCommand
    data class Show(val annotation: Annotation) : PageCommand
    data class Hide(val cfi: String) : PageCommand
    data class GoTo(val cfi: String) : PageCommand
    data class GoToHref(val href: String) : PageCommand
    data class GoToPercent(val fraction: Float) : PageCommand
    data object ClearSelection : PageCommand
    data object BookmarkHere : PageCommand
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = ReaderViewModel.Factory::class)
class ReaderViewModel @AssistedInject constructor(
    @Assisted openBookId: Long,
    @Assisted private val openAt: String?,
    /** A web article to preview instead of a book (docs/feeds.md §8); `openBookId` is then 0. */
    @Assisted private val preview: ArticlePreview?,
    private val books: BookRepository,
    private val annotationRepository: AnnotationRepository,
    private val settingsRepository: ReaderSettingsRepository,
    private val files: BookFileRegistry,
    private val comicBookSettings: ComicBookSettingsRepository,
    val webViewFactory: ReaderWebViewFactory,
    /** Reader pages prepared ahead of time (see [ReaderWebViewPool]). */
    val webViewPool: ReaderWebViewPool,
    /** Reading statistics (§14). */
    internal val readingTime: ReadingTimeTracker,
    /** Saves a previewed article to the library; absent until `data:feeds` provides it. */
    private val promoter: Optional<ArticlePreviewPromoter>,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        /**
         * [openAt] is a CFI to open at instead of the saved position (e.g. from the notes list).
         * With a [preview], [bookId] is 0 and the article is read without being a book yet.
         */
        fun create(bookId: Long, openAt: String?, preview: ArticlePreview?): ReaderViewModel
    }

    /** The open book; 0 while previewing an article, its new id once the article is saved. */
    private val currentBookId = MutableStateFlow(if (preview == null) openBookId else 0L)
    private val bookId: Long get() = currentBookId.value

    /** Nothing about a preview is stored: no progress, reading time or annotations. */
    private val previewing: Boolean get() = bookId == 0L

    private val _state = MutableStateFlow(
        ReaderUiState(preview = preview, canSaveToLibrary = preview != null && promoter.isPresent),
    )
    val state: StateFlow<ReaderUiState> = _state.asStateFlow()

    /**
     * Whether this is a web article, which reads in its own layout (scrolled, newspaper type,
     * its own typography: `ArticleTypography`). Null until the book is known, so the page is
     * never first laid out as a book and then switched.
     */
    private val isArticle: Flow<Boolean?> =
        if (preview != null) {
            flowOf(true)
        } else {
            _state.map { it.book?.isArticle ?: if (it.error != null) false else null }.distinctUntilChanged()
        }

    /** Null until known; the book settings for a book, the article settings for an article. */
    val settings: StateFlow<ReaderSettings?> = isArticle
        .flatMapLatest { article ->
            when (article) {
                null -> flowOf(null)
                true -> settingsRepository.articleSettings
                false -> settingsRepository.settings
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val annotations: StateFlow<List<Annotation>> = currentBookId
        .flatMapLatest { id -> if (id == 0L) flowOf(emptyList()) else annotationRepository.observeForBook(id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _commands = Channel<PageCommand>(Channel.UNLIMITED)
    val commands: Flow<PageCommand> = _commands.receiveAsFlow()

    private val _deletedMarks = Channel<List<Annotation>>(Channel.CONFLATED)

    /** Marks the reader just deleted, to offer bringing them back with [restoreMarks]. */
    val deletedMarks: Flow<List<Annotation>> = _deletedMarks.receiveAsFlow()

    private var registration: BookFileRegistry.Registration? = null

    init {
        open()
        if (!previewing) readingTime.start(bookId, viewModelScope)
        else preview?.let { readingTime.startArticle(it.url, viewModelScope) }
    }

    /** Retries opening after a failed cloud download. */
    fun retryOpen() {
        _state.update { it.copy(error = null) }
        open()
    }

    private fun open() {
        preview?.let { return openPreview(it) }
        viewModelScope.launch {
            val book = books.getBook(bookId)
            // A book synced from another device is downloaded on first open.
            val fileState = book?.let { books.ensureFile(it) }
            val file = book?.let { File(it.filePath) }
            when {
                fileState == BookFileState.DOWNLOAD_FAILED ->
                    _state.update { it.copy(error = ReaderError.DOWNLOAD_FAILED) }
                book == null || file?.exists() != true ->
                    _state.update { it.copy(error = ReaderError.BOOK_MISSING) }
                !webViewFactory.isSupported ->
                    _state.update { it.copy(book = book, error = ReaderError.WEBVIEW_UNSUPPORTED) }
                else -> {
                    val reg = files.register(file, book.format.primaryExtension)
                    registration = reg
                    _state.update {
                        it.copy(
                            book = book,
                            bookUrl = reg.url,
                            initialLocation = openAt ?: book.lastLocation,
                            // Only when resuming where they left off, not when jumping to a note.
                            recapAfterDays = if (openAt == null) RecapOffer.daysAway(book, System.currentTimeMillis()) else null,
                        )
                    }
                }
            }
        }
    }

    /** A preview reads the cached EPUB; it is not a row in the library. */
    private fun openPreview(preview: ArticlePreview) {
        val file = File(preview.filePath)
        val book = Book(
            id = 0L,
            title = preview.title,
            author = "",
            format = BookFormat.EPUB,
            filePath = preview.filePath,
            coverPath = null,
            fileHash = "",
            lastLocation = null,
            progress = 0f,
            createdAt = 0L,
            lastReadAt = null,
            isArticle = true,
        )
        when {
            !file.isFile -> _state.update { it.copy(error = ReaderError.BOOK_MISSING) }
            !webViewFactory.isSupported -> _state.update { it.copy(book = book, error = ReaderError.WEBVIEW_UNSUPPORTED) }
            else -> {
                val reg = files.register(file, BookFormat.EPUB.primaryExtension)
                registration = reg
                _state.update { it.copy(book = book, bookUrl = reg.url, initialLocation = openAt) }
            }
        }
    }

    fun onEvent(event: ReaderEvent) {
        readingTime.onEvent(event)
        if (event.isInteraction()) _state.update { it.copy(interactions = it.interactions + 1) }
        when (event) {
            is ReaderEvent.LoadEnd ->
                _state.update { it.copy(ready = true, error = null, rightToLeft = event.rightToLeft) }
            is ReaderEvent.LoadError -> _state.update { it.copy(error = ReaderError.LOAD_FAILED) }
            is ReaderEvent.TocLoaded -> _state.update { it.copy(toc = event.items) }
            is ReaderEvent.Relocated -> onRelocated(event)
            is ReaderEvent.Tap -> Unit // Handled by the screen, which owns the page controller.
            is ReaderEvent.PageTurnRequest -> Unit // Likewise (the page-curl frame).
            is ReaderEvent.SelectionEnd ->
                _state.update { it.copy(selection = event, tapped = null, chromeVisible = false) }
            ReaderEvent.SelectionCleared -> _state.update { it.copy(selection = null) }
            is ReaderEvent.AnnotationTap -> {
                val annotation = annotations.value.firstOrNull { it.id == event.id } ?: return
                _state.update { it.copy(tapped = TappedAnnotation(annotation, event.rect), chromeVisible = false) }
            }
            is ReaderEvent.BookmarkRequest -> onBookmarkRequest(event)
            is ReaderEvent.BookmarkState -> setBookmarkCfi(event.cfi)
            is ReaderEvent.TranslateRequest -> Unit // Answered through the bridge by ReaderTranslationViewModel.
            ReaderEvent.AnnotationsWanted -> viewModelScope.launch {
                // Wait for Room's first emission so a fresh page never gets an empty list.
                val id = bookId
                val list = if (id == 0L) emptyList() else annotationRepository.observeForBook(id).first()
                _commands.send(PageCommand.ReplaceAnnotations(list))
            }
            is ReaderEvent.TtsChapter -> _ttsChapters.tryEmit(event.chapterTitle)
            is ReaderEvent.TtsProgress -> onTtsProgress(event)
            // Handled by the screen's search and image viewer.
            is ReaderEvent.SearchHits, is ReaderEvent.SearchProgress, is ReaderEvent.SearchFailed,
            is ReaderEvent.ImageClick -> Unit
            // Handled by the screen's comment sheet (docs/ai-comments.md §12).
            is ReaderEvent.CommentsTap -> Unit
            is ReaderEvent.AutoScrollStopped -> _autoScrollStops.tryEmit(event)
            // Handled by HighlightRulesViewModel (docs/highlight-rules.md).
            is ReaderEvent.HighlightRulesStatus -> Unit
            // Handled by the screen's text rules (docs/text-rules.md).
            is ReaderEvent.TextRuleProblem -> Unit
        }
    }

    private fun ReaderEvent.isInteraction() = when (this) {
        is ReaderEvent.Relocated -> userAction
        is ReaderEvent.SelectionEnd, is ReaderEvent.AnnotationTap, is ReaderEvent.BookmarkRequest,
        is ReaderEvent.ImageClick, is ReaderEvent.CommentsTap -> true
        else -> false
    }

    // --- Read aloud (phase 3) ------------------------------------------------------------------

    private val _ttsChapters = MutableSharedFlow<String>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Chapter titles the read-aloud cursor enters; shown in the playback notification. */
    val ttsChapters: SharedFlow<String> = _ttsChapters.asSharedFlow()

    private val _autoScrollStops =
        MutableSharedFlow<ReaderEvent.AutoScrollStopped>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** foliate-js stopped auto reading's scrolling (docs/auto-read.md). */
    internal val autoScrollStops: SharedFlow<ReaderEvent.AutoScrollStopped> = _autoScrollStops.asSharedFlow()

    /** The speech cursor moved; save it, since a hidden page does not relocate. */
    private fun onTtsProgress(event: ReaderEvent.TtsProgress) {
        val position = Cfi.collapseToStart(event.cfi)
        _state.update { it.copy(initialLocation = position) }
        if (!previewing) books.saveListeningProgress(bookId, position, event.fraction)
    }

    private fun onRelocated(event: ReaderEvent.Relocated) {
        _state.update { it.copy(location = event) }
        if (event.userAction) {
            onReadOn()
            if (_state.value.recapAfterDays != null && recapReadOn.onPageTurn()) dismissRecap()
        }
        // Only real moves (page turns, jumps, user scrolling) are saved. Re-layouts after
        // a resize or style change report a shifted range; saving those drifts the position,
        // e.g. while the window shrinks during the exit transition.
        if (event.userAction) {
            val position = Cfi.collapseToStart(event.cfi)
            _state.update { it.copy(initialLocation = position) }
            when {
                previewing -> Unit
                // Twice a second while scrolling by itself, like the read-aloud cursor.
                readingTime.autoScrolling -> books.saveListeningProgress(bookId, position, event.fraction)
                else -> books.saveProgress(bookId, position, event.fraction)
            }
        }
    }

    /** The page was asked back to the whole page; foliate-js reports no new location for that. */
    fun onPdfZoomReset() {
        _state.update { state -> state.copy(location = state.location?.copy(pdfZoom = 1f)) }
    }

    // --- Selection ---------------------------------------------------------------------------

    /** Marks the current selection; re-marking an existing range restyles it. */
    fun markSelection(type: AnnotationType, color: HighlightColor) {
        val selection = _state.value.selection ?: return
        viewModelScope.launch {
            val bookId = ensureBook() ?: return@launch
            val annotation = annotationRepository.upsert(
                bookId = bookId,
                type = type,
                cfi = selection.cfi,
                text = selection.text,
                chapter = currentChapter(),
                color = color.hex,
                position = currentFraction(),
            )
            _commands.send(PageCommand.Show(annotation))
            clearSelection()
        }
    }

    /** Highlights the selection and opens the note editor for it. */
    fun noteOnSelection() {
        val selection = _state.value.selection ?: return
        viewModelScope.launch {
            val bookId = ensureBook() ?: return@launch
            val existing = annotations.value.firstOrNull { it.cfi == selection.cfi && it.type != AnnotationType.BOOKMARK }
            val annotation = existing ?: annotationRepository.upsert(
                bookId = bookId,
                type = AnnotationType.HIGHLIGHT,
                cfi = selection.cfi,
                text = selection.text,
                chapter = currentChapter(),
                color = HighlightColor.DEFAULT.hex,
                position = currentFraction(),
            ).also { _commands.send(PageCommand.Show(it)) }
            clearSelection()
            _state.update { it.copy(editingNoteId = annotation.id) }
        }
    }

    /** Removes the marks the current selection overlaps. */
    fun deleteMarksInSelection() {
        val ids = _state.value.selection?.annotationIds.orEmpty()
        viewModelScope.launch {
            val marks = ids.mapNotNull { id -> annotations.value.firstOrNull { it.id == id } }
            marks.forEach { delete(it) }
            clearSelection()
            if (marks.isNotEmpty()) _deletedMarks.send(marks)
        }
    }

    fun clearSelection() {
        _state.update { it.copy(selection = null) }
        _commands.trySend(PageCommand.ClearSelection)
    }

    // --- Existing annotations ------------------------------------------------------------------

    fun restyle(annotation: Annotation, type: AnnotationType, color: HighlightColor) {
        viewModelScope.launch {
            val updated = annotationRepository.restyle(annotation.id, type, color.hex) ?: return@launch
            // Hide first: a highlight→underline switch must not leave the old overlay behind.
            _commands.send(PageCommand.Hide(annotation.cfi))
            _commands.send(PageCommand.Show(updated))
            _state.update { it.copy(tapped = it.tapped?.copy(annotation = updated)) }
        }
    }

    fun deleteAnnotation(annotation: Annotation) {
        viewModelScope.launch {
            delete(annotation)
            _state.update { it.copy(tapped = null) }
            _deletedMarks.send(listOf(annotation))
        }
    }

    /** Undoes a deletion from [deletedMarks] and draws the marks on the page again. */
    fun restoreMarks(marks: List<Annotation>) {
        viewModelScope.launch {
            marks.forEach { mark -> annotationRepository.restore(mark)?.let { _commands.send(PageCommand.Show(it)) } }
        }
    }

    private suspend fun delete(annotation: Annotation) {
        annotationRepository.delete(annotation.id)
        _commands.send(PageCommand.Hide(annotation.cfi))
    }

    fun dismissTapped() = _state.update { it.copy(tapped = null) }

    fun editNote(annotation: Annotation) = _state.update { it.copy(tapped = null, editingNoteId = annotation.id) }

    fun saveNote(id: Long, note: String) {
        viewModelScope.launch {
            val updated = annotationRepository.setNote(id, note) ?: return@launch
            // Redraw so foliate-js picks up hasReaderNote.
            _commands.send(PageCommand.Show(updated))
            _state.update { it.copy(editingNoteId = null) }
        }
    }

    fun dismissNoteEditor() = _state.update { it.copy(editingNoteId = null) }

    /** Saves the note and tags from the annotation editor (docs/annotation-library.md). */
    fun saveNoteAndTags(id: Long, note: String, tags: List<String>) {
        viewModelScope.launch {
            val updated = annotationRepository.setNoteAndTags(id, note, tags) ?: return@launch
            // Redraw so foliate-js picks up hasReaderNote.
            _commands.send(PageCommand.Show(updated))
            _state.update { it.copy(editingNoteId = null) }
        }
    }

    // --- Bookmarks -----------------------------------------------------------------------------

    fun toggleBookmark() {
        val bookmarkCfi = _state.value.location?.bookmarkCfi
        if (bookmarkCfi == null) {
            _commands.trySend(PageCommand.BookmarkHere)
        } else {
            // foliate-js answers Hide with a remove request, which deletes the row.
            _commands.trySend(PageCommand.Hide(bookmarkCfi))
            setBookmarkCfi(null)
        }
    }

    private fun onBookmarkRequest(request: ReaderEvent.BookmarkRequest) {
        viewModelScope.launch {
            if (request.remove) {
                if (!previewing) annotationRepository.deleteBookmark(bookId, request.cfi)
                setBookmarkCfi(null)
            } else {
                val bookId = ensureBook() ?: return@launch
                val bookmark = annotationRepository.upsert(
                    bookId = bookId,
                    type = AnnotationType.BOOKMARK,
                    cfi = request.cfi,
                    text = request.excerpt,
                    chapter = currentChapter(),
                    color = HighlightColor.DEFAULT.hex,
                    position = request.fraction,
                )
                _commands.send(PageCommand.Show(bookmark))
                setBookmarkCfi(bookmark.cfi)
            }
        }
    }

    private fun setBookmarkCfi(cfi: String?) =
        _state.update { it.copy(location = it.location?.copy(bookmarkCfi = cfi)) }

    // --- Navigation ----------------------------------------------------------------------------

    /** Opens [cfi] (a note, a search hit, an AI citation) and hides the menu. */
    fun goTo(cfi: String) {
        rememberReturnPoint()
        _commands.trySend(PageCommand.GoTo(cfi))
        _state.update { it.copy(chromeVisible = false) }
    }

    /** Opens a chapter from the contents and hides the menu. */
    fun goToHref(href: String) {
        rememberReturnPoint()
        _commands.trySend(PageCommand.GoToHref(href))
        _state.update { it.copy(chromeVisible = false) }
    }

    /** Seeks with the progress bar; the menu stays open. */
    fun goToPercent(fraction: Float) {
        rememberReturnPoint()
        _commands.trySend(PageCommand.GoToPercent(fraction))
    }

    // --- Return after a jump -------------------------------------------------------------------

    private val returnPoints = ReturnPointTracker()

    /** Keeps the position before the first of a series of jumps; later jumps keep it. */
    private fun rememberReturnPoint() {
        val here = _state.value.location
        val point = returnPoints.onJump(here?.let { ReturnPoint(Cfi.collapseToStart(it.cfi), it.fraction) })
        _state.update { it.copy(returnPoint = point) }
    }

    /** A real move: once the jump has landed, reading on forgets the return point. */
    private fun onReadOn() {
        if (returnPoints.onUserMove()) _state.update { it.copy(returnPoint = null) }
    }

    fun returnToPoint() {
        val point = _state.value.returnPoint ?: return
        returnPoints.onReturn()
        _commands.trySend(PageCommand.GoTo(point.cfi))
        _state.update { it.copy(returnPoint = null) }
    }

    private val recapReadOn = RecapOffer.ReadOnCounter()

    /** The recap offer was used or turned down, or the reader read on. */
    fun dismissRecap() = _state.update { it.copy(recapAfterDays = null) }

    fun dismissReturnPoint() {
        returnPoints.clear()
        _state.update { it.copy(returnPoint = null) }
    }

    fun onRendererGone() = _state.update { it.copy(ready = false, error = ReaderError.RENDERER_GONE) }

    /** Called when the screen builds a fresh WebView after a crash. */
    fun onReload() = _state.update { it.copy(ready = false, error = null) }

    fun setChromeVisible(visible: Boolean) =
        _state.update { it.copy(chromeVisible = visible, interactions = it.interactions + 1) }
            .also { readingTime.onInteraction() }

    fun updateSettings(transform: (ReaderSettings) -> ReaderSettings) {
        val article = preview != null || _state.value.book?.isArticle == true
        viewModelScope.launch {
            if (article) settingsRepository.updateArticle(transform) else settingsRepository.update(transform)
        }
    }

    private fun currentChapter() = _state.value.location?.chapterTitle.orEmpty()

    private fun currentFraction() = _state.value.location?.fraction ?: 0f

    /** PDF only: read this book in the comic reader from now on; the route switches readers. */
    fun readAsComic() {
        if (previewing) return
        viewModelScope.launch { comicBookSettings.setPdfAsComic(bookId, true) }
    }

    // --- Article preview (docs/feeds.md §8) ------------------------------------------------------

    private var promotion: Deferred<Long?>? = null

    /** 「收进书架」: saves the previewed article as a book. */
    fun saveToLibrary() {
        viewModelScope.launch { ensureBook() }
    }

    fun dismissSaveError() = _state.update { it.copy(saveToLibraryFailed = false) }

    /**
     * The book to write an annotation to: the open book, or the previewed article saved to the
     * library first. The saved EPUB has the same text, so the annotation's CFI carries over.
     * Null when saving failed; the preview then stays open and the screen shows the error.
     */
    private suspend fun ensureBook(): Long? {
        if (!previewing) return bookId
        val article = preview ?: return null
        val pending = promotion ?: viewModelScope.async { promote(article) }.also { promotion = it }
        return pending.await()
    }

    private suspend fun promote(article: ArticlePreview): Long? {
        _state.update { it.copy(savingToLibrary = true, saveToLibraryFailed = false) }
        val id = try {
            promoter.orElse(null)?.promote(article)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        promotion = null
        if (id == null || id == 0L) {
            _state.update { it.copy(savingToLibrary = false, saveToLibraryFailed = true) }
            return null
        }
        // From here on this reader is the book: progress and annotations go to it.
        currentBookId.value = id
        readingTime.attachBook(id)
        val book = books.getBook(id)
        val here = _state.value.location
        val position = here?.let { Cfi.collapseToStart(it.cfi) } ?: _state.value.initialLocation
        if (position != null) books.saveProgress(id, position, here?.fraction ?: 0f)
        _state.update {
            it.copy(
                book = book ?: it.book?.copy(id = id),
                preview = null,
                canSaveToLibrary = false,
                savingToLibrary = false,
                savedAs = SavedArticle(id, position),
            )
        }
        return id
    }

    override fun onCleared() {
        readingTime.stop()
        registration?.let(files::unregister)
    }
}
