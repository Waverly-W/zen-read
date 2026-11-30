package com.zenread.feature.quotecard

import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuoteCardFilesTest {

    @Test
    fun names() {
        assertEquals("quote-1700000000000.png", QuoteCardFiles.cacheFileName(1_700_000_000_000))
        assertEquals("ZenRead_20261130_090507.png", QuoteCardFiles.galleryName(LocalDateTime.of(2026, 11, 30, 9, 5, 7)))
        assertTrue(QuoteCardFiles.isCardFile("quote-12.png"))
        assertFalse(QuoteCardFiles.isCardFile("quote-abc.png"))
        assertFalse(QuoteCardFiles.isCardFile("quote-12.jpg"))
        assertFalse(QuoteCardFiles.isCardFile("other.png"))
    }

    @Test
    fun staleKeepsNewestByTimestampAndIgnoresOtherFiles() {
        // 9 sorts after 10 as text; the order must be numeric.
        val names = listOf("quote-9.png", "quote-10.png", "quote-200.png", "quote-3.png", "notes.txt")
        assertEquals(listOf("quote-9.png", "quote-3.png"), QuoteCardFiles.stale(names, keep = 2))
        assertEquals(emptyList<String>(), QuoteCardFiles.stale(names, keep = 10))
        assertEquals(4, QuoteCardFiles.stale(names, keep = 0).size)
    }

    @Test
    fun newCardFileLeavesAtMostKeepCards() {
        val dir = Files.createTempDirectory("quotes").toFile()
        try {
            (1..8L).forEach { File(dir, QuoteCardFiles.cacheFileName(it)).writeText("x") }
            File(dir, "keep.me").writeText("x")

            val file = QuoteCardFiles.newCardFile(dir, 100)
            file.writeText("x")

            val left = dir.list()!!.filter(QuoteCardFiles::isCardFile).sorted()
            assertEquals(QuoteCardFiles.KEEP, left.size)
            assertEquals(
                listOf("quote-100.png", "quote-5.png", "quote-6.png", "quote-7.png", "quote-8.png"),
                left,
            )
            assertTrue(File(dir, "keep.me").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun newCardFileCreatesMissingFolder() {
        val parent = Files.createTempDirectory("cache").toFile()
        try {
            val file = QuoteCardFiles.newCardFile(File(parent, QuoteCardFiles.DIR), 1)
            assertTrue(file.parentFile!!.isDirectory)
            assertEquals("quote-1.png", file.name)
        } finally {
            parent.deleteRecursively()
        }
    }
}
