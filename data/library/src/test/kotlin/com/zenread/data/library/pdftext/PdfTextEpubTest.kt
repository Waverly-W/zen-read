package com.zenread.data.library.pdftext

import com.zenread.data.library.export.EpubAssembler
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Chapters, files and the page map of the text version (docs/pdf-reflow.md §3.4, §4). */
class PdfTextEpubTest {
    @get:Rule val folder = TemporaryFolder()

    private fun block(text: String, vararg starts: Pair<Int, Int>, kind: BlockKind = BlockKind.PARAGRAPH, size: Float = 10f) =
        PdfBlock(kind, text, starts.map { PageStart(it.first, it.second) }, size)

    private val blocks = listOf(
        block("Chapter A", 0 to 0, kind = BlockKind.HEADING, size = 16f),
        block("Text <of> A that runs over", 0 to 0, 1 to 10),
        block("", 2 to 0, kind = BlockKind.PICTURE),
        // Page 3 is empty.
        block("Chapter B", 4 to 0, kind = BlockKind.HEADING, size = 16f),
        block("Text of B", 4 to 0),
    )

    private suspend fun write(file: File, blocks: List<PdfBlock>, picture: ByteArray? = byteArrayOf(1)): PdfPageMap {
        val plan = PdfTextPlan.of(blocks, emptyList()) { a, b -> "$a-$b" }
        return file.outputStream().use { out ->
            PdfTextEpub(EpubAssembler(out, "T", null, "en", "id"), "cafe", 6, "T", "en").write(blocks, plan) { picture }
        }
    }

    @Test
    fun pagesAndPlacesFindEachOther() = runTest {
        val file = folder.newFile("a.epub")
        write(file, blocks)
        val map = PdfPageMap.read(file)!!
        assertEquals("cafe", map.pdfHash)
        assertEquals("epubcfi(/6/2!/4/2)", map.cfiFor(0))
        assertEquals("epubcfi(/6/2!/4/4/1:10)", map.cfiFor(1))
        assertEquals("epubcfi(/6/2!/4/6)", map.cfiFor(2))
        assertEquals("the empty page: what follows", "epubcfi(/6/4!/4/2)", map.cfiFor(3))
        assertEquals("past the end", map.cfiFor(4), map.cfiFor(99))
        for (page in listOf(0, 1, 2, 4)) assertEquals(page, map.pageFor(map.cfiFor(page)!!))
        assertEquals(0, map.pageFor("epubcfi(/6/2!/4/4,/1:3,/1:20)"))
        assertEquals(1, map.pageFor("epubcfi(/6/2!/4,/4/1:12,/6)"))
        assertEquals(4, map.pageFor("epubcfi(/6/4!/4/4/1:2)"))
        assertNull(map.pageFor("nonsense"))
    }

    @Test
    fun writesChaptersPicturesAndContents() = runTest {
        val file = folder.newFile("b.epub")
        write(file, blocks)
        val entries = ZipFile(file).use { zip -> zip.entries().toList().associate { it.name to zip.getInputStream(it).readBytes().decodeToString() } }
        assertEquals(2, entries.keys.count { it.startsWith("OEBPS/text/") })
        val first = entries.getValue("OEBPS/text/00001.xhtml")
        assertTrue(first, "<p data-page=\"1\">Text &lt;of&gt; A that runs over</p>" in first)
        assertTrue(first, "<img src=\"../res/page3.jpg\"" in first && "OEBPS/res/page3.jpg" in entries)
        val nav = entries.getValue("OEBPS/nav.xhtml")
        assertTrue(nav, "Chapter A" in nav && "text/00002.xhtml#b3" in nav)
    }

    @Test
    fun aPictureThatShowsNothingIsLeftOut() = runTest {
        val file = folder.newFile("c.epub")
        val map = write(file, blocks, picture = null)
        assertEquals("epubcfi(/6/4!/4/2)", map.cfiFor(2))
        assertFalse(ZipFile(file).use { zip -> zip.entries().toList().any { it.name.endsWith(".jpg") } })
    }

    @Test
    fun anOrdinaryEpubHasNoMap() {
        assertNull(PdfPageMap.read(folder.newFile("d.epub")))
        assertNull(PdfPageMap.read(File(folder.root, "missing.epub")))
    }

    @Test
    fun outlineEntriesLeadToTheirHeadings() {
        val outline = listOf(PdfOutlineEntry("1. Chapter A", 1, 0), PdfOutlineEntry("Inside", 2, 1), PdfOutlineEntry("B", 1, 4))
        val plan = PdfTextPlan.of(blocks, outline) { _, _ -> "" }
        assertEquals(listOf(0, 2, 3), plan.toc.map { it.block })
        assertEquals(listOf(PdfTextDocument(0, 3), PdfTextDocument(3, 5)), plan.documents)
    }

    @Test
    fun withoutChaptersPartsAreNamedByPages() {
        val plain = List(5) { block("x".repeat(6_000), it to 0) }
        val plan = PdfTextPlan.of(plain, emptyList()) { a, b -> "$a-$b" }
        assertEquals(listOf("0-1", "2-3", "4-4"), plan.toc.map { it.label })
        assertEquals(3, plan.documents.size)
    }

    @Test
    fun pdfPagesAreSections() {
        assertEquals(6, PdfPageMap.pdfPage(PdfPageMap.pdfCfi(6)))
        assertEquals(6, PdfPageMap.pdfPage("epubcfi(/6/14!/4/2/1:3)"))
        assertNull(PdfPageMap.pdfPage("x"))
    }
}
