package com.zenread.reader.comic

import com.zenread.core.model.ComicTapAction
import com.zenread.core.model.ComicTapInvert
import com.zenread.core.model.ComicTapScheme

/**
 * A tap region in screen coordinates normalised to 0–1 (x to the right, y down).
 * Contains points with `left <= x < right` and `top <= y < bottom`; an edge at 1 is inclusive.
 */
data class ComicTapRegion(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val action: ComicTapAction,
) {
    fun contains(x: Float, y: Float): Boolean =
        x >= left && (x < right || (right >= 1f && x <= 1f)) &&
            y >= top && (y < bottom || (bottom >= 1f && y <= 1f))
}

/**
 * The tap zone layouts of §8.1. Points outside every region open the menu.
 * - THIRDS: left 30 % back, right 30 % forward (as `TapZones.kt` for books).
 * - L_SHAPE: top row and middle left back, bottom row and middle right forward (Mihon `LNavigation`).
 * - KINDLE: top third menu, the left column below it back, the rest forward.
 * - EDGE: left and right edges forward, bottom centre back.
 * - DISABLED: menu everywhere; pages turn by swiping only.
 */
object ComicTapZones {
    private const val T1 = 1f / 3
    private const val T2 = 2f / 3

    /** The regions as drawn on screen for left-to-right reading with no inversion. */
    fun baseRegions(scheme: ComicTapScheme): List<ComicTapRegion> = when (scheme) {
        ComicTapScheme.THIRDS -> listOf(
            ComicTapRegion(0f, 0f, 0.3f, 1f, ComicTapAction.PREV),
            ComicTapRegion(0.7f, 0f, 1f, 1f, ComicTapAction.NEXT),
        )
        ComicTapScheme.L_SHAPE -> listOf(
            ComicTapRegion(0f, 0f, 1f, T1, ComicTapAction.PREV),
            ComicTapRegion(0f, T1, T1, T2, ComicTapAction.PREV),
            ComicTapRegion(T2, T1, 1f, T2, ComicTapAction.NEXT),
            ComicTapRegion(0f, T2, 1f, 1f, ComicTapAction.NEXT),
        )
        ComicTapScheme.KINDLE -> listOf(
            ComicTapRegion(0f, 0f, 1f, T1, ComicTapAction.MENU),
            ComicTapRegion(0f, T1, T1, 1f, ComicTapAction.PREV),
            ComicTapRegion(T1, T1, 1f, 1f, ComicTapAction.NEXT),
        )
        ComicTapScheme.EDGE -> listOf(
            ComicTapRegion(0f, 0f, T1, 1f, ComicTapAction.NEXT),
            ComicTapRegion(T2, 0f, 1f, 1f, ComicTapAction.NEXT),
            ComicTapRegion(T1, T2, T2, 1f, ComicTapAction.PREV),
        )
        ComicTapScheme.DISABLED -> emptyList()
    }

    /**
     * The regions as they act on screen: mirrored left-right for right-to-left reading,
     * then flipped by [invert]. For drawing the first-run overlay; the rest is menu.
     */
    fun regions(scheme: ComicTapScheme, invert: ComicTapInvert, rightToLeft: Boolean): List<ComicTapRegion> {
        val flipX = rightToLeft xor invert.horizontal
        val flipY = invert.vertical
        return baseRegions(scheme).map { r ->
            r.copy(
                left = if (flipX) 1f - r.right else r.left,
                right = if (flipX) 1f - r.left else r.right,
                top = if (flipY) 1f - r.bottom else r.top,
                bottom = if (flipY) 1f - r.top else r.bottom,
            )
        }
    }

    internal val ComicTapInvert.horizontal get() = this == ComicTapInvert.HORIZONTAL || this == ComicTapInvert.BOTH
    internal val ComicTapInvert.vertical get() = this == ComicTapInvert.VERTICAL || this == ComicTapInvert.BOTH
}

/**
 * What a tap at ([x], [y]) (normalised 0–1) does. While the menu is shown ([chromeVisible])
 * every tap just closes it. Right-to-left mirrors the layout, then [invert] flips it.
 */
fun comicTapAction(
    x: Float,
    y: Float,
    scheme: ComicTapScheme,
    invert: ComicTapInvert,
    rightToLeft: Boolean,
    chromeVisible: Boolean,
): ComicTapAction {
    if (chromeVisible) return ComicTapAction.MENU
    val horizontal = with(ComicTapZones) { invert.horizontal }
    val vertical = with(ComicTapZones) { invert.vertical }
    val px = if (rightToLeft xor horizontal) 1f - x else x
    val py = if (vertical) 1f - y else y
    return ComicTapZones.baseRegions(scheme).firstOrNull { it.contains(px, py) }?.action ?: ComicTapAction.MENU
}
