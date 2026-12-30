package com.zenread.feature.reader

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.zenread.core.database.BookEntity
import com.zenread.core.database.ZenReadDatabase
import com.zenread.core.datastore.PdfBookRepository
import com.zenread.core.datastore.ReaderSettingsRepository
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.ArticlePreview
import com.zenread.core.model.ArticlePreviewPromoter
import com.zenread.core.model.HighlightColor
import com.zenread.data.library.AnnotationRepository
import com.zenread.data.library.BookRepository
import com.zenread.data.library.ComicBookSettingsRepository
import com.zenread.data.stats.ReadingStatsRepository
import com.zenread.feature.reader.stats.ReadingTimeTracker
import com.zenread.reader.engine.BookFileRegistry
import com.zenread.reader.engine.PageRect
import com.zenread.reader.engine.ReaderEvent
import com.zenread.reader.engine.ReaderWebViewFactory
import com.zenread.reader.engine.ReaderWebViewPool
import java.io.File
import java.time.Clock
import java.util.Optional
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The reader's article preview (docs/feeds.md §8), against a real in-memory library. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReaderViewModelPreviewTest {
    private val direct = Executor { it.run() }
    private lateinit var db: ZenReadDatabase
    private lateinit var appScope: CoroutineScope
    private lateinit var books: BookRepository
    private lateinit var annotations: AnnotationRepository
    private lateinit var preview: ArticlePreview

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ZenReadDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        books = BookRepository(db.bookDao(), appScope, Dispatchers.Unconfined, Optional.empty(), PdfBookRepository(ApplicationProvider.getApplicationContext()))
        annotations = AnnotationRepository(db.annotationDao(), db.tagDao(), Dispatchers.Unconfined)
        val file = File.createTempFile("article", ".epub").apply { writeText("epub") }
        preview = ArticlePreview(url = "https://example.com/a", filePath = file.path, title = "An article")
    }

    @After
    fun tearDown() {
        appScope.cancel()
        db.close()
        Dispatchers.resetMain()
    }

    private fun viewModel(promoter: ArticlePreviewPromoter?): ReaderViewModel {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val stats = ReadingStatsRepository(db.readingStatsDao(), Clock.systemUTC(), appScope, Dispatchers.Unconfined)
        val registry = BookFileRegistry()
        val factory = ReaderWebViewFactory(registry)
        return ReaderViewModel(
            openBookId = 0L,
            openAt = null,
            preview = preview,
            books = books,
            annotationRepository = annotations,
            settingsRepository = ReaderSettingsRepository(context),
            files = registry,
            comicBookSettings = ComicBookSettingsRepository(db.comicBookSettingsDao()),
            webViewFactory = factory,
            webViewPool = ReaderWebViewPool(context, factory),
            readingTime = ReadingTimeTracker(stats) { flowOf(false) },
            promoter = Optional.ofNullable(promoter),
        )
    }

    /** Saves the article as a real book row, like `data:feeds` would. */
    private inner class FakePromoter(private val fail: Boolean = false) : ArticlePreviewPromoter {
        var calls = 0
        override suspend fun promote(preview: ArticlePreview): Long? {
            calls++
            if (fail) return null
            return db.bookDao().insert(
                BookEntity(
                    title = preview.title, author = "", format = "EPUB", filePath = preview.filePath, coverPath = null,
                    fileHash = "hash", lastLocation = null, progress = 0f, createdAt = 1, lastReadAt = null,
                ),
            )
        }
    }

    private fun relocate(vm: ReaderViewModel, cfi: String, fraction: Float) = vm.onEvent(
        ReaderEvent.Relocated(
            cfi = cfi, fraction = fraction, chapterTitle = "One", chapterHref = "one.xhtml",
            chapterPage = 1, chapterPages = 3, section = 1, sections = 1, userAction = true,
        ),
    )

    private fun select(vm: ReaderViewModel, cfi: String) =
        vm.onEvent(ReaderEvent.SelectionEnd(cfi, "quoted text", PageRect(0f, 0f, 1f, 1f), emptyList()))

    @Test
    fun previewSavesNoProgressAndNoReadingTime() = runBlocking {
        val existing = db.bookDao().insert(
            BookEntity(
                title = "Other", author = "", format = "EPUB", filePath = "/x", coverPath = null,
                fileHash = "h", lastLocation = null, progress = 0f, createdAt = 1, lastReadAt = null,
            ),
        )
        val vm = viewModel(FakePromoter())
        vm.readingTime.setForeground(true)
        relocate(vm, "epubcfi(/6/2!/4/2,/1:0,/1:10)", 0.5f)
        vm.onEvent(ReaderEvent.TtsProgress("epubcfi(/6/2!/4/2/1:4)", 0.6f))

        val state = vm.state.value
        assertEquals(preview, state.preview)
        assertEquals("An article", state.book?.title)
        assertTrue("save button offered", state.canSaveToLibrary)
        // Nothing was written to books: no book became read.
        assertNull(db.bookDao().get(existing)?.lastLocation)
        assertEquals(listOf(existing), books.observeBooks().first().map { it.id })
        assertTrue(vm.annotations.value.isEmpty())
        vm.readingTime.stop()
        // Reading time is kept by the article's URL, not given to any book.
        assertTrue(db.readingStatsDao().sessions().all { it.bookId == null && it.articleUrl == preview.url })
    }

    @Test
    fun highlightInPreviewSavesTheArticleAndWritesTheMarkToTheNewBook() = runBlocking {
        val promoter = FakePromoter()
        val vm = viewModel(promoter)
        relocate(vm, "epubcfi(/6/2!/4/2,/1:0,/1:10)", 0.25f)
        select(vm, "epubcfi(/6/2!/4/2,/1:3,/1:9)")

        vm.markSelection(AnnotationType.HIGHLIGHT, HighlightColor.DEFAULT)

        assertEquals(1, promoter.calls)
        val saved = vm.state.value.savedAs
        assertNotNull(saved)
        saved!!
        assertEquals("epubcfi(/6/2!/4/2/1:0)", saved.cfi)
        val marks = annotations.observeForBook(saved.bookId).first()
        assertEquals(1, marks.size)
        assertEquals("epubcfi(/6/2!/4/2,/1:3,/1:9)", marks.single().cfi)
        assertEquals(AnnotationType.HIGHLIGHT, marks.single().type)
        // The reader is now the book: preview gone, progress saved to it.
        assertNull(vm.state.value.preview)
        assertEquals(saved.bookId, vm.state.value.book?.id)
        assertEquals("epubcfi(/6/2!/4/2/1:0)", db.bookDao().get(saved.bookId)?.lastLocation)

        // A second mark does not save the article again.
        select(vm, "epubcfi(/6/2!/4/2,/1:12,/1:20)")
        vm.markSelection(AnnotationType.UNDERLINE, HighlightColor.DEFAULT)
        assertEquals(1, promoter.calls)
        assertEquals(2, annotations.observeForBook(saved.bookId).first().size)
    }

    @Test
    fun bookmarkInPreviewSavesTheArticleFirst() = runBlocking {
        val promoter = FakePromoter()
        val vm = viewModel(promoter)
        vm.onEvent(ReaderEvent.BookmarkRequest(remove = false, cfi = "epubcfi(/6/2!/4/2/1:0)", excerpt = "x", fraction = 0f))

        val bookId = vm.state.value.savedAs!!.bookId
        val marks = annotations.observeForBook(bookId).first()
        assertEquals(AnnotationType.BOOKMARK, marks.single().type)
        assertEquals(1, promoter.calls)
    }

    @Test
    fun failedSaveKeepsThePreviewAndWritesNothing() = runBlocking {
        val promoter = FakePromoter(fail = true)
        val vm = viewModel(promoter)
        select(vm, "epubcfi(/6/2!/4/2,/1:3,/1:9)")

        vm.markSelection(AnnotationType.HIGHLIGHT, HighlightColor.DEFAULT)

        val state = vm.state.value
        assertTrue(state.saveToLibraryFailed)
        assertFalse(state.savingToLibrary)
        assertEquals(preview, state.preview)
        assertNull(state.savedAs)
        assertTrue(books.observeBooks().first().isEmpty())
        assertTrue(vm.annotations.value.isEmpty())

        // The error is dismissed; trying again calls the promoter again.
        vm.dismissSaveError()
        vm.saveToLibrary()
        assertEquals(2, promoter.calls)
    }

    @Test
    fun withoutAPromoterThereIsNoSaveButton() {
        val vm = viewModel(promoter = null)
        assertFalse(vm.state.value.canSaveToLibrary)
        assertEquals(preview, vm.state.value.preview)
    }
}
