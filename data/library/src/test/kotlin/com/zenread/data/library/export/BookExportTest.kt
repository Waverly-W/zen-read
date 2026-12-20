package com.zenread.data.library.export

import com.zenread.core.model.BookFormat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookExportTest {
    @Test
    fun formatsOfferOnlyWhatCanBeMade() {
        assertEquals(listOf(ExportFormat.ORIGINAL, ExportFormat.TXT), BookExports.formatsFor(BookFormat.EPUB))
        assertEquals(listOf(ExportFormat.ORIGINAL, ExportFormat.EPUB, ExportFormat.TXT), BookExports.formatsFor(BookFormat.MOBI))
        assertEquals(listOf(ExportFormat.ORIGINAL, ExportFormat.EPUB, ExportFormat.TXT), BookExports.formatsFor(BookFormat.FB2))
        assertEquals(listOf(ExportFormat.ORIGINAL), BookExports.formatsFor(BookFormat.CBZ))
    }

    @Test
    fun fileNamesDropCharactersFileSystemsRefuse() {
        assertEquals("三体 - 刘慈欣.epub", BookExports.fileName("三体", "刘慈欣", "epub"))
        assertEquals("A B - C.txt", BookExports.fileName("A/B", " C ", "txt"))
        assertEquals("Same.mobi", BookExports.fileName("Same", "Same", "mobi"))
        assertEquals("book.pdf", BookExports.fileName("...", "", "pdf"))
        assertEquals(120 + ".epub".length, BookExports.fileName("x".repeat(300), "", "epub").length)
    }

    @Test
    fun originalExtensionReadsTheFile() {
        assertEquals("azw3", BookExports.originalExtension(BookFormat.MOBI, mobiHeader(version = 8)))
        assertEquals("mobi", BookExports.originalExtension(BookFormat.MOBI, mobiHeader(version = 6)))
        assertEquals("mobi", BookExports.originalExtension(BookFormat.MOBI, ByteArray(10)))
        assertEquals("fbz", BookExports.originalExtension(BookFormat.FB2, "PK\u0003\u0004".toByteArray()))
        assertEquals("fb2", BookExports.originalExtension(BookFormat.FB2, "<?xml".toByteArray()))
        assertNull(BookExports.mobiVersion("not a book".toByteArray()))
    }

    @Test
    fun epubHasTheRequiredPartsInOrder() {
        val bytes = ByteArrayOutputStream().also { out ->
            EpubAssembler(out, "书 & 名", "作者", "zh", "urn:uuid:x").apply {
                addResource("res/1.jpg", "image/jpeg", byteArrayOf(1, 2, 3))
                addResource("res/1.jpg", "image/jpeg", byteArrayOf(1, 2, 3))
                addDocument(0, "<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>a</title></head><body><p>一</p></body></html>")
                addDocument(2, "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>b</title></head><body><svg xmlns=\"http://www.w3.org/2000/svg\"></svg></body></html>", linear = false)
                finish(listOf(ExportTocEntry("第一章", "00001.xhtml", 1), ExportTocEntry("缺失", "00002.xhtml", 1)))
            }
        }.toByteArray()
        val entries = unzip(bytes)
        assertEquals(listOf("mimetype", "META-INF/container.xml"), entries.keys.take(2))
        assertEquals(ZipEntry.STORED, firstEntryMethod(bytes))
        assertEquals("application/epub+zip", entries["mimetype"])
        val doc = entries.getValue("OEBPS/text/00001.xhtml")
        assertTrue(doc.startsWith("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<!DOCTYPE html>\n<html"))
        assertEquals(1, Regex("<\\?xml").findAll(doc).count())
        val opf = entries.getValue("OEBPS/content.opf")
        assertTrue(opf.contains("<dc:title>书 &amp; 名</dc:title>"))
        assertTrue(opf.contains("href=\"text/00003.xhtml\" media-type=\"application/xhtml+xml\" properties=\"svg\""))
        assertTrue(opf.contains("<itemref idref=\"d2\" linear=\"no\"/>"))
        assertEquals(1, Regex("res/1.jpg").findAll(opf).count())
        val nav = entries.getValue("OEBPS/nav.xhtml")
        assertTrue(nav.contains("<a href=\"text/00001.xhtml\">第一章</a>"))
        assertFalse("entries pointing at no document are dropped", nav.contains("缺失"))
    }

    @Test
    fun navNestsAnyDepth() {
        val toc = listOf(
            ExportTocEntry("1", "00001.xhtml", 1),
            ExportTocEntry("1.1", "00001.xhtml#a", 2),
            ExportTocEntry("1.1.1", "00001.xhtml#b", 3),
            ExportTocEntry("2", "00002.xhtml", 1),
            ExportTocEntry("2.1", "00002.xhtml#c", 5),
        )
        val bytes = ByteArrayOutputStream().also { out ->
            EpubAssembler(out, "T", null, "en", "id").apply {
                addDocument(0, "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>a</title></head><body/></html>")
                addDocument(1, "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>b</title></head><body/></html>")
                finish(toc)
            }
        }.toByteArray()
        val entries = unzip(bytes)
        val nav = entries.getValue("OEBPS/nav.xhtml").substringAfter("</h1>\n").substringBefore("</nav>")
        val expected = "<ol>\n" +
            "<li><a href=\"text/00001.xhtml\">1</a><ol>\n" +
            "<li><a href=\"text/00001.xhtml#a\">1.1</a><ol>\n" +
            "<li><a href=\"text/00001.xhtml#b\">1.1.1</a></li>\n" +
            "</ol>\n</li>\n</ol>\n</li>\n" +
            "<li><a href=\"text/00002.xhtml\">2</a><ol>\n" +
            "<li><a href=\"text/00002.xhtml#c\">2.1</a></li>\n" +
            "</ol>\n</li>\n</ol>\n"
        assertEquals(expected, nav)
        val ncx = entries.getValue("OEBPS/toc.ncx")
        assertEquals(Regex("<navPoint ").findAll(ncx).count(), Regex("</navPoint>").findAll(ncx).count())
        assertTrue(ncx.contains("<meta name=\"dtb:depth\" content=\"3\"/>"))
    }

    @Test
    fun withoutTocEverySectionGetsAnEntry() {
        val bytes = ByteArrayOutputStream().also { out ->
            EpubAssembler(out, "T", null, "en", "id").apply {
                addDocument(0, "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>a</title></head><body/></html>")
                addDocument(1, "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>b</title></head><body/></html>")
                finish(emptyList())
            }
        }.toByteArray()
        val nav = unzip(bytes).getValue("OEBPS/nav.xhtml")
        assertTrue(nav.contains("<a href=\"text/00001.xhtml\">1</a>"))
        assertTrue(nav.contains("<a href=\"text/00002.xhtml\">2</a>"))
    }

    @Test
    fun textPutsEachParagraphOnALine() {
        val out = StringWriter()
        TxtExportWriter(out, " 书名 ", "作者").apply {
            section(listOf("第一章", "  段落一  ", ""))
            section(emptyList())
            section(listOf("第二章"))
            close()
        }
        assertEquals("书名\n作者\n\n第一章\n  段落一\n\n第二章\n", out.toString())
    }

    private fun mobiHeader(version: Int): ByteArray {
        val bytes = ByteArray(200)
        "BOOKMOBI".toByteArray().copyInto(bytes, 60)
        val record0 = 100
        bytes[81] = record0.toByte()
        "MOBI".toByteArray().copyInto(bytes, record0 + 16)
        bytes[record0 + 36 + 3] = version.toByte()
        return bytes
    }

    private fun unzip(bytes: ByteArray): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                map[entry.name] = zip.readBytes().decodeToString()
            }
        }
        return map
    }

    private fun firstEntryMethod(bytes: ByteArray): Int =
        ZipInputStream(ByteArrayInputStream(bytes)).use { it.nextEntry!!.method }
}
