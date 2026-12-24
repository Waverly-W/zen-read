package com.zenread.reader.comic.render

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlin.math.abs

/**
 * State of [ComicWebtoonViewer]: the position as a page and an offset inside it (0–100, the
 * percentage of the page above the viewport's top edge, as in `epubcfi(/6/8[name]@0:37.5)`, §9.1).
 */
@Stable
class ComicWebtoonState(initialPage: Int = 0, initialOffset: Float = 0f) {
    internal val list = LazyListState()

    /** Item ↔ page mapping of the current layout; null until the viewer has been measured. */
    internal var index: ComicStripIndex? by mutableStateOf(null)

    internal var viewportHeightPx by mutableIntStateOf(0)

    /** Where to go once [index] exists (initial position, or a [goTo] before the first layout). */
    internal var pending: ComicWebtoonPosition? =
        ComicWebtoonPosition(initialPage.coerceAtLeast(0), initialOffset.coerceIn(0f, 100f))

    /** Page at the top of the viewport. */
    var currentPage: Int by mutableIntStateOf(initialPage.coerceAtLeast(0))
        internal set

    /** How far into [currentPage] the viewport's top is, 0–100. */
    var currentOffset: Float by mutableFloatStateOf(initialOffset.coerceIn(0f, 100f))
        internal set

    /** How long tap scrolls take relative to the standard speed (`PageTurnSpeed.durationScale`). */
    var durationScale: Float = 1f

    /** True while the user drags or flings, or a scroll animates. */
    val isScrollInProgress: Boolean get() = list.isScrollInProgress

    /** Scrolls so the viewport's top is [offset] percent (0–100) into [page]. */
    suspend fun goTo(page: Int, offset: Float = 0f) {
        val idx = index
        if (idx == null || idx.itemCount == 0) {
            pending = ComicWebtoonPosition(page.coerceAtLeast(0), offset.coerceIn(0f, 100f))
            return
        }
        val (item, px) = idx.locate(page, offset)
        list.scrollToItem(item, px)
    }

    /**
     * Scrolls by [fraction] of the viewport's height: 0.85 for a "next" tap, -0.85 for "previous"
     * (§8.1). False when nothing moved (already at the end in that direction).
     */
    suspend fun scrollByScreen(fraction: Float, animate: Boolean = true): Boolean {
        val distance = viewportHeightPx * fraction
        if (distance == 0f) return false
        val consumed = if (animate) list.animateScrollBy(distance, comicTurnSpring(durationScale)) else list.scrollBy(distance)
        return abs(consumed) >= 1f
    }

    companion object {
        val Saver = listSaver<ComicWebtoonState, Float>(
            save = { listOf(it.currentPage.toFloat(), it.currentOffset) },
            restore = { ComicWebtoonState(initialPage = it[0].toInt(), initialOffset = it[1]) },
        )
    }
}

/** A [ComicWebtoonState] that survives configuration changes and process death. */
@Composable
fun rememberComicWebtoonState(initialPage: Int = 0, initialOffset: Float = 0f): ComicWebtoonState =
    rememberSaveable(saver = ComicWebtoonState.Saver) { ComicWebtoonState(initialPage, initialOffset) }
