package com.zenread.reader.comic.render

import com.zenread.reader.comic.ComicSpread
import org.junit.Assert.assertEquals
import org.junit.Test

class ComicPagedStateSpreadsTest {
    // 0 | 1 2 | 3 4 | 5
    private val spreads = listOf(ComicSpread(0), ComicSpread(1, 2), ComicSpread(3, 4), ComicSpread(5))

    @Test
    fun mapsPagesAndScreens() {
        val state = ComicPagedState(pageCount = 6)
        assertEquals(4, state.screenOf(4))
        assertEquals(listOf(4), state.pagesOn(4))

        state.setSpreads(spreads)
        assertEquals(2, state.screenOf(4))
        assertEquals(2, state.screenOf(3))
        assertEquals(3, state.pageOf(2))
        assertEquals(listOf(3, 4), state.pagesOn(2))
        assertEquals(listOf(5), state.pagesOn(3))
    }

    @Test
    fun switchingLayoutsKeepsThePage() {
        val state = ComicPagedState(pageCount = 6, initialPage = 4)
        state.setSpreads(spreads)
        // Page 4 is on the spread 3-4, which counts as its first page.
        assertEquals(3, state.currentPage)
        assertEquals(3, state.settledPage)

        state.onPagerMoved(settledScreen = 2, scrolling = false)
        state.setSpreads(null)
        assertEquals(3, state.currentPage)
    }
}
