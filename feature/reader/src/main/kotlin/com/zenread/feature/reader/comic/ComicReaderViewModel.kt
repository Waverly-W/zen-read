package com.zenread.feature.reader.comic

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.datastore.ComicSettingsRepository
import com.zenread.core.datastore.ReaderSettingsRepository
import com.zenread.core.model.Annotation
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.core.model.ComicBookSettings
import com.zenread.core.model.ComicDoublePage
import com.zenread.core.model.ComicReadingMode
import com.zenread.core.model.ComicScaleType
import com.zenread.core.model.ComicSettings
import com.zenread.core.model.EffectiveComicSettings
import com.zenread.core.model.HighlightColor
import com.zenread.core.model.PageTurnSpeed
import com.zenread.core.model.ReaderSettings
import com.zenread.core.model.effective
import com.zenread.data.library.AnnotationRepository
import com.zenread.data.library.BookFileState
import com.zenread.data.library.BookRepository
import com.zenread.data.library.ComicBookSettingsRepository
import com.zenread.feature.reader.R
import com.zenread.feature.reader.ReaderError
import com.zenread.feature.reader.ReturnPoint
import com.zenread.feature.reader.ReturnPointTracker
import com.zenread.feature.reader.stats.ReadingTimeTracker
import com.zenread.reader.comic.ComicModeDetector
import com.zenread.reader.comic.ComicPageSizes
import com.zenread.reader.comic.readSize
import com.zenread.reader.comic.ComicSource
import com.zenread.reader.comic.PageSize
import com.zenread.reader.comic.PdfComicSource
import com.zenread.reader.comic.ZipComicSource
import com.zenread.reader.comic.locationOf
import com.zenread.reader.comic.resolve
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ComicReaderUiState(
    val book: Book? = null,
    val error: ReaderError? = null,
    /** True once the archive is open and the first page can be shown. */
    val ready: Boolean = false,
    val pageCount: Int = 0,
    /** The page the reader is on (0-based); before any move, the page it opened at. */
    val page: Int = 0,
    /**
     * Webtoon only: how far into [page] the top of the screen was when [page] was set, 0–100.
     * The live offset while scrolling is [ComicReaderViewModel.currentOffset].
     */
    val offset: Float = 0f,
    val chromeVisible: Boolean = false,
    /** Where the reader was before jumping with the progress bar. */
    val returnPoint: ReturnPoint? = null,
    /** Bumped on user interaction; keeps the screen on while it changes. */
    val interactions: Int = 0,
)

/** Moves the screen applies to the viewer it shows. */
sealed interface ComicCommand {
    data class GoTo(val page: Int, val offset: Float = 0f) : ComicCommand
}

/**
 * The native comic reader (docs/comic-reader.md §9–§11): opens the CBZ, combines the global and
 * per-book settings with the detected reading mode, and saves progress, bookmarks and reading
 * statistics in the same formats as the WebView reader.
 */
@HiltViewModel(assistedFactory = ComicReaderViewModel.Factory::class)
class ComicReaderViewModel @AssistedInject constructor(
    @Assisted private val bookId: Long,
    @Assisted private val openAt: String?,
    @param:ApplicationContext private val context: Context,
    private val books: BookRepository,
    private val annotationRepository: AnnotationRepository,
    private val readerSettingsRepository: ReaderSettingsRepository,
    private val comicSettingsRepository: ComicSettingsRepository,
    private val bookSettingsRepository: ComicBookSettingsRepository,
    /** Reading statistics (§9.4). */
    internal val readingTime: ReadingTimeTracker,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        /** [openAt] is a location to open at instead of the saved position (e.g. a bookmark). */
        fun create(bookId: Long, openAt: String?): ComicReaderViewModel
    }

    private val _state = MutableStateFlow(ComicReaderUiState())
    val state: StateFlow<ComicReaderUiState> = _state.asStateFlow()

    private val lock = Any()
    private var cleared = false
    private var openSource: ComicSource? = null

    private val _source = MutableStateFlow<ComicSource?>(null)

    /** The open comic; null until it is ready. Closed when the ViewModel is. */
    val source: StateFlow<ComicSource?> = _source.asStateFlow()

    private val _sizes = MutableStateFlow<List<PageSize?>>(emptyList())

    /** Page sizes as they become known (§5.2). */
    val sizes: StateFlow<List<PageSize?>> = _sizes.asStateFlow()

    /** Sizes of the pages mode detection samples, read before the first page shows. */
    private val sampleSizes = MutableStateFlow<Map<Int, PageSize>>(emptyMap())

    /** Volume keys, keep-screen-on and the page-turn speed come from the general reader settings (§7). */
    val readerSettings: StateFlow<ReaderSettings?> = readerSettingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val globalSettings: StateFlow<ComicSettings?> = comicSettingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val bookSettings: StateFlow<ComicBookSettings?> = bookSettingsRepository.observe(bookId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * What the reader uses: the book's overrides, else the detected mode (recomputed as sizes
     * arrive; ignored once the user picked a mode for the book), else the global defaults.
     */
    val settings: StateFlow<EffectiveComicSettings?> =
        combine(globalSettings, bookSettings, _source, _sizes, sampleSizes) { global, book, source, sizes, samples ->
            if (global == null || book == null || source == null) return@combine null
            val detected = ComicModeDetector.detect(
                info = source.comicInfo,
                sizes = { index -> sizes.getOrNull(index) ?: samples[index] },
                pageCount = source.pages.size,
                default = global.readingMode,
            )
            effective(global, book, detected)
        }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val annotations: StateFlow<List<Annotation>> = annotationRepository.observeForBook(bookId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The bookmark on the current page, also when it was written in the old location format. */
    val currentBookmark: StateFlow<Annotation?> = run {
        // Bookmark locations are resolved once per change of the annotations (each resolve walks
        // every page name), not on every page turn; a page turn is then a map lookup.
        val bookmarkPages = combine(annotations, _source) { list, source ->
            source?.let { src ->
                val pages = HashMap<String, Int>()
                for (mark in list) {
                    if (mark.type == AnnotationType.BOOKMARK) pages.getOrPut(mark.cfi) { src.resolve(mark.cfi).page }
                }
                list to pages
            }
        }
        combine(bookmarkPages, _state.map { it.page }.distinctUntilChanged()) { resolved, page ->
            resolved?.let { (list, pages) -> ComicReading.bookmarkOn(page, list) { cfi -> pages.getValue(cfi) } }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    }

    private val _commands = Channel<ComicCommand>(Channel.UNLIMITED)
    val commands: Flow<ComicCommand> = _commands.receiveAsFlow()

    init {
        open()
        readingTime.start(bookId, viewModelScope)
    }

    /** Retries opening after a failed cloud download. */
    fun retryOpen() {
        _state.update { it.copy(error = null) }
        open()
    }

    private fun open() {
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
                else -> openComic(book, file)
            }
        }
    }

    private suspend fun openComic(book: Book, file: File) {
        val source = withContext(Dispatchers.IO) {
            val opened: ComicSource? = try {
                if (book.format == BookFormat.PDF) {
                    PdfComicSource(file, context.cacheDir, key = book.fileHash)
                } else {
                    ZipComicSource(file, context.cacheDir, key = book.fileHash)
                }
            } catch (e: Exception) {
                // Includes SecurityException for an encrypted PDF.
                null
            }
            // Hand it over under the lock, so onCleared closes it even if it runs meanwhile.
            synchronized(lock) {
                if (cleared || opened == null || opened.pages.isEmpty()) {
                    opened?.close()
                    null
                } else {
                    openSource = opened
                    opened
                }
            }
        }
        if (source == null) {
            // Not a ZIP (or a PDF the system renderer cannot open), or no pages in it.
            _state.update { it.copy(book = book, error = ReaderError.LOAD_FAILED) }
            return
        }
        val start = source.resolve(openAt ?: book.lastLocation)
        sampleSizes.value = readSamples(source)
        val pageSizes = ComicPageSizes(source, context.cacheDir, book.fileHash)
        viewModelScope.launch { pageSizes.sizes.collect { _sizes.value = it } }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                pageSizes.load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Sizes are an optimisation; pages still show without them.
            }
        }
        _state.update {
            it.copy(
                book = book,
                ready = true,
                pageCount = source.pages.size,
                page = start.page,
                offset = start.offset ?: 0f,
            )
        }
        webtoonOffset = start.offset ?: 0f
        _source.value = source
    }

    /**
     * Reads the sizes of the pages [ComicModeDetector] samples, so the reading mode is settled
     * before the first page shows instead of switching once all sizes are known.
     */
    private suspend fun readSamples(source: ComicSource): Map<Int, PageSize> {
        if (source.comicInfo?.rightToLeft == true) return emptyMap()
        val count = source.pages.size
        val indices = ComicModeDetector.SAMPLES.map { (count * it).toInt().coerceIn(0, count - 1) }.distinct()
        return withContext(Dispatchers.IO) {
            indices.mapNotNull { index ->
                val size = try {
                    source.readSize(source.pages[index])
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                size?.let { index to it }
            }.toMap()
        }
    }

    // --- Moves and progress (§9.2, §9.4) --------------------------------------------------------

    /** The paged viewer came to rest on [page] after a swipe, tap, key or jump. */
    fun onPageChange(page: Int) {
        val source = _source.value ?: return
        webtoonOffset = 0f
        _state.update { it.copy(page = page, offset = 0f, interactions = it.interactions + 1) }
        onReadOn()
        val count = source.pages.size
        books.saveProgress(bookId, source.locationOf(page), ComicReading.fraction(page, count))
        readingTime.onPageMove(source.locationOf(page), ComicReading.statsFraction(page, count), page + 1, count, 0, 0)
    }

    private val scrollInteractions = Throttle(WEBTOON_INTERACTION_MS, SystemClock::elapsedRealtime)
    private var pendingSave: Job? = null
    private var pendingPosition: Pair<Int, Float>? = null

    /**
     * The live offset (%) into the current page. The webtoon viewer reports it nearly every scroll
     * frame, so it is kept out of [state]: publishing it there would recompose the whole reader
     * screen per frame. [ComicReaderUiState.offset] is only refreshed when the page changes.
     */
    private var webtoonOffset = 0f

    /** The current offset into [ComicReaderUiState.page], for creating a webtoon state there. */
    fun currentOffset(): Float = webtoonOffset

    /** The webtoon viewer scrolled to [offset] % into [page]; saved once scrolling pauses. */
    fun onWebtoonPosition(page: Int, offset: Float) {
        val source = _source.value ?: return
        val pageChanged = page != _state.value.page
        webtoonOffset = offset
        onReadOn()
        val count = source.pages.size
        if (pageChanged) {
            // The key has no offset: scrolling within a page is not a page turn.
            readingTime.onPageMove(source.locationOf(page), ComicReading.statsFraction(page, count), page + 1, count, 0, 0)
            scrollInteractions.reset()
            scrollInteractions.tryPass()
            _state.update { it.copy(page = page, offset = offset, interactions = it.interactions + 1) }
        } else if (scrollInteractions.tryPass()) {
            // A long strip can take minutes; keep the reading timer from stopping.
            readingTime.onInteraction()
            _state.update { it.copy(interactions = it.interactions + 1) }
        }
        pendingPosition = page to offset
        pendingSave?.cancel()
        pendingSave = viewModelScope.launch {
            delay(WEBTOON_SAVE_DELAY_MS)
            flushProgress()
        }
    }

    /** Saves a webtoon position still waiting for its debounce (leaving, going to background). */
    fun flushProgress() {
        pendingSave?.cancel()
        pendingSave = null
        val (page, offset) = pendingPosition ?: return
        pendingPosition = null
        val source = _source.value ?: return
        books.saveProgress(bookId, source.locationOf(page, offset), ComicReading.fraction(page, source.pages.size))
    }

    // --- Jumps -------------------------------------------------------------------------------

    private val returnPoints = ReturnPointTracker()

    /** Seeks with the progress bar; the menu stays open. */
    fun seekTo(fraction: Float) {
        val count = _state.value.pageCount
        val page = ComicReading.pageAt(fraction, count)
        if (page == _state.value.page) return
        rememberReturnPoint()
        _commands.trySend(ComicCommand.GoTo(page))
    }

    private fun rememberReturnPoint() {
        val source = _source.value ?: return
        val s = _state.value
        val here = ReturnPoint(
            cfi = source.locationOf(s.page, webtoonOffset.takeIf { it > 0f }),
            fraction = ComicReading.fraction(s.page, s.pageCount),
        )
        _state.update { it.copy(returnPoint = returnPoints.onJump(here)) }
    }

    /** A real move: once the jump has landed, reading on forgets the return point. */
    private fun onReadOn() {
        if (returnPoints.onUserMove()) _state.update { it.copy(returnPoint = null) }
    }

    fun returnToPoint() {
        val point = _state.value.returnPoint ?: return
        val source = _source.value ?: return
        returnPoints.onReturn()
        val target = source.resolve(point.cfi)
        _commands.trySend(ComicCommand.GoTo(target.page, target.offset ?: 0f))
        _state.update { it.copy(returnPoint = null) }
    }

    fun dismissReturnPoint() {
        returnPoints.clear()
        _state.update { it.copy(returnPoint = null) }
    }

    // --- Bookmarks (§9.3) -------------------------------------------------------------------------

    private var bookmarkJob: Job? = null

    /** Bookmarks the current page, or removes its bookmark (whatever format it was saved in). */
    fun toggleBookmark() {
        val source = _source.value ?: return
        if (bookmarkJob?.isActive == true) return
        val existing = currentBookmark.value
        val page = _state.value.page
        bookmarkJob = viewModelScope.launch {
            if (existing != null) {
                annotationRepository.delete(existing.id)
            } else {
                annotationRepository.upsert(
                    bookId = bookId,
                    type = AnnotationType.BOOKMARK,
                    cfi = source.locationOf(page),
                    text = "",
                    chapter = context.getString(R.string.comic_page_label, page + 1),
                    color = HighlightColor.DEFAULT.hex,
                    position = ComicReading.fraction(page, source.pages.size),
                )
            }
        }
        readingTime.onInteraction()
    }

    // --- Settings (§7) --------------------------------------------------------------------------

    /** Reading mode for this book only. */
    fun setReadingMode(mode: ComicReadingMode) = updateBook { it.copy(readingMode = mode) }

    /** Page fit for this book only. */
    fun setScaleType(scale: ComicScaleType) = updateBook { it.copy(scaleType = scale) }

    /** Double page (§6) for this book only. */
    fun setDoublePage(doublePage: ComicDoublePage) = updateBook { it.copy(doublePage = doublePage) }

    /** 「错位」: shifts this book's page pairs by one page (§6). */
    fun setSpreadOffset(offset: Int) = updateBook { it.copy(spreadOffset = offset) }

    private fun updateBook(transform: (ComicBookSettings) -> ComicBookSettings) {
        viewModelScope.launch { bookSettingsRepository.update(bookId, transform) }
    }

    /** Settings that have no per-book value (tap zones, background, webtoon gap, hints). */
    fun updateGlobal(transform: (ComicSettings) -> ComicSettings) {
        viewModelScope.launch { comicSettingsRepository.update(transform) }
    }

    /** The page-turn speed is shared with the book reader. */
    fun setTurnSpeed(speed: PageTurnSpeed) {
        viewModelScope.launch { readerSettingsRepository.update { it.copy(pageTurnSpeed = speed) } }
    }

    /** 「设为默认」: this book's reading mode, page fit and double page become the defaults for all comics. */
    fun setAsDefault() {
        val current = settings.value ?: return
        updateGlobal { it.copy(readingMode = current.readingMode, scaleType = current.scaleType, doublePage = current.doublePage) }
    }

    /** PDF only: open this book in the PDF reader from now on; the route switches readers. */
    fun openAsPdf() {
        flushProgress()
        viewModelScope.launch { bookSettingsRepository.setPdfAsComic(bookId, false) }
    }

    /** 「恢复默认」: forget this book's own settings. */
    fun resetBookSettings() {
        viewModelScope.launch { bookSettingsRepository.clear(bookId) }
    }

    // --- Menu ----------------------------------------------------------------------------------

    fun setChromeVisible(visible: Boolean) {
        _state.update { it.copy(chromeVisible = visible, interactions = it.interactions + 1) }
        readingTime.onInteraction()
    }

    /** A tap or key that did not move (e.g. "next" on the last page); still counts as reading. */
    fun onInteraction() {
        _state.update { it.copy(interactions = it.interactions + 1) }
        readingTime.onInteraction()
    }

    override fun onCleared() {
        flushProgress()
        readingTime.stop()
        synchronized(lock) {
            cleared = true
            openSource?.close()
            openSource = null
        }
    }

    private companion object {
        /** Webtoon positions are saved once scrolling has paused this long (§9.2). */
        const val WEBTOON_SAVE_DELAY_MS = 500L

        /** At most one reading-timer interaction per this while scrolling within a page (§9.4). */
        const val WEBTOON_INTERACTION_MS = 30_000L
    }
}
