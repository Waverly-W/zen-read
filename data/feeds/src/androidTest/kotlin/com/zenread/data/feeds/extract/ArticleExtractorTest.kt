package com.zenread.data.feeds.extract

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.zenread.reader.engine.BookFileRegistry
import com.zenread.reader.engine.ReaderWebViewFactory
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs the vendored Readability.js in a real offscreen WebView.
 *
 * Needs `androidTestImplementation` of androidx.test.ext:junit and androidx.test:runner, which
 * the module does not declare yet.
 */
@RunWith(AndroidJUnit4::class)
class ArticleExtractorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val extractor = ArticleExtractor(
        context,
        ReaderWebViewFactory(BookFileRegistry()),
        ArticleFetcher(OkHttpClient()),
    )

    private val url = "https://example.com/blog/2026/zen-reading"

    private val paragraph =
        "禅读是一款专注于长文阅读的应用。它把网页文章整理成干净的版面，去掉导航、广告和评论，" +
            "只留下作者真正想说的话。The reader keeps the article's own structure, headings and images, " +
            "so long essays remain pleasant to read on a small screen without distractions."

    private val html = """
        <!DOCTYPE html>
        <html lang="zh-CN"><head>
          <meta charset="gbk">
          <title>静心阅读的十个习惯 - 示例博客</title>
          <meta property="og:site_name" content="示例博客">
          <meta name="author" content="王小明">
          <meta property="article:published_time" content="2026-12-01T08:00:00Z">
          <script>document.title = 'hijacked'; window.location = 'https://evil.example/'</script>
        </head><body onload="document.body.innerHTML = ''">
          <header><nav><a href="/">首页</a> <a href="/about">关于</a> <a href="javascript:alert(1)">登录</a></nav></header>
          <div class="sidebar"><h3>热门</h3><ul><li><a href="/a">链接一</a></li><li><a href="/b">链接二</a></li></ul></div>
          <article>
            <h1>静心阅读的十个习惯</h1>
            <p class="byline">作者：王小明</p>
            ${(1..8).joinToString("\n") { "<p>第${it}段。$paragraph</p>" }}
            <img data-src="images/cover.jpg" src="data:image/gif;base64,R0lGODlhAQABAAAAACw=">
            <p>结尾段落：<a href="../related">相关文章</a></p>
          </article>
          <iframe src="https://ads.example/"></iframe>
          <footer>版权所有 © 2026 示例博客</footer>
        </body></html>
    """.trimIndent()

    @Test
    fun extractsArticle() = runBlocking {
        assumeTrue("WebView too old", extractor.isSupported)
        val article = extractor.extract(url, html)
        assertNotNull(article)
        article!!
        // The page's own <script> never ran (it would have set "hijacked"). Readability keeps the
        // " - 示例博客" suffix: it only strips it when the rest has 3+ space-separated words.
        assertTrue(article.title, article.title.orEmpty().startsWith("静心阅读的十个习惯"))
        assertEquals("示例博客", article.siteName)
        assertEquals("2026-12-01T08:00:00Z", article.publishedTime)
        assertEquals("zh-CN", article.lang)
        assertTrue(article.byline.orEmpty().contains("王小明"))
        assertTrue(article.textContent.contains("第1段。禅读是一款专注于长文阅读的应用"))
        assertTrue(article.textContent.contains("第8段"))
        assertFalse(article.textContent.contains("链接一"))
        assertFalse(article.textContent.contains("版权所有"))
        assertTrue(article.length >= article.textContent.trim().length)
        // Relative URLs resolve against the page URL; the lazy image got its real source.
        assertTrue(article.contentHtml, article.contentHtml.contains("https://example.com/blog/2026/images/cover.jpg"))
        assertTrue(article.contentHtml, article.contentHtml.contains("https://example.com/blog/related"))
    }

    @Test
    fun reportsReaderability() = runBlocking {
        assumeTrue("WebView too old", extractor.isSupported)
        assertTrue(extractor.isProbablyReaderable(url, html))
        assertFalse(extractor.isProbablyReaderable(url, "<html><body><nav><a href='/'>Home</a></nav></body></html>"))
    }

    @Test
    fun returnsNullWithoutArticle() = runBlocking {
        assumeTrue("WebView too old", extractor.isSupported)
        // Readability gives up (returns null) on an empty body.
        val article = extractor.extract(url, "<html><head><title>t</title></head><body></body></html>")
        assertTrue(article == null || article.textContent.isBlank())
    }

    @Test
    fun concurrentCallsAreSerialised() = runBlocking {
        assumeTrue("WebView too old", extractor.isSupported)
        val results = List(3) { async { extractor.extract(url, html) } }.map { it.await() }
        results.forEach { assertTrue(it?.title.orEmpty().startsWith("静心阅读的十个习惯")) }
    }
}
