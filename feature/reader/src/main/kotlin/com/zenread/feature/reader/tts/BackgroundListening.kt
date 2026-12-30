package com.zenread.feature.reader.tts

import android.content.Context
import android.util.Log
import android.view.View
import android.webkit.WebView
import com.zenread.core.datastore.ReaderSettingsRepository
import com.zenread.core.datastore.TextRulesRepository
import com.zenread.core.model.Book
import com.zenread.core.model.ReaderSettings
import com.zenread.core.model.ReadingTheme
import com.zenread.core.model.TextRule
import com.zenread.core.model.TextRules
import com.zenread.data.library.BookRepository
import com.zenread.data.tts.TtsPlaybackController
import com.zenread.data.tts.TtsTextSource
import com.zenread.feature.reader.stats.ReadingTimeTracker
import com.zenread.reader.engine.BookFileRegistry
import com.zenread.reader.engine.Cfi
import com.zenread.reader.engine.ReaderBridge
import com.zenread.reader.engine.ReaderController
import com.zenread.reader.engine.ReaderEvent
import com.zenread.reader.engine.ReaderOrigin
import com.zenread.reader.engine.ReaderStyle
import com.zenread.reader.engine.ReaderWebViewFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps read-aloud going after the reader closes (ARCHITECTURE.md §17).
 *
 * The speech cursor lives in a foliate-js page, so when the reader goes away while it is
 * reading a book aloud, [takeOver] opens the same book in a page of its own: a WebView that is
 * never shown, laid out at a fixed size like `BookTextExtractor`'s. The session is detached
 * from the reader's page and attached to this one at the sentence being read, the same way a
 * configuration change moves it. [release] moves it back when the reader opens the book again.
 *
 * While it holds the session it does what the reader would: saves the position, passes chapter
 * titles to the notification and counts listening time. It closes itself when the session
 * ends or moves to another book. Main thread only.
 */
@Singleton
class BackgroundListening @Inject constructor(
    @ApplicationContext private val context: Context,
    private val factory: ReaderWebViewFactory,
    private val files: BookFileRegistry,
    private val books: BookRepository,
    private val controller: TtsPlaybackController,
    private val trackers: Provider<ReadingTimeTracker>,
    readerSettings: ReaderSettingsRepository,
    textRulesRepository: TextRulesRepository,
) {
    private val scope = MainScope()
    private var page: Page? = null

    /**
     * The reader's current settings, so the background page reads what the reader showed (e.g.
     * with Simplified↔Traditional conversion on, §24). Kept up to date because [takeOver] runs
     * synchronously while the reader is being disposed.
     */
    private var settings = ReaderSettings()

    /** The rules for the text (docs/text-rules.md), so listening goes on hearing what the page showed. */
    private var textRules = emptyList<TextRule>()

    private class Page(
        val bookId: Long,
        val webView: WebView,
        val registration: BookFileRegistry.Registration,
        val controller: ReaderController,
        val source: WebViewTtsSource,
        val tracker: ReadingTimeTracker,
        val scope: CoroutineScope,
    )

    init {
        scope.launch { readerSettings.settings.collect { settings = it } }
        scope.launch { textRulesRepository.rules.collect { textRules = it } }
        scope.launch {
            controller.state.collect { state ->
                val open = page ?: return@collect
                if (!state.active || state.book?.bookId != open.bookId) close()
            }
        }
    }

    /** True while the session of [bookId] is read from the background page. */
    fun isHolding(bookId: Long): Boolean = page?.bookId == bookId

    /**
     * The reader of [book] is closing and [from] is its page's source. If that book is being
     * read aloud (playing or paused), moves the session to a background page and returns true;
     * otherwise returns false and the caller ends the session as before.
     */
    fun takeOver(book: Book, from: TtsTextSource): Boolean {
        if (!controller.isReading(book.id) || !factory.isSupported) return false
        val file = File(book.filePath)
        if (!file.isFile) return false
        close()
        controller.detach(from, resumable = true, timeoutMs = HANDOVER_TIMEOUT_MS)
        val opened = runCatching { open(book, file) }
            .onFailure { Log.w(TAG, "Could not open the background page", it) }
            .getOrNull()
        if (opened == null) {
            controller.stop()
            return true
        }
        page = opened
        controller.attach(opened.source)
        return true
    }

    /**
     * The reader opened [bookId]: hand the session back. The reader's page attaches when it is
     * ready (within [HANDOVER_TIMEOUT_MS]), exactly as after a configuration change.
     */
    fun release(bookId: Long) {
        val open = page ?: return
        if (open.bookId != bookId) return
        controller.detach(open.source, resumable = true, timeoutMs = HANDOVER_TIMEOUT_MS)
        close()
    }

    private fun open(book: Book, file: File): Page {
        val pageScope = CoroutineScope(scope.coroutineContext + Job(scope.coroutineContext[Job]))
        val registration = files.register(file, book.format.primaryExtension)
        val webView = factory.create(context) {
            Log.w(TAG, "Background page renderer gone")
            if (page?.bookId == book.id) {
                close()
                controller.stop()
            }
        }
        val pageController = ReaderController(webView)
        val source = WebViewTtsSource(book.id, pageController)
        val tracker = trackers.get()
        ReaderBridge(pageScope) { name, args ->
            when (val event = ReaderEvent.parse(name, args)) {
                // Nothing is drawn: keep the cursor moving without layout.
                is ReaderEvent.LoadEnd -> source.setBackground(true)
                is ReaderEvent.TtsProgress -> {
                    books.saveListeningProgress(book.id, Cfi.collapseToStart(event.cfi), event.fraction)
                    tracker.onEvent(event)
                }
                is ReaderEvent.TtsChapter -> controller.onChapter(book.id, event.chapterTitle)
                else -> Unit
            }
            null
        }.install(webView)
        // Never attached to a window: give it a size so foliate-js can lay out chapters.
        webView.measure(
            View.MeasureSpec.makeMeasureSpec(PAGE_WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(PAGE_HEIGHT, View.MeasureSpec.EXACTLY),
        )
        webView.layout(0, 0, PAGE_WIDTH, PAGE_HEIGHT)
        webView.loadUrl(
            ReaderOrigin.readerUrl(
                bookUrl = registration.url,
                initialCfi = book.lastLocation,
                style = ReaderStyle.build(
                    settings,
                    ReadingTheme.PAPER,
                    Locale.getDefault().toLanguageTag(),
                    textRules = TextRules.forBook(textRules, book.fileHash),
                ),
                importing = false,
            ),
        )
        pageController.keepRendererAlive(true)
        tracker.start(book.id, pageScope)
        return Page(book.id, webView, registration, pageController, source, tracker, pageScope)
    }

    private fun close() {
        val open = page ?: return
        page = null
        open.source.dispose()
        open.tracker.stop()
        open.controller.keepRendererAlive(false)
        open.webView.destroy()
        files.unregister(open.registration)
        open.scope.cancel()
    }

    private companion object {
        const val TAG = "BackgroundListening"

        /** Opening a big book can take a while; give either page this long to take the session. */
        const val HANDOVER_TIMEOUT_MS = 30_000L

        const val PAGE_WIDTH = 1080
        const val PAGE_HEIGHT = 1920
    }
}
