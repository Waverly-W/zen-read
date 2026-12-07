package com.zenread.data.feeds.save

import com.zenread.data.feeds.extract.ExtractedArticle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArticleAssemblerTest {
    private fun extracted(text: String, title: String? = "标题 - 示例站", siteName: String? = "示例站") = ExtractedArticle(
        title = title,
        byline = "作者",
        contentHtml = "<p>$text</p>",
        textContent = text,
        excerpt = null,
        siteName = siteName,
        publishedTime = "2026-12-01T08:00:00+08:00",
        lang = "zh",
        length = text.length,
    )

    @Test
    fun choosesLongerBodyWithPreferenceForExtracted() {
        assertEquals(ArticleAssembler.Body.EXTRACTED, ArticleAssembler.chooseBody(1000, 1050))
        assertEquals(ArticleAssembler.Body.FALLBACK, ArticleAssembler.chooseBody(1000, 1200))
        assertEquals(ArticleAssembler.Body.EXTRACTED, ArticleAssembler.chooseBody(1000, null))
        assertEquals(ArticleAssembler.Body.FALLBACK, ArticleAssembler.chooseBody(null, 30))
        assertNull(ArticleAssembler.chooseBody(null, 0))
        assertNull(ArticleAssembler.chooseBody(null, null))
    }

    @Test
    fun usesExtractedTextAndStripsTitle() {
        val page = LoadedPage(
            url = "https://example.com/a?utm_source=x",
            extracted = extracted("正文".repeat(200)),
            meta = PageMeta(imageUrl = "https://example.com/cover.jpg"),
        )
        val content = ArticleAssembler.assemble("https://t.example/abc", page, FallbackContent(html = "<p>摘要</p>"))!!
        assertEquals("https://example.com/a?utm_source=x", content.url)
        assertEquals("https://example.com/a", content.normalizedUrl)
        assertEquals("标题", content.title)
        assertEquals("作者", content.author)
        assertEquals("示例站", content.siteName)
        assertEquals("<p>${"正文".repeat(200)}</p>", content.html)
        assertEquals("https://example.com/cover.jpg", content.coverUrl)
        assertEquals(1796083200000L, content.publishedAt)
    }

    @Test
    fun fallsBackToFeedWhenExtractionIsShortOrMissing() {
        val feed = FallbackContent(
            html = "<p>${"全文".repeat(300)}</p>",
            title = "订阅里的标题",
            siteName = "某博客",
            publishedAt = 42L,
            coverUrl = "https://example.com/thumb.jpg",
            feedUrl = "https://example.com/feed.xml",
        )
        val short = LoadedPage("https://example.com/p", extracted("太短"), PageMeta())
        val content = ArticleAssembler.assemble("https://example.com/p", short, feed)!!
        assertEquals(feed.html, content.html)
        assertEquals("订阅里的标题", content.title)
        assertEquals(42L, content.publishedAt)

        val failed = ArticleAssembler.assemble("https://example.com/p", null, feed)!!
        assertEquals(feed.html, failed.html)
        assertEquals("https://example.com/thumb.jpg", failed.coverUrl)
        assertEquals("某博客", failed.siteName)
    }

    @Test
    fun nothingToSave() {
        assertNull(ArticleAssembler.assemble("https://example.com/p", LoadedPage("https://example.com/p", null, PageMeta()), null))
        assertNull(ArticleAssembler.assemble("https://example.com/p", null, FallbackContent(html = "  ")))
    }

    @Test
    fun parsesPageMeta() {
        val html = """
            <html><head>
            <meta property="og:title" content="OG 标题">
            <meta property="og:site_name" content="示例站">
            <meta property="og:image" content="/img/cover.png">
            <meta property="article:published_time" content="2026-11-30">
            </head><body></body></html>
        """.trimIndent()
        val meta = PageMeta.parse(html, "https://example.com/post/1")
        assertEquals(PageMeta("OG 标题", "示例站", "https://example.com/img/cover.png", "2026-11-30"), meta)
        assertEquals(1795996800000L, ArticleAssembler.parseTime(meta.publishedTime))
        assertEquals(1796083200000L, ArticleAssembler.parseTime("2026-12-01T00:00:00Z"))
        assertNull(ArticleAssembler.parseTime("yesterday"))
    }
}
