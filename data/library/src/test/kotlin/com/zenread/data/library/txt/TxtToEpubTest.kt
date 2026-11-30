package com.zenread.data.library.txt

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element

private fun parseXml(xml: String, name: String): Document = try {
    DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray()))
} catch (e: Exception) {
    throw AssertionError("$name is not well-formed: ${e.message}\n$xml", e)
}

class TxtToEpubTest {
    private class Epub(val bytes: ByteArray, val result: TxtConversion) {
        val entries: LinkedHashMap<String, String> = LinkedHashMap<String, String>().also { map ->
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    map[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
                }
            }
        }

        val documents get() = entries.filterKeys { it.startsWith("OEBPS/text/") }.map { (name, xml) -> parseXml(xml, name) }

        fun parse(name: String): Document = parseXml(entries.getValue(name), name)
    }

    private fun convert(text: String, name: String = "书.txt", charset: Charset = Charsets.UTF_8): Epub {
        val input = text.toByteArray(charset)
        val out = ByteArrayOutputStream()
        val result = TxtToEpub.convert(name, { ByteArrayInputStream(input) }, out)
        return Epub(out.toByteArray(), result)
    }

    private fun Document.texts(tag: String): List<String> {
        val nodes = getElementsByTagNameNS("*", tag)
        return (0 until nodes.length).map { nodes.item(it).textContent }
    }

    private fun paragraph(i: Int) = "\u3000\u3000这是第${i}段正文，内容足够长，用来让每一章都超过一百个字符，避免被当成误判的标题。".repeat(2)

    private val novel = buildString {
        appendLine("书名：测试")
        appendLine()
        appendLine("第一卷 起始")
        appendLine("第一章 少年")
        repeat(5) { appendLine(paragraph(it)) }
        appendLine("第二章 出山")
        repeat(5) { appendLine(paragraph(it)) }
        appendLine("第二卷 归来")
        appendLine("第三章 a < b & c")
        repeat(5) { appendLine(paragraph(it)) }
        appendLine("后记")
        appendLine("谢谢阅读。")
    }

    @Test
    fun `same input gives identical bytes`() {
        val first = convert(novel)
        val second = convert(novel)
        assertArrayEquals(first.bytes, second.bytes)
        assertNotEquals(first.bytes.toList(), convert(novel + "多一行").bytes.toList())
    }

    @Test
    fun `mimetype is the first entry and stored`() {
        val bytes = convert(novel).bytes
        fun u16(at: Int) = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)
        assertEquals("PK\u0003\u0004", String(bytes, 0, 4, Charsets.ISO_8859_1))
        assertEquals(ZipEntry.STORED, u16(8))
        assertEquals(8, u16(26))
        assertEquals(0, u16(28))
        assertEquals("mimetypeapplication/epub+zip", String(bytes, 30, 28, Charsets.US_ASCII))
    }

    @Test
    fun `entries are well-formed and complete`() {
        val epub = convert(novel)
        val names = epub.entries.keys.toList()
        assertEquals(listOf("mimetype", "META-INF/container.xml"), names.take(2))
        assertTrue(names.containsAll(listOf("OEBPS/content.opf", "OEBPS/nav.xhtml", "OEBPS/toc.ncx", "OEBPS/style.css")))
        for (name in names.filter { it.endsWith(".xml") || it.endsWith(".opf") || it.endsWith(".ncx") || it.endsWith(".xhtml") }) {
            epub.parse(name)
        }

        val opf = epub.parse("OEBPS/content.opf")
        assertEquals(listOf("书"), opf.texts("title"))
        assertEquals(listOf("zh"), opf.texts("language"))
        assertTrue(opf.texts("identifier").single().startsWith("urn:uuid:"))
        val spine = opf.getElementsByTagNameNS("*", "itemref").length
        assertEquals(epub.result.documents, spine)
        assertEquals(spine, epub.entries.keys.count { it.startsWith("OEBPS/text/") })
    }

    @Test
    fun `headings become a two-level toc`() {
        val epub = convert(novel)
        assertTrue(epub.result.headingsFound)
        val nav = epub.parse("OEBPS/nav.xhtml")
        assertEquals(
            listOf("第一卷 起始", "第一章 少年", "第二章 出山", "第二卷 归来", "第三章 a < b & c", "后记"),
            nav.texts("a"),
        )
        // Two volumes at the top level, each with its own nested list.
        val top = nav.getElementsByTagNameNS("*", "nav").item(0).childNodes
        val outer = (0 until top.length).map { top.item(it) }.filterIsInstance<Element>().single { it.localName == "ol" }
        val items = (0 until outer.childNodes.length).map { outer.childNodes.item(it) }.filterIsInstance<Element>()
        assertEquals(2, items.size)

        val ncx = epub.parse("OEBPS/toc.ncx")
        assertEquals(nav.texts("a"), ncx.texts("text").drop(1))
        assertEquals(2, ncx.getElementsByTagNameNS("*", "navMap").item(0).childNodes.let { nodes ->
            (0 until nodes.length).count { (nodes.item(it) as? Element)?.localName == "navPoint" }
        })

        val docs = epub.documents
        // Leading text "书名：测试" is an untitled section.
        assertEquals(listOf("书名：测试"), docs.first().texts("p"))
        assertTrue(docs.first().texts("h2").isEmpty())
        assertEquals(listOf("第一卷 起始"), docs[1].texts("h1"))
        assertEquals(listOf("第一章 少年"), docs[2].texts("h2"))
        // Indentation is trimmed; escaped text round-trips.
        assertTrue(docs[2].texts("p").first().startsWith("这是第0段"))
        assertEquals(listOf("第三章 a < b & c"), docs[5].texts("h2"))
        assertEquals(listOf("谢谢阅读。"), docs.last().texts("p"))
    }

    @Test
    fun `gbk input converts like utf-8`() {
        val utf8 = convert(novel)
        val gbk = convert(novel, charset = Charset.forName("GBK"))
        assertEquals("GB18030", gbk.result.charset)
        assertEquals(utf8.entries.filterKeys { it != "OEBPS/content.opf" && it != "OEBPS/toc.ncx" },
            gbk.entries.filterKeys { it != "OEBPS/content.opf" && it != "OEBPS/toc.ncx" })
        // Different source bytes, different identifier.
        assertNotEquals(utf8.entries["OEBPS/content.opf"], gbk.entries["OEBPS/content.opf"])
    }

    @Test
    fun `text without headings is split into numbered parts`() {
        val line = "It was a bright cold day in April, and the clocks were striking thirteen. ".repeat(2)
        val text = (1..400).joinToString("\n") { line }
        val epub = convert(text, "1984.txt")
        assertFalse(epub.result.headingsFound)
        assertEquals("en", epub.result.language)
        val titles = epub.parse("OEBPS/nav.xhtml").texts("a")
        assertEquals((1..titles.size).map { it.toString() }, titles)
        assertTrue(titles.size >= 5)
        for (doc in epub.documents) {
            val chars = doc.texts("p").sumOf { it.length }
            assertTrue("part has $chars chars", chars <= TxtToEpub.PART_CHARS + line.length)
        }
        assertEquals(text.length - 399 - 400, epub.documents.sumOf { d -> d.texts("p").sumOf { it.length } })
    }

    @Test
    fun `a short text without headings is one part named after the book`() {
        val epub = convert("Just a note.\nSecond line.", "notes.TXT")
        assertEquals(listOf("notes"), epub.parse("OEBPS/nav.xhtml").texts("a"))
        assertEquals(1, epub.result.documents)
    }

    @Test
    fun `very long chapters continue in further documents`() {
        val text = "Chapter 1\n" + (1..600).joinToString("\n") { "Line $it of a very long chapter that never ends. ".repeat(2) }
        val epub = convert(text, "long.txt")
        assertTrue(epub.result.headingsFound)
        assertEquals(1, epub.result.tocEntries)
        assertTrue(epub.result.documents >= 3)
        val docs = epub.documents
        assertEquals(listOf("Chapter 1"), docs.first().texts("h2"))
        assertTrue(docs.drop(1).all { it.texts("h2").isEmpty() })
        assertTrue(docs.all { d -> d.texts("p").sumOf { it.length } <= TxtToEpub.MAX_DOCUMENT_CHARS + 200 })
    }

    @Test
    fun `invalid characters are stripped from the output`() {
        val epub = convert("第一章 开\u0001始\n正文\u0007内容\uFFFE" + "。".repeat(200))
        val doc = epub.documents.single()
        assertEquals(listOf("第一章 开始"), doc.texts("h2"))
        assertTrue(doc.texts("p").single().startsWith("正文内容。"))
    }

    @Test
    fun `title and author come from the file name`() {
        assertEquals("斗破苍穹" to "天蚕土豆", TxtToEpub.titleAndAuthor("《斗破苍穹》作者：天蚕土豆.txt"))
        assertEquals("My Book" to null, TxtToEpub.titleAndAuthor("My Book.txt"))
        val opf = convert(novel, "《斗破苍穹》作者：天蚕土豆.txt").parse("OEBPS/content.opf")
        assertEquals(listOf("天蚕土豆"), opf.texts("creator"))
    }

    @Test
    fun `an empty file is rejected`() {
        val error = runCatching { convert(" \n\u3000\n") }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertNull(runCatching { convert("x") }.exceptionOrNull())
    }
}
