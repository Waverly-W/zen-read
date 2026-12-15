package com.zenread.reader.comic.render

import com.zenread.core.model.ComicScaleType
import com.zenread.core.model.ComicZoomStart
import com.zenread.reader.comic.PageSize
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Pure layout math for the paged viewer (docs/comic-reader.md §5.2, §6). No Android types, so
// everything here is covered by plain JVM tests.

/** Horizontal and vertical scale from page pixels to viewport pixels. */
data class ComicScale(val x: Float, val y: Float) {
    constructor(uniform: Float) : this(uniform, uniform)
}

/**
 * How a page of [page] pixels is scaled into a [viewport] of pixels for [scaleType].
 *
 * - FIT_SCREEN: the whole page is visible.
 * - FIT_WIDTH / FIT_HEIGHT: that side fills the viewport; the other may overflow and pan.
 * - ORIGINAL: one page pixel per screen pixel.
 * - STRETCH: both sides fill the viewport (aspect ratio is not kept).
 * - SMART_FIT: a spread (wide page) on a portrait viewport fits the height so it can be panned
 *   across; anything else fits the screen.
 */
fun comicFitScale(scaleType: ComicScaleType, page: PageSize, viewport: PageSize): ComicScale {
    if (page.width <= 0 || page.height <= 0 || viewport.width <= 0 || viewport.height <= 0) {
        return ComicScale(1f)
    }
    val sx = viewport.width.toFloat() / page.width
    val sy = viewport.height.toFloat() / page.height
    return when (scaleType) {
        ComicScaleType.FIT_SCREEN -> ComicScale(min(sx, sy))
        ComicScaleType.FIT_WIDTH -> ComicScale(sx)
        ComicScaleType.FIT_HEIGHT -> ComicScale(sy)
        ComicScaleType.ORIGINAL -> ComicScale(1f)
        ComicScaleType.STRETCH -> ComicScale(sx, sy)
        ComicScaleType.SMART_FIT ->
            if (page.isWide && viewport.height > viewport.width) ComicScale(sy) else ComicScale(min(sx, sy))
    }
}

/**
 * Alignment bias (-1 = left/top, 0 = centre, 1 = right/bottom) of a page whose scaled size is
 * [scaledWidth] × [scaledHeight] inside [viewport].
 *
 * An axis that fits is centred. An axis that overflows starts at the top (vertical) or according
 * to [zoomStart] (horizontal): AUTOMATIC starts at the right edge when reading right to left and
 * at the left edge otherwise.
 */
fun comicStartBias(
    scaledWidth: Float,
    scaledHeight: Float,
    viewport: PageSize,
    zoomStart: ComicZoomStart,
    rightToLeft: Boolean,
): ComicBias {
    val overflowsX = scaledWidth > viewport.width + OVERFLOW_TOLERANCE_PX
    val overflowsY = scaledHeight > viewport.height + OVERFLOW_TOLERANCE_PX
    val horizontal = if (!overflowsX) {
        0f
    } else {
        when (zoomStart) {
            ComicZoomStart.AUTOMATIC -> if (rightToLeft) 1f else -1f
            ComicZoomStart.LEFT -> -1f
            ComicZoomStart.RIGHT -> 1f
            ComicZoomStart.CENTER -> 0f
        }
    }
    val vertical = if (overflowsY) -1f else 0f
    return ComicBias(horizontal, vertical)
}

/** See [comicStartBias]. */
data class ComicBias(val horizontal: Float, val vertical: Float)

/** Below a pixel of overflow is rounding, not something to pan to. */
private const val OVERFLOW_TOLERANCE_PX = 0.5f

/** Largest bitmap side drawn in one go (§5.2: RecordingCanvas and GPU texture limits). */
const val COMIC_MAX_BITMAP_SIDE = 4096

/**
 * A page goes through the extracted file + tiled (sub-sampling) path when it has more than four
 * times the viewport's pixels or any side above [COMIC_MAX_BITMAP_SIDE] (§5.2).
 */
fun isLargeComicPage(page: PageSize, viewport: PageSize): Boolean {
    val pagePixels = page.width.toLong() * page.height
    val viewportPixels = viewport.width.toLong() * viewport.height
    return pagePixels > 4 * viewportPixels || max(page.width, page.height) > COMIC_MAX_BITMAP_SIDE
}

/**
 * Bounds the page is decoded into on the normal (non-tiled) path (§5.2): the page as it will be
 * shown for [scaleType], never larger than the page itself, at most 1.5× the viewport on each side
 * and at most [COMIC_MAX_BITMAP_SIDE]; the aspect ratio is kept. Unknown sizes decode into the
 * viewport.
 */
fun comicDecodeSize(page: PageSize?, viewport: PageSize, scaleType: ComicScaleType): PageSize {
    val maxW = min((viewport.width * 1.5f), COMIC_MAX_BITMAP_SIDE.toFloat())
    val maxH = min((viewport.height * 1.5f), COMIC_MAX_BITMAP_SIDE.toFloat())
    if (page == null || page.width <= 0 || page.height <= 0) {
        return PageSize(max(1, viewport.width), max(1, viewport.height))
    }
    val fit = comicFitScale(scaleType, page, viewport)
    // A uniform scale keeps the aspect ratio; STRETCH is drawn from the same bitmap anyway.
    var scale = min(1f, max(fit.x, fit.y))
    scale = min(scale, min(maxW / page.width, maxH / page.height))
    return PageSize(
        width = max(1, (page.width * scale).roundToInt()),
        height = max(1, (page.height * scale).roundToInt()),
    )
}

/**
 * Decode bounds of a page shown in a double-page spread (§6): fitted into half of [viewport],
 * like [comicDecodeSize] with [ComicScaleType.FIT_SCREEN].
 */
fun comicSpreadDecodeSize(page: PageSize?, viewport: PageSize): PageSize =
    comicDecodeSize(page, PageSize(max(1, viewport.width / 2), viewport.height), ComicScaleType.FIT_SCREEN)

/**
 * Pages to load ahead of time around [current] (§5.4), nearest first, reading order before
 * backwards: `current+1 … current+ahead`, then `current-1 … current-behind`. Never includes
 * [current] itself or pages outside `0 until pageCount`.
 */
fun comicPreloadWindow(current: Int, pageCount: Int, ahead: Int = 3, behind: Int = 1): List<Int> {
    if (pageCount <= 0) return emptyList()
    val result = ArrayList<Int>(ahead + behind)
    for (i in 1..ahead) {
        val p = current + i
        if (p in 0 until pageCount) result += p
    }
    for (i in 1..behind) {
        val p = current - i
        if (p in 0 until pageCount) result += p
    }
    return result
}

/** Comic memory cache size (§5.4): a quarter of the app's heap class, at most 128 MB. */
fun comicMemoryCacheBytes(memoryClassMb: Int): Long =
    min(memoryClassMb.toLong() * 1024 * 1024 / 4, 128L * 1024 * 1024)
