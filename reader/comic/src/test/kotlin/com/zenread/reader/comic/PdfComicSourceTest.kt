package com.zenread.reader.comic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfComicSourceTest {
    @Test
    fun `pages render at the fixed width`() {
        // A4 portrait in points.
        assertEquals(PageSize(2048, 2898), PdfComicSource.renderSize(595, 842))
    }

    @Test
    fun `tall strips are scaled down to the pixel budget and keep their shape`() {
        val size = PdfComicSource.renderSize(800, 40_000)
        assertTrue(size.width.toLong() * size.height <= PdfComicSource.MAX_PIXELS + size.width + size.height)
        assertEquals(50.0, size.height.toDouble() / size.width, 0.5)
        assertTrue("still a webtoon page", size.height > ComicModeDetector.TALL_RATIO * size.width)
    }

    @Test
    fun `degenerate pages still get a size`() {
        val size = PdfComicSource.renderSize(0, 0)
        assertTrue(size.width >= 1 && size.height >= 1)
    }

    @Test
    fun `locations name the page so foliate-js reads the page number`() {
        assertEquals("epubcfi(/6/8[page-4.jpg])", ComicLocations.encode(3, PdfComicSource.pageName(3)))
        // A position saved by the WebView PDF reader (inside the page's text layer).
        val names = List(10) { PdfComicSource.pageName(it) }
        assertEquals(3, ComicLocations.resolve("epubcfi(/6/8!/4/2/1:0)", names, names).page)
    }
}
