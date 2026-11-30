package com.zenread.reader.comic

import com.zenread.core.model.ComicTapAction
import com.zenread.core.model.ComicTapAction.MENU
import com.zenread.core.model.ComicTapAction.NEXT
import com.zenread.core.model.ComicTapAction.PREV
import com.zenread.core.model.ComicTapInvert
import com.zenread.core.model.ComicTapScheme
import org.junit.Assert.assertEquals
import org.junit.Test

class ComicTapZonesTest {
    private fun tap(
        x: Float,
        y: Float,
        scheme: ComicTapScheme,
        invert: ComicTapInvert = ComicTapInvert.NONE,
        rtl: Boolean = false,
        chrome: Boolean = false,
    ): ComicTapAction = comicTapAction(x, y, scheme, invert, rtl, chrome)

    @Test
    fun thirds() {
        val s = ComicTapScheme.THIRDS
        assertEquals(PREV, tap(0.1f, 0.5f, s))
        assertEquals(MENU, tap(0.5f, 0.1f, s))
        assertEquals(NEXT, tap(0.9f, 0.9f, s))
        assertEquals(MENU, tap(0.3f, 0.5f, s))
        assertEquals(NEXT, tap(1f, 1f, s))
        assertEquals(NEXT, tap(0.1f, 0.5f, s, rtl = true))
        assertEquals(PREV, tap(0.9f, 0.5f, s, rtl = true))
    }

    @Test
    fun lShape() {
        val s = ComicTapScheme.L_SHAPE
        assertEquals(PREV, tap(0.9f, 0.1f, s))
        assertEquals(PREV, tap(0.1f, 0.5f, s))
        assertEquals(MENU, tap(0.5f, 0.5f, s))
        assertEquals(NEXT, tap(0.9f, 0.5f, s))
        assertEquals(NEXT, tap(0.1f, 0.9f, s))
        // Vertical inversion swaps the rows; the middle row stays.
        assertEquals(NEXT, tap(0.5f, 0.1f, s, ComicTapInvert.VERTICAL))
        assertEquals(PREV, tap(0.5f, 0.9f, s, ComicTapInvert.VERTICAL))
        assertEquals(PREV, tap(0.1f, 0.5f, s, ComicTapInvert.VERTICAL))
        // Right-to-left mirrors the middle row.
        assertEquals(NEXT, tap(0.1f, 0.5f, s, rtl = true))
        assertEquals(PREV, tap(0.9f, 0.1f, s, rtl = true))
    }

    @Test
    fun kindle() {
        val s = ComicTapScheme.KINDLE
        assertEquals(MENU, tap(0.1f, 0.1f, s))
        assertEquals(MENU, tap(0.9f, 0.2f, s))
        assertEquals(PREV, tap(0.1f, 0.5f, s))
        assertEquals(PREV, tap(0.2f, 0.99f, s))
        assertEquals(NEXT, tap(0.5f, 0.5f, s))
        assertEquals(NEXT, tap(0.9f, 0.9f, s))
        assertEquals(PREV, tap(0.9f, 0.5f, s, rtl = true))
        assertEquals(MENU, tap(0.1f, 0.9f, s, ComicTapInvert.VERTICAL))
    }

    @Test
    fun edge() {
        val s = ComicTapScheme.EDGE
        assertEquals(NEXT, tap(0.1f, 0.1f, s))
        assertEquals(NEXT, tap(0.9f, 0.9f, s))
        assertEquals(PREV, tap(0.5f, 0.9f, s))
        assertEquals(MENU, tap(0.5f, 0.5f, s))
        assertEquals(MENU, tap(0.5f, 0.1f, s))
        assertEquals(PREV, tap(0.5f, 0.1f, s, ComicTapInvert.VERTICAL))
    }

    @Test
    fun disabledAndChrome() {
        for (x in listOf(0.05f, 0.5f, 0.95f)) assertEquals(MENU, tap(x, 0.5f, ComicTapScheme.DISABLED))
        for (scheme in ComicTapScheme.entries) assertEquals(MENU, tap(0.05f, 0.95f, scheme, chrome = true))
    }

    @Test
    fun invertCombinesWithRightToLeft() {
        val s = ComicTapScheme.THIRDS
        assertEquals(NEXT, tap(0.1f, 0.5f, s, ComicTapInvert.HORIZONTAL))
        // Mirrored twice: back to the left-to-right layout.
        assertEquals(PREV, tap(0.1f, 0.5f, s, ComicTapInvert.HORIZONTAL, rtl = true))
        assertEquals(NEXT, tap(0.1f, 0.5f, s, ComicTapInvert.BOTH))
    }

    @Test
    fun regionsAgreeWithTapAction() {
        for (scheme in ComicTapScheme.entries) for (invert in ComicTapInvert.entries) for (rtl in listOf(false, true)) {
            val regions = ComicTapZones.regions(scheme, invert, rtl)
            for (i in 0 until 50) for (j in 0 until 50) {
                val x = (i + 0.5f) / 50
                val y = (j + 0.5f) / 50
                val drawn = regions.firstOrNull { it.contains(x, y) }?.action ?: MENU
                assertEquals("$scheme $invert rtl=$rtl ($x, $y)", tap(x, y, scheme, invert, rtl), drawn)
            }
        }
    }
}
