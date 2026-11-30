package com.zenread.reader.comic.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComicImageRefsTest {
    @Test fun stripSampleSizeKeepsAtLeastTheTargetWidth() {
        assertEquals(1, comicStripSampleSize(800, 800))
        assertEquals(1, comicStripSampleSize(1500, 1080))
        assertEquals(2, comicStripSampleSize(2160, 1080))
        assertEquals(2, comicStripSampleSize(4000, 1080))
        assertEquals(4, comicStripSampleSize(4320, 1080))
        assertEquals(1, comicStripSampleSize(0, 1080))
        assertEquals(1, comicStripSampleSize(1080, 0))
    }

    @Test fun mimeTypeFromExtension() {
        assertEquals("image/jpeg", comicMimeType("Vol 1/004.JPG"))
        assertEquals("image/webp", comicMimeType("a.webp"))
        assertNull(comicMimeType("noext"))
    }
}
