package com.zenread.feature.reader.stats

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.zenread.data.stats.ReadingSession
import com.zenread.data.stats.ReadingStatsRepository
import com.zenread.data.tts.TtsPlaybackController
import com.zenread.data.tts.TtsStatus
import com.zenread.reader.engine.ReaderEvent
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Feeds one reader's activity into reading statistics (ARCHITECTURE.md §14): the screen's
 * lifecycle, page turns and other interactions, read-aloud playback, and progress for the
 * "finished" check. Owned by a reader's ViewModel; all calls on the main thread.
 *
 * The WebView reader passes its [ReaderEvent]s to [onEvent]; other readers (the native comic
 * reader, docs/comic-reader.md §9.4) call [onPageMove] and [onInteraction] directly.
 */
class ReadingTimeTracker internal constructor(
    private val stats: ReadingStatsRepository,
    /** Whether read-aloud is playing the given book. */
    private val listeningTo: (bookId: Long) -> Flow<Boolean>,
) {
    @Inject constructor(stats: ReadingStatsRepository, tts: TtsPlaybackController) : this(
        stats,
        { bookId -> tts.state.map { it.status == TtsStatus.PLAYING && it.book?.bookId == bookId } },
    )

    private var bookId = 0L
    private var session: ReadingSession? = null
    private var lastPageKey: String? = null

    /**
     * The page is scrolling by itself (docs/auto-read.md) and reports a new position twice a
     * second; then only every new screen counts as a page turn.
     */
    var autoScrolling = false

    fun start(bookId: Long, scope: CoroutineScope) {
        if (session != null) return
        this.bookId = bookId
        val opened = stats.openSession(bookId, scope)
        session = opened
        // Listening counts even with the screen off, so follow the controller, not the UI.
        scope.launch {
            listeningTo(bookId)
                .distinctUntilChanged()
                .collect { opened.setListening(it) }
        }
    }

    /**
     * Starts timing a previewed web article by its normalized [url] (docs/feeds.md §18). There
     * is no book to finish yet: progress is not reported until [attachBook].
     */
    fun startArticle(url: String, scope: CoroutineScope) {
        if (session != null) return
        bookId = 0L
        session = stats.openArticleSession(url, scope)
    }

    /** The previewed article was saved as [bookId]; progress now counts towards finishing it. */
    fun attachBook(bookId: Long) {
        this.bookId = bookId
    }

    fun onEvent(event: ReaderEvent) {
        if (session == null) return
        when (event) {
            is ReaderEvent.Relocated -> if (event.userAction) {
                val key = if (autoScrolling) "auto-${event.section}-${event.chapterPage}" else event.cfi
                onPageMove(key, event.fraction, event.section, event.sections, event.chapterPage, event.chapterPages)
            }
            is ReaderEvent.TtsProgress -> stats.reportProgress(bookId, event.fraction)
            is ReaderEvent.SelectionEnd, is ReaderEvent.AnnotationTap, is ReaderEvent.BookmarkRequest ->
                onInteraction()
            else -> Unit
        }
    }

    /**
     * The user moved to [key] (a page turn, jump or scroll; never a re-layout). A new [key]
     * counts as a page turn, the same key again (scrolling within a page) as an interaction.
     * [fraction], 1-based [section] of [sections] and the page within the section feed the
     * "finished" check (`FinishRule`); a comic passes page + 1 of the page count and no
     * chapter pages.
     */
    fun onPageMove(
        key: String,
        fraction: Float,
        section: Int,
        sections: Int,
        chapterPage: Int = 0,
        chapterPages: Int = 0,
    ) {
        val session = session ?: return
        if (key != lastPageKey) session.onPageTurn() else session.onInteraction()
        lastPageKey = key
        stats.reportProgress(bookId, fraction, section, sections, chapterPage, chapterPages)
    }

    /** A tap that did not turn the page, e.g. showing the menu; keeps the reading timer going. */
    fun onInteraction() {
        session?.onInteraction()
    }

    fun setForeground(foreground: Boolean) {
        session?.setForeground(foreground)
    }

    fun stop() {
        session?.close()
        session = null
    }
}

/** Times reading while this screen is resumed. */
@Composable
internal fun ReadingTimeLifecycle(tracker: ReadingTimeTracker) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, tracker) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> tracker.setForeground(true)
                Lifecycle.Event.ON_PAUSE -> tracker.setForeground(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            tracker.setForeground(false)
        }
    }
}
