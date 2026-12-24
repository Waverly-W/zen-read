package com.zenread.reader.comic.render

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.zenread.reader.comic.ComicSpread
import com.zenread.reader.comic.ComicSpreads
import kotlin.math.max

/**
 * State of [ComicPagedViewer]: the page shown and page turning. Page numbers are 0-based indexes
 * into `ComicSource.pages` (reading order, whatever the direction).
 *
 * In double-page mode (§6) the pager turns screens ([spreads]) rather than pages; every page
 * number here is still a page of the comic, and a screen of two pages counts as its first page.
 */
@Stable
class ComicPagedState(pageCount: Int, initialPage: Int = 0) {
    internal var pageCount by mutableIntStateOf(max(0, pageCount))

    /** The screens in double-page mode, in reading order; null shows one page per screen. */
    internal var spreads by mutableStateOf<List<ComicSpread>?>(null)
        private set

    private val screenCount: Int get() = spreads?.size ?: pageCount

    internal val pager: PagerState =
        PagerState(currentPage = initialPage.coerceIn(0, max(0, pageCount - 1))) { screenCount }

    /**
     * After [setSpreads] moved the pager to the screen showing the same page: that screen and
     * page, until the pager reports the screen. Without it the page could read as the old screen
     * index taken in the new layout for a frame, and be saved as progress.
     */
    private var pendingScreen by mutableIntStateOf(NONE)
    private var pendingPage by mutableIntStateOf(0)

    /** How long page turns take relative to the standard speed (`PageTurnSpeed.durationScale`). */
    var durationScale: Float by mutableFloatStateOf(1f)

    /** The page nearest the centre, updated during a swipe. For page numbers in the UI. */
    val currentPage: Int get() = pageAt(pager.currentPage)

    /** The page the pager last came to rest on. For progress. */
    val settledPage: Int get() = pageAt(pager.settledPage)

    private fun pageAt(screen: Int): Int =
        if (pendingScreen != NONE && screen != pendingScreen) pendingPage else pageOf(screen)

    /** The first page shown on [screen]. */
    internal fun pageOf(screen: Int): Int = spreads?.getOrNull(screen)?.first ?: screen

    /** The pages shown on [screen], in reading order. */
    internal fun pagesOn(screen: Int): List<Int> = spreads?.getOrNull(screen)?.pages ?: listOf(screen)

    /** The screen that shows [page]. */
    internal fun screenOf(page: Int): Int =
        spreads?.let { ComicSpreads.spreadOf(it, page).coerceAtLeast(0) } ?: page

    /**
     * Switches between one page and two per screen, or to new pairs (page sizes became known,
     * the offset changed), staying on the page shown now.
     */
    internal fun setSpreads(value: List<ComicSpread>?) {
        if (value == spreads) return
        val page = currentPage
        spreads = value
        val target = screenOf(page)
        if (target != pager.currentPage) {
            pendingScreen = target
            pendingPage = page
            pager.requestScrollToPage(target)
        }
    }

    /** Called with the pager's settled screen and whether it scrolls; ends [pendingScreen]. */
    internal fun onPagerMoved(settledScreen: Int, scrolling: Boolean) {
        if (pendingScreen != NONE && (settledScreen == pendingScreen || scrolling)) pendingScreen = NONE
    }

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
        goToScreen(screenOf(page.coerceIn(0, pageCount - 1)), animate)
    }

    private suspend fun goToScreen(screen: Int, animate: Boolean) {
        if (!animate) {
            pager.scrollToPage(screen)
            return
        }
        turning++
        try {
            pager.animateScrollToPage(screen, animationSpec = comicTurnSpring(durationScale))
        } finally {
            turning--
        }
    }

    /** Turns to the next page (or spread) in reading order. False when already at the end. */
    suspend fun next(animate: Boolean = true): Boolean = step(+1, animate)

    /** Turns to the previous page (or spread) in reading order. False when already at the start. */
    suspend fun prev(animate: Boolean = true): Boolean = step(-1, animate)

    private suspend fun step(delta: Int, animate: Boolean): Boolean {
        // While a turn animates, count from where it is going so quick taps don't get lost.
        val from = if (pager.isScrollInProgress) pager.targetPage else pager.currentPage
        val to = from + delta
        if (to !in 0 until screenCount) return false
        goToScreen(to, animate)
        return true
    }

    companion object {
        private const val NONE = -1

        // Saves the page, not the screen: the viewer pairs pages again when it comes back.
        val Saver = listSaver<ComicPagedState, Int>(
            save = { listOf(it.pageCount, it.currentPage) },
            restore = { ComicPagedState(pageCount = it[0], initialPage = it[1]) },
        )
    }
}

/**
 * Compose's default scroll spring taking [durationScale] times as long: a spring's duration goes
 * with the inverse square root of its stiffness.
 */
internal fun comicTurnSpring(
    durationScale: Float,
    stiffness: Float = Spring.StiffnessMedium,
    visibilityThreshold: Float? = null,
): SpringSpec<Float> =
    spring(stiffness = stiffness / (durationScale * durationScale), visibilityThreshold = visibilityThreshold)

/** A [ComicPagedState] that survives configuration changes and process death. */
@Composable
fun rememberComicPagedState(pageCount: Int, initialPage: Int = 0): ComicPagedState =
    rememberSaveable(saver = ComicPagedState.Saver) { ComicPagedState(pageCount, initialPage) }
