package com.zenread.reader.comic

import com.zenread.core.model.ComicDoublePage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicSpreadsTest {
    private val p = PageSize(800, 1200)
    private val w = PageSize(1600, 1200)

    private fun pairs(sizes: List<PageSize?>, offset: Int = 0, info: Set<Int> = emptySet()) =
        ComicSpreads.pair(sizes, offset, info).map { it.pages }

    @Test
    fun coverAloneThenPairs() {
        assertEquals(listOf(listOf(0), listOf(1, 2), listOf(3, 4)), pairs(List(5) { p }))
        assertEquals(listOf(listOf(0), listOf(1, 2), listOf(3)), pairs(List(4) { p }))
        assertEquals(listOf(listOf(0)), pairs(listOf(p)))
        assertEquals(emptyList<List<Int>>(), pairs(emptyList()))
    }

    @Test
    fun widePagesStandAloneAndBreakPairs() {
        // 0 cover, 1 alone (next is wide), 2 wide, 3-4 pair, 5 alone.
        assertEquals(
            listOf(listOf(0), listOf(1), listOf(2), listOf(3, 4), listOf(5)),
            pairs(listOf(p, p, w, p, p, p)),
        )
        assertEquals(listOf(listOf(0), listOf(1), listOf(2), listOf(3)), pairs(listOf(p, w, w, p)))
    }

    @Test
    fun comicInfoDoublePageCountsAsWide() {
        assertEquals(listOf(listOf(0), listOf(1), listOf(2), listOf(3, 4)), pairs(List(5) { p }, info = setOf(2)))
    }

    @Test
    fun offsetShiftsPairs() {
        assertEquals(listOf(listOf(0), listOf(1), listOf(2, 3), listOf(4)), pairs(List(5) { p }, offset = 1))
        assertEquals(pairs(List(5) { p }), pairs(List(5) { p }, offset = 2))
        assertEquals(pairs(List(5) { p }, offset = 1), pairs(List(5) { p }, offset = -1))
        // The shift goes to the first pair, after the wide page here.
        assertEquals(
            listOf(listOf(0), listOf(1), listOf(2), listOf(3, 4), listOf(5)),
            pairs(listOf(p, w, p, p, p, p), offset = 1),
        )
    }

    @Test
    fun unknownSizesAreOrdinary() {
        assertEquals(listOf(listOf(0), listOf(1, 2)), pairs(listOf(null, null, null)))
    }

    @Test
    fun spreadOf() {
        val spreads = ComicSpreads.pair(List(5) { p }, 0, emptySet())
        assertEquals(1, ComicSpreads.spreadOf(spreads, 2))
        assertEquals(2, ComicSpreads.spreadOf(spreads, 3))
        assertEquals(-1, ComicSpreads.spreadOf(spreads, 9))
    }

    @Test
    fun autoPairsInLandscapeAndOnWideScreens() {
        assertTrue(ComicSpreads.enabled(ComicDoublePage.AUTO, 840f, 400f)) // phone, landscape
        assertFalse(ComicSpreads.enabled(ComicDoublePage.AUTO, 400f, 840f)) // phone, portrait
        assertTrue(ComicSpreads.enabled(ComicDoublePage.AUTO, 800f, 1280f)) // tablet, portrait
        assertTrue(ComicSpreads.enabled(ComicDoublePage.ON, 400f, 840f))
        assertFalse(ComicSpreads.enabled(ComicDoublePage.OFF, 1280f, 800f))
    }
}
