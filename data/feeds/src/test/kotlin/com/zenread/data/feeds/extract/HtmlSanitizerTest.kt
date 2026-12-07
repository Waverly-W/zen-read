package com.zenread.data.feeds.extract

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlSanitizerTest {
    private val base = "https://example.com/post/1"

    private fun clean(html: String) = Jsoup.parse(HtmlSanitizer.sanitize(html, base), base)

    @Test
    fun removesActiveElements() {
        val doc = clean(
            """
            <html><head><script src="a.js"></script><meta http-equiv="Refresh" content="0;url=https://evil"></head>
            <body><p>Text</p><script>alert(1)</script><iframe src="https://x"></iframe>
            <object data="x.swf"></object><embed src="x.swf"><svg><script>alert(2)</script></svg></body></html>
            """.trimIndent(),
        )
        assertTrue(doc.select("script, iframe, object, embed").isEmpty())
        assertTrue(doc.select("meta[http-equiv]").isEmpty())
        assertEquals("Text", doc.selectFirst("p")!!.text())
        assertTrue(doc.select("svg").isNotEmpty())
    }

    @Test
    fun removesEventAttributesAndScriptUrls() {
        val doc = clean(
            """
            <body onload="x()"><a href="javascript:alert(1)" onclick="y()">a</a>
            <a href=" JaVa&#x09;Script:alert(1)">b</a><a href="/ok">c</a>
            <img src="p.jpg" onerror="z()"><form action="vbscript:x"></form></body>
            """.trimIndent(),
        )
        assertFalse(doc.body().hasAttr("onload"))
        val links = doc.select("a")
        assertFalse(links[0].hasAttr("href"))
        assertFalse(links[0].hasAttr("onclick"))
        assertFalse(links[1].hasAttr("href"))
        assertEquals("/ok", links[2].attr("href"))
        assertFalse(doc.selectFirst("img")!!.hasAttr("onerror"))
        assertEquals("p.jpg", doc.selectFirst("img")!!.attr("src"))
        assertFalse(doc.selectFirst("form")!!.hasAttr("action"))
    }

    @Test
    fun keepsTheRestOfTheDom() {
        val doc = clean(
            """
            <html lang="zh"><head><title>标题</title><meta property="og:site_name" content="站点"><style>p{color:red}</style></head>
            <body><article class="post"><h1>标题</h1><p data-x="1">第一段<b>粗体</b></p></article></body></html>
            """.trimIndent(),
        )
        assertEquals("zh", doc.selectFirst("html")!!.attr("lang"))
        assertEquals("标题", doc.title())
        assertEquals("站点", doc.selectFirst("meta[property=og:site_name]")!!.attr("content"))
        assertEquals(1, doc.select("style").size)
        assertEquals("post", doc.selectFirst("article")!!.className())
        assertEquals("第一段粗体", doc.selectFirst("p[data-x=1]")!!.text())
    }

    @Test
    fun replacesNoscriptWithItsImages() {
        val doc = clean(
            """
            <body><p>x</p>
            <img src="data:image/gif;base64,R0lGOD" data-src="lazy.jpg" class="lazy"><noscript><img src="real.jpg" alt="real"></noscript>
            <noscript><img src="alone.png"></noscript>
            <noscript>Please enable JavaScript</noscript></body>
            """.trimIndent(),
        )
        assertTrue(doc.select("noscript").isEmpty())
        val srcs = doc.select("img").map { it.attr("src") }
        assertEquals(listOf("real.jpg", "alone.png"), srcs)
        assertFalse(doc.body().text().contains("enable JavaScript"))
    }

    @Test
    fun noscriptImageWithoutPlaceholderKeepsNeighbour() {
        val doc = clean("""<body><img src="cover.jpg"><noscript><img src="real.jpg"></noscript></body>""")
        assertEquals(listOf("cover.jpg", "real.jpg"), doc.select("img").map { it.attr("src") })
    }

    @Test
    fun fillsLazyImageSources() {
        val doc = clean(
            """
            <body><img data-src="https://mmbiz.qpic.cn/mmbiz_jpg/abc/640?wx_fmt=jpeg">
            <img src="data:image/svg+xml,%3Csvg%3E" data-original="b.png"><img src="c.png" data-src="other.png"></body>
            """.trimIndent(),
        )
        assertEquals(
            listOf("https://mmbiz.qpic.cn/mmbiz_jpg/abc/640?wx_fmt=jpeg", "b.png", "c.png"),
            doc.select("img").map { it.attr("src") },
        )
    }

    @Test
    fun redeclaresCharsetAsUtf8() {
        val out = HtmlSanitizer.sanitize(
            """<html><head><meta charset="gbk"><meta http-equiv="Content-Type" content="text/html; charset=gb2312"></head><body>中文</body></html>""",
            base,
        )
        val doc = Jsoup.parse(out)
        assertEquals(listOf("utf-8"), doc.select("meta[charset]").map { it.attr("charset") })
        assertTrue(doc.select("meta[http-equiv]").isEmpty())
        assertTrue(out.contains("中文"))
    }

    @Test
    fun detectsScriptUrls() {
        assertTrue(HtmlSanitizer.isScriptUrl("javascript:void(0)"))
        assertTrue(HtmlSanitizer.isScriptUrl("  java\nscript:x"))
        assertTrue(HtmlSanitizer.isScriptUrl("DATA:text/html;base64,xx"))
        assertFalse(HtmlSanitizer.isScriptUrl("data:image/png;base64,xx"))
        assertFalse(HtmlSanitizer.isScriptUrl("https://example.com/javascript:"))
    }
}
