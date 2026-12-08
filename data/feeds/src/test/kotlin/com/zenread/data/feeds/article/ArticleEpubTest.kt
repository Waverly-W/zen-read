package com.zenread.data.feeds.article

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.ZoneOffset
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element

class ArticleEpubTest {
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 9, 9)

    private val article = ArticleContent(
        url = "https://example.com/2026/12/post?utm_source=rss&id=7",
        normalizedUrl = "https://example.com/2026/12/post?id=7",
        title = "一篇文章 & <测试>",
        author = "张三",
        siteName = "示例站",
        publishedAt = 1_765_065_600_000L, // 2025-12-07T00:00:00Z
        html = """
            <h1>一篇文章 &amp; &lt;测试&gt;</h1>
            <p>第一段正文，包含<a href="/other">相对链接</a>。</p>
            <p><img data-src="https://cdn.example.com/a.png" alt="图一"></p>
            <p><img src="https://cdn.example.com/b.jpg"></p>
            <p><a href="https://example.com/big"><img src="https://cdn.example.com/missing.jpg"></a></p>
            <p><img src="https://cdn.example.com/a.png"></p>
            <script>alert(1)</script>
        """.trimIndent(),
        coverUrl = "https://cdn.example.com/cover.jpg",
    )

    private val source = ImageSource { url, _ ->
        when (url) {
            "https://cdn.example.com/a.png" -> png
            "https://cdn.example.com/b.jpg" -> jpeg
            "https://cdn.example.com/cover.jpg" -> jpeg + byteArrayOf(1)
            else -> null
        }
    }

    private class Epub(val bytes: ByteArray, val result: ArticleEpubResult) {
        val order = ArrayList<String>()
        val methods = HashMap<String, Int>()
        val entries: Map<String, ByteArray> = LinkedHashMap<String, ByteArray>().also { map ->
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    order += entry.name
                    methods[entry.name] = entry.method
                    map[entry.name] = zip.readBytes()
                }
            }
        }

        fun text(name: String) = entries.getValue(name).toString(Charsets.UTF_8)

        fun xml(name: String): Document = try {
            DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                .newDocumentBuilder().parse(ByteArrayInputStream(entries.getValue(name)))
        } catch (e: Exception) {
            throw AssertionError("$name is not well-formed: ${e.message}\n${text(name)}", e)
        }
    }

    private fun build(content: ArticleContent = article, images: ImageSource? = source): Epub {
        val out = ByteArrayOutputStream()
        val result = ArticleEpub.write(content, images, out, ZoneOffset.UTC)
        return Epub(out.toByteArray(), result)
    }

    private fun Document.elements(ns: String, name: String): List<Element> {
        val list = getElementsByTagNameNS(ns, name)
        return (0 until list.length).map { list.item(it) as Element }
    }

    private val opfNs = "http://www.idpf.org/2007/opf"
    private val dcNs = "http://purl.org/dc/elements/1.1/"
    private val xhtmlNs = "http://www.w3.org/1999/xhtml"

    @Test
    fun outputIsReproducible() {
        val a = build()
        val b = build()
        assertArrayEquals(a.bytes, b.bytes)
        val preview1 = build(images = null)
        val preview2 = build(images = null)
        assertArrayEquals(preview1.bytes, preview2.bytes)
        assertNotEquals(a.bytes.size, preview1.bytes.size)
    }

    @Test
    fun hasTheEpubLayout() {
        val epub = build()
        assertEquals("mimetype", epub.order.first())
        assertEquals(ZipEntry.STORED, epub.methods["mimetype"])
        assertEquals("application/epub+zip", epub.text("mimetype"))
        assertTrue(epub.order.containsAll(
            listOf(
                "META-INF/container.xml", "OEBPS/text/00001.xhtml", "OEBPS/style.css",
                "OEBPS/nav.xhtml", "OEBPS/toc.ncx", "OEBPS/content.opf",
            ),
        ))
        epub.xml("META-INF/container.xml")
        epub.xml("OEBPS/toc.ncx")
        for (name in epub.order) {
            if (name.endsWith(".xhtml") || name.endsWith(".opf") || name.endsWith(".ncx")) epub.xml(name)
        }
    }

    @Test
    fun opfCarriesArticleMetadata() {
        val epub = build()
        val opf = epub.xml("OEBPS/content.opf")
        fun dc(name: String) = opf.elements(dcNs, name).map { it.textContent }
        assertEquals(listOf("一篇文章 & <测试>"), dc("title"))
        assertEquals(listOf("张三"), dc("creator"))
        assertEquals(listOf("示例站"), dc("publisher"))
        assertEquals(listOf(article.url), dc("source"))
        assertEquals(listOf("2025-12-07"), dc("date"))
        assertEquals(listOf("zh"), dc("language"))
        val id = dc("identifier").single()
        assertTrue(id, Regex("urn:uuid:[0-9a-f]{8}-[0-9a-f]{4}-5[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(id))

        // The identifier depends only on the normalised URL.
        val other = build(article.copy(url = "https://example.com/2026/12/post?id=7&from=x", title = "Changed"))
        assertEquals(id, other.xml("OEBPS/content.opf").elements(dcNs, "identifier").single().textContent)
        val different = build(article.copy(normalizedUrl = "https://example.com/other"))
        assertNotEquals(id, different.xml("OEBPS/content.opf").elements(dcNs, "identifier").single().textContent)

        val modified = opf.elements(opfNs, "meta").first { it.getAttribute("property") == "dcterms:modified" }
        assertEquals("2000-01-01T00:00:00Z", modified.textContent)

        val items = opf.elements(opfNs, "item").associateBy { it.getAttribute("href") }
        assertEquals("nav", items.getValue("nav.xhtml").getAttribute("properties"))
        assertEquals("application/xhtml+xml", items.getValue("text/00001.xhtml").getAttribute("media-type"))
        val spine = opf.elements(opfNs, "itemref").map { it.getAttribute("idref") }
        assertEquals(listOf(items.getValue("text/00001.xhtml").getAttribute("id")), spine)
        // Every manifest item exists in the archive.
        for (href in items.keys) assertTrue(href, "OEBPS/$href" in epub.entries)
    }

    @Test
    fun navAndNcxPointAtTheChapter() {
        val epub = build()
        val nav = epub.xml("OEBPS/nav.xhtml")
        val navEl = nav.elements(xhtmlNs, "nav").single()
        assertEquals("toc", navEl.getAttributeNS("http://www.idpf.org/2007/ops", "type"))
        val links = nav.elements(xhtmlNs, "a")
        assertEquals(listOf("text/00001.xhtml"), links.map { it.getAttribute("href") })
        assertEquals("一篇文章 & <测试>", links.single().textContent)
        val ncx = epub.xml("OEBPS/toc.ncx")
        val content = ncx.getElementsByTagNameNS("http://www.daisy.org/z3986/2005/ncx/", "content")
        assertEquals(1, content.length)
        assertEquals("text/00001.xhtml", (content.item(0) as Element).getAttribute("src"))
    }

    @Test
    fun chapterStartsWithKickerTitleBylineAndSourceLink() {
        val epub = build()
        val chapter = epub.xml("OEBPS/text/00001.xhtml")
        val h1 = chapter.elements(xhtmlNs, "h1")
        // The duplicate title at the top of the body is removed.
        assertEquals(listOf("一篇文章 & <测试>"), h1.map { it.textContent })
        val paragraphs = chapter.elements(xhtmlNs, "p")
        assertEquals("kicker", paragraphs[0].getAttribute("class"))
        assertEquals("示例站", paragraphs[0].textContent)
        assertEquals("byline", paragraphs[1].getAttribute("class"))
        assertEquals("张三 · 2025-12-07", paragraphs[1].textContent)
        val spans = paragraphs[1].getElementsByTagNameNS(xhtmlNs, "span")
        assertEquals("author", (spans.item(0) as Element).getAttribute("class"))
        assertEquals("date", (spans.item(spans.length - 1) as Element).getAttribute("class"))
        val source = paragraphs[2].getElementsByTagNameNS(xhtmlNs, "a").item(0) as Element
        assertEquals(article.url, source.getAttribute("href"))
        assertEquals("原文链接", source.textContent)
        val text = epub.text("OEBPS/text/00001.xhtml")
        assertTrue(text, text.contains("href=\"https://example.com/other\""))
        assertFalse(text, text.contains("script"))
    }

    @Test
    fun nestedTitleRepeatedBeforeTheTextIsRemoved() {
        val epub = build(
            article.copy(
                title = "Pochettino's tactics need time",
                html = """<div id="readability-page-1"><div><figure><img src="https://cdn.example.com/a.png"></figure>
                    <h1>Pochettino’s  tactics need time</h1><p>Body.</p><h2>Pochettino's tactics need time</h2></div></div>""",
            ),
        )
        val chapter = epub.xml("OEBPS/text/00001.xhtml")

        assertEquals(listOf("Pochettino's tactics need time"), chapter.elements(xhtmlNs, "h1").map { it.textContent })
        // A heading after text is part of the article.
        assertEquals(1, chapter.elements(xhtmlNs, "h2").size)
    }

    @Test
    fun headingThatDiffersFromTheTitleStays() {
        val epub = build(article.copy(html = "<div><h1>Another headline</h1><p>Body.</p></div>"))

        assertEquals(listOf("一篇文章 & <测试>", "Another headline"), epub.xml("OEBPS/text/00001.xhtml").elements(xhtmlNs, "h1").map { it.textContent })
    }

    @Test
    fun packsImagesAndFallsBackToLinks() {
        val epub = build()
        val opf = epub.xml("OEBPS/content.opf")
        val images = opf.elements(opfNs, "item").filter { it.getAttribute("href").startsWith("images/") }
        // Cover first, then a.png and b.jpg; a.png is used twice but packed once.
        assertEquals(
            listOf("images/00001.jpg" to "image/jpeg", "images/00002.png" to "image/png", "images/00003.jpg" to "image/jpeg"),
            images.map { it.getAttribute("href") to it.getAttribute("media-type") },
        )
        assertEquals("cover-image", images[0].getAttribute("properties"))
        val coverMeta = opf.elements(opfNs, "meta").single { it.getAttribute("name") == "cover" }
        assertEquals(images[0].getAttribute("id"), coverMeta.getAttribute("content"))
        assertArrayEquals(png, epub.entries.getValue("OEBPS/images/00002.png"))
        assertEquals(ZipEntry.STORED, epub.methods["OEBPS/images/00002.png"])

        val chapter = epub.xml("OEBPS/text/00001.xhtml")
        val srcs = chapter.elements(xhtmlNs, "img").map { it.getAttribute("src") }
        assertEquals(listOf("../images/00002.png", "../images/00003.jpg", "../images/00002.png"), srcs)
        // The failed image was inside a link already, so it became its alt text.
        val text = epub.text("OEBPS/text/00001.xhtml")
        assertFalse(text, text.contains("missing.jpg"))
        assertTrue(text, text.contains("<a href=\"https://example.com/big\">[图片]</a>"))
        assertEquals(ArticleEpubResult("zh", 3, 1, 0, true), epub.result)
    }

    @Test
    fun failedImageOutsideALinkBecomesALinkToTheOriginal() {
        val epub = build(article.copy(coverUrl = null), ImageSource { url, _ -> if (url.endsWith("b.jpg")) jpeg else null })
        val text = epub.text("OEBPS/text/00001.xhtml")
        assertTrue(text, text.contains("<a href=\"https://cdn.example.com/a.png\">图一</a>"))
        // Without og:image the first packed body image is the cover.
        val opf = epub.xml("OEBPS/content.opf")
        val cover = opf.elements(opfNs, "item").single { it.getAttribute("properties") == "cover-image" }
        assertEquals("images/00001.jpg", cover.getAttribute("href"))
    }

    @Test
    fun throwingSourceAndOversizedOrUnknownImagesAreLinked() {
        val big = ByteArray((ArticleEpub.MAX_IMAGE_BYTES + 1).toInt()).also { png.copyInto(it) }
        val epub = build(
            article.copy(coverUrl = null),
            ImageSource { url, _ ->
                when {
                    url.endsWith("a.png") -> big
                    url.endsWith("b.jpg") -> "<html>not an image</html>".toByteArray()
                    else -> error("network down")
                }
            },
        )
        assertTrue(epub.entries.keys.none { it.startsWith("OEBPS/images/") })
        assertFalse(epub.result.hasCover)
        assertEquals(4, epub.result.linkedImages)
        val opf = epub.text("OEBPS/content.opf")
        assertFalse(opf, opf.contains("name=\"cover\""))
    }

    @Test
    fun stopsPackingAfterTheLimit() {
        val html = (1..ArticleEpub.MAX_IMAGES + 5).joinToString("") { "<p><img src=\"https://cdn.example.com/$it.png\"></p>" }
        val epub = build(article.copy(html = html, coverUrl = null), ImageSource { _, _ -> png })
        assertEquals(ArticleEpub.MAX_IMAGES, epub.entries.keys.count { it.startsWith("OEBPS/images/") })
        assertEquals(5, epub.result.linkedImages)
    }

    @Test
    fun previewKeepsRemoteImagesAndHasNoCover() {
        val epub = build(images = null)
        assertTrue(epub.entries.keys.none { it.startsWith("OEBPS/images/") })
        val chapter = epub.xml("OEBPS/text/00001.xhtml")
        assertEquals(
            listOf(
                "https://cdn.example.com/a.png", "https://cdn.example.com/b.jpg",
                "https://cdn.example.com/missing.jpg", "https://cdn.example.com/a.png",
            ),
            chapter.elements(xhtmlNs, "img").map { it.getAttribute("src") },
        )
        val opf = epub.xml("OEBPS/content.opf")
        val chapterItem = opf.elements(opfNs, "item").single { it.getAttribute("href") == "text/00001.xhtml" }
        assertEquals("remote-resources", chapterItem.getAttribute("properties"))
        assertFalse(epub.text("OEBPS/content.opf").contains("cover"))
        assertEquals(4, epub.result.remoteImages)
    }

    @Test
    fun minimalArticleWithoutOptionalFields() {
        val epub = build(
            ArticleContent(
                url = "https://example.com/a",
                normalizedUrl = "https://example.com/a",
                title = "Plain English title",
                author = null,
                siteName = null,
                publishedAt = null,
                html = "<p>Just some text in English.</p>",
                coverUrl = null,
            ),
        )
        val opf = epub.xml("OEBPS/content.opf")
        assertEquals("en", opf.elements(dcNs, "language").single().textContent)
        assertTrue(opf.elements(dcNs, "creator").isEmpty())
        assertTrue(opf.elements(dcNs, "publisher").isEmpty())
        assertTrue(opf.elements(dcNs, "date").isEmpty())
        val text = epub.text("OEBPS/text/00001.xhtml")
        assertFalse(text, text.contains("byline"))
        assertTrue(text, text.contains("Original article"))
        assertNull(opf.elements(opfNs, "meta").firstOrNull { it.getAttribute("name") == "cover" })
    }

    @Test
    fun okHttpSourceSendsRefererAndEnforcesTheLimit() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse.Builder().body(Buffer().write(png)).build())
            server.enqueue(MockResponse.Builder().code(404).build())
            server.enqueue(MockResponse.Builder().body(Buffer().write(ByteArray(64))).build())
            server.start()
            val source = OkHttpImageSource(OkHttpClient(), maxBytes = 32)
            assertArrayEquals(png, source.fetch(server.url("/a.png").toString(), "https://example.com/post"))
            assertEquals("https://example.com/post", server.takeRequest().headers["Referer"])
            assertNull(source.fetch(server.url("/b.png").toString(), "https://example.com/post"))
            assertNull(source.fetch(server.url("/c.png").toString(), "https://example.com/post"))
            assertNull(source.fetch("not a url", "https://example.com/post"))
        }
        assertEquals("https://mp.weixin.qq.com/", OkHttpImageSource.refererFor("mmbiz.qpic.cn", "https://mp.weixin.qq.com/s/x"))
        assertEquals("https://a.com/p", OkHttpImageSource.refererFor("cdn.a.com", "https://a.com/p"))
    }
}
