package com.zenread.feature.reader.autoread

import com.zenread.reader.engine.PageContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageDwellTest {
    private val key = PageKey(1, 1, "epubcfi(/6/2!/4/2)")

    @Test
    fun `counts characters and words`() {
        assertEquals(4 to 0, PagePace.count("你好，世界。"))
        assertEquals(0 to 4, PagePace.count("I don’t like well-known"))
        assertEquals(4 to 2, PagePace.count("我用Android看3本"))
        assertEquals(0 to 0, PagePace.count(" —— … "))
        assertEquals("a character outside the BMP is one", 1 to 0, PagePace.count("𠀀"))
        assertEquals("kana and hangul", 5 to 0, PagePace.count("ひらカ한글"))
    }

    @Test
    fun `a page takes as long as its text and pictures`() {
        assertEquals(400 * 200L, PagePace.millis(PageContent("字".repeat(400), 0)))
        assertEquals(200 * 300L, PagePace.millis(PageContent("word ".repeat(200), 0)))
        assertEquals(100 * 200L + 5_000L, PagePace.millis(PageContent("字".repeat(100), 1)))
    }

    @Test
    fun `an empty page is short and an unknown one is not`() {
        assertEquals(PagePace.MIN_MS, PagePace.millis(PageContent("", 0)))
        assertEquals(PagePace.UNKNOWN_MS, PagePace.millis(null))
    }

    @Test
    fun `a speed change keeps what was read`() {
        val dwell = PageDwell(key, 10_000)
        repeat(5) { dwell.advance(1_000, 1f) }
        assertFalse(dwell.over)
        repeat(2) { dwell.advance(1_000, 2f) }
        assertFalse(dwell.over)
        dwell.advance(500, 2f)
        assertTrue(dwell.over)
    }

    @Test
    fun `a stall counts as one step`() {
        val dwell = PageDwell(key, 5_000)
        dwell.advance(60_000, 1f)
        assertFalse(dwell.over)
    }

    @Test
    fun `resuming leaves two seconds at any speed`() {
        for (speed in listOf(1f, 3f)) {
            val dwell = PageDwell(key, 10_000)
            repeat(20) { dwell.advance(1_000, 1f) }
            dwell.resume(speed)
            dwell.advance(1_000, speed)
            assertFalse(dwell.over)
            dwell.advance(1_000, speed)
            assertTrue(dwell.over)
        }
    }

    @Test
    fun `resuming early changes nothing`() {
        val dwell = PageDwell(key, 10_000)
        repeat(5) { dwell.advance(1_000, 1f) }
        dwell.resume(1f)
        repeat(5) { dwell.advance(1_000, 1f) }
        assertTrue(dwell.over)
    }
}
