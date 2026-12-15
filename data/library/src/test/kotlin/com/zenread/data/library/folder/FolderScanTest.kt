package com.zenread.data.library.folder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderScanTest {
    private fun scanOf(vararg files: Triple<String, String, Long>): FolderScan {
        val entries = files.mapIndexedNotNull { index, (dir, name, size) -> classify("doc$index", name, dir, size) }
        return assemble("content://tree", "中国文学", entries, truncated = false)
    }

    @Test
    fun `book formats are kept, other files counted, hidden files left out`() {
        assertTrue(classify("1", "红楼梦.epub", "", 10) is FolderScanEntry.Book)
        assertTrue(classify("1", "a.AZW3", "", 10) is FolderScanEntry.Book)
        assertTrue(classify("1", "漫画.cbr", "", 10) is FolderScanEntry.Book)
        assertTrue(classify("1", "封面.jpg", "", 10) is FolderScanEntry.Skipped)
        assertNull(classify("1", ".nomedia", "", 0))
        assertNull(classify("1", "._红楼梦.epub", "", 10))
        assertTrue(hiddenName("__MACOSX"))
        assertTrue(hiddenName(".thumbnails"))
    }

    @Test
    fun `a TXT under 2 KB is skipped as a note, one of unknown size is kept`() {
        val note = classify("1", "下载说明.txt", "", 300) as FolderScanEntry.Skipped
        assertEquals(SkipReason.SMALL_TXT, note.file.reason)
        assertTrue(classify("1", "三国演义.txt", "", 2048) is FolderScanEntry.Book)
        assertTrue(classify("1", "未知大小.txt", "", 0) is FolderScanEntry.Book)
    }

    @Test
    fun `books keep folder order and sort by name inside a folder`() {
        val scan = scanOf(
            Triple("", "b.epub", 1),
            Triple("", "a.epub", 1),
            Triple("小说", "z.pdf", 1),
            Triple("小说/古典", "y.txt", 5000),
            Triple("", "readme.md", 1),
        )
        assertEquals(listOf("a.epub", "b.epub", "z.pdf", "y.txt"), scan.books.map { it.name })
    }

    @Test
    fun `counts follow the include subfolders switch`() {
        val scan = scanOf(
            Triple("", "a.epub", 100),
            Triple("", "说明.txt", 10),
            Triple("", "cover.jpg", 1),
            Triple("小说", "b.epub", 200),
            Triple("小说", "c.txt", 3000),
            Triple("小说/古典", "d.pdf", 400),
            Triple("小说/古典", "e.png", 1),
            Triple("空的", "f.doc", 1),
        )
        assertEquals(4, scan.books(includeSubfolders = true).size)
        assertEquals(1, scan.books(includeSubfolders = false).size)
        assertEquals(2, scan.foldersWithBooks(includeSubfolders = true))
        assertEquals(0, scan.foldersWithBooks(includeSubfolders = false))
        assertEquals(3, scan.skipped(includeSubfolders = true, SkipReason.OTHER))
        assertEquals(1, scan.skipped(includeSubfolders = false, SkipReason.OTHER))
        assertEquals(1, scan.skipped(includeSubfolders = false, SkipReason.SMALL_TXT))
        assertEquals(listOf("EPUB" to 2, "PDF" to 1, "TXT" to 1), scan.formats(includeSubfolders = true))
        assertEquals(3700L, scan.totalBytes(includeSubfolders = true))
    }

    @Test
    fun `format labels join AZW with AZW3 and FBZ with FB2`() {
        assertEquals("AZW3", FolderScan.formatLabel("a.azw"))
        assertEquals("AZW3", FolderScan.formatLabel("a.azw3"))
        assertEquals("FB2", FolderScan.formatLabel("a.fbz"))
        assertEquals("EPUB", FolderScan.formatLabel("a.epub"))
    }

    @Test
    fun `manifest takes the chosen books and skip counts`() {
        val scan = scanOf(
            Triple("", "a.epub", 100),
            Triple("", "说明.txt", 10),
            Triple("小说", "b.epub", 200),
        )
        val manifest = FolderImportManifest.create("id", scan, includeSubfolders = false, FolderPlacement.MIRROR, null, now = 5)
        assertEquals(listOf("a.epub"), manifest.entries.map { it.name })
        assertEquals(1, manifest.skippedSmallTxt)
        assertEquals(0, manifest.done)
        assertEquals("中国文学", manifest.rootName)
    }
}
