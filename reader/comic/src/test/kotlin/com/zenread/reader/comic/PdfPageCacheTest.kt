package com.zenread.reader.comic

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPageCacheTest {
    private val comicDir: File = Files.createTempDirectory("comic").toFile()
    private var clock = 1_000L

    private fun cache(key: String = "book", stamp: String = "s1", perBook: Long = 100, global: Long = 1_000) =
        PdfPageCache(comicDir, key, stamp, perBook, global) { clock }

    private fun PdfPageCache.write(index: Int, bytes: Int): File {
        clock += 10
        val file = target(index).apply { parentFile?.mkdirs(); writeBytes(ByteArray(bytes)) }
        put(index, file)
        return file
    }

    @Test
    fun `a page rendered in an earlier session is reused`() {
        cache().write(3, 10)
        val next = cache()
        assertEquals(next.target(3), next.get(3))
        assertNull(next.get(4))
    }

    @Test
    fun `pages of a changed pdf are not served`() {
        cache(stamp = "length-a").write(0, 10)
        val changed = cache(stamp = "length-b")
        assertNull(changed.get(0))
        assertFalse(changed.target(0).exists())
    }

    @Test
    fun `half written pages are dropped`() {
        val dir = File(comicDir, "book").apply { mkdirs() }
        File(dir, "pdf.stamp").writeText("s1")
        val temp = File(dir, "pdf-1.jpg.tmp").apply { writeText("x") }
        val other = File(dir, "pages.json").apply { writeText("{}") }
        assertNull(cache().get(1))
        assertFalse(temp.exists())
        assertTrue("other cache files stay", other.exists())
    }

    @Test
    fun `the book cap deletes its least recently used pages`() {
        val cache = cache(perBook = 100)
        val a = cache.write(0, 40)
        val b = cache.write(1, 40)
        clock += 10
        assertNotNull(cache.get(0)) // 0 is now newer than 1
        clock += 10
        val c = cache.target(2).apply { writeBytes(ByteArray(40)) }
        assertEquals(listOf(1), cache.put(2, c))
        assertTrue(a.exists())
        assertFalse(b.exists())
        assertTrue(c.exists())
        assertNull(cache.get(1))
    }

    @Test
    fun `the global cap deletes other books' pages first when they are older`() {
        val other = cache(key = "other", perBook = 1_000, global = 1_000)
        val old = other.write(0, 60)
        val mine = cache(key = "book", perBook = 1_000, global = 100)
        val page = mine.write(0, 60)
        assertTrue(page.exists())
        assertFalse(old.exists())
    }

    @Test
    fun `the page just rendered is never deleted`() {
        val cache = cache(perBook = 10, global = 10)
        val big = cache.write(0, 50)
        assertTrue(big.exists())
    }

    @Test
    fun `lru picks book pages for the book cap and any pages for the global cap`() {
        fun e(book: String, name: String, bytes: Long, used: Long) = PdfPageCacheLru.Entry(book, name, bytes, used)
        val entries = listOf(
            e("x", "pdf-0.jpg", 50, 1),
            e("b", "pdf-0.jpg", 30, 2),
            e("b", "pdf-1.jpg", 30, 3),
            e("b", "pdf-2.jpg", 30, 4),
        )
        // Book cap 60: drop b's oldest; then global 100: x's page (older) goes too.
        assertEquals(
            listOf(entries[1], entries[0]),
            PdfPageCacheLru.evictions(entries, "b", perBookCap = 60, globalCap = 100, protect = "pdf-2.jpg"),
        )
        assertEquals(emptyList<PdfPageCacheLru.Entry>(), PdfPageCacheLru.evictions(entries, "b", 1_000, 1_000, null))
        // The protected page stays even over the caps.
        assertEquals(
            listOf(entries[0], entries[1], entries[2]),
            PdfPageCacheLru.evictions(entries, "b", 0, 0, protect = "pdf-2.jpg").sortedBy { it.lastUsed },
        )
    }
}
