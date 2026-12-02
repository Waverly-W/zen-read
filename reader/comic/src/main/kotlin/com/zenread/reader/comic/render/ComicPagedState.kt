package com.zenread.reader.comic.render

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlin.math.max

/**
 * State of [ComicPagedViewer]: the page shown and page turning. Page numbers are 0-based indexes
 * into `ComicSource.pages` (reading order, whatever the direction).
 */
@Stable
class ComicPagedState(pageCount: Int, initialPage: Int = 0) {
    internal var pageCount by mutableIntStateOf(max(0, pageCount))

    internal val pager: PagerState =
        PagerState(currentPage = initialPage.coerceIn(0, max(0, pageCount - 1))) { this.pageCount }

    /** The page nearest the centre, updated during a swipe. For page numbers in the UI. */
    val currentPage: Int get() = pager.currentPage

    /** The page the pager last came to rest on. For progress. */
    val settledPage: Int get() = pager.settledPage

    /** True while the user is swiping or a page turn is animating. */
    val isScrollInProgress: Boolean get() = pager.isScrollInProgress

    /** True when the current page is zoomed in beyond its fitted size. */
    var isZoomed: Boolean by mutableStateOf(false)
        internal set

    /** Zooms the current page in (true) or back to its fitted size; set by the page on screen. */
    internal var zoomCurrent: (suspend (zoomIn: Boolean) -> Unit)? = null

    /**
     * The one-tap zoom of the menu (§8.2): zooms the current page in to the double-tap zoom
     * around the screen centre, or, when it is zoomed in, back to the whole page.
     */
    suspend fun toggleZoom() {
        zoomCurrent?.invoke(!isZoomed)
    }

    /**
     * Page-turn animations started by [goTo] that are still running. While there are any, the
     * pager ignores touches ([userScrollEnabled]): a scrollable that is animating takes a new
     * touch as "stop here" and keeps it, so a quick second tap would halt the first turn and
     * never reach the page as a tap. With the pager out of the way it does, and [step] counts
     * from the page the first turn is heading to.
     */
    private var turning by mutableIntStateOf(0)

    /** False while a page turn started by [goTo] animates; see [turning]. */
    internal val userScrollEnabled: Boolean get() = turning == 0

    /** Shows [page] (clamped to the comic), with a page-turn animation if [animate]. */
    suspend fun goTo(page: Int, animate: Boolean = false) {
        if (pageCount == 0) return
        val target = page.coerceIn(0, pageCount - 1)
        if (!animate) {
            pager.scrollToPage(target)
            return
        }
        turning++
        try {
            pager.animateScrollToPage(target)
        } finally {
            turning--
        }
    }

    /** Turns to the next page in reading order. False when already on the last page. */
    suspend fun next(animate: Boolean = true): Boolean = step(+1, animate)

    /** Turns to the previous page in reading order. False when already on the first page. */
    suspend fun prev(animate: Boolean = true): Boolean = step(-1, animate)

    private suspend fun step(delta: Int, animate: Boolean): Boolean {
        // While a turn animates, count from where it is going so quick taps don't get lost.
        val from = if (pager.isScrollInProgress) pager.targetPage else pager.currentPage
        val to = from + delta
        if (to !in 0 until pageCount) return false
        goTo(to, animate)
        return true
    }

    companion object {
        val Saver = listSaver<ComicPagedState, Int>(
            save = { listOf(it.pageCount, it.pager.currentPage) },
            restore = { ComicPagedState(pageCount = it[0], initialPage = it[1]) },
        )
    }
}

/** A [ComicPagedState] that survives configuration changes and process death. */
@Composable
fun rememberComicPagedState(pageCount: Int, initialPage: Int = 0): ComicPagedState =
    rememberSaveable(saver = ComicPagedState.Saver) { ComicPagedState(pageCount, initialPage) }
