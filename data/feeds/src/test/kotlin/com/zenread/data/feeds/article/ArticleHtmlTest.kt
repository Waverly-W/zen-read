package com.zenread.data.feeds.article

import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArticleHtmlTest {
    private val base = "https://example.com/blog/post.html"

    /** The fragment must be well-formed XML once wrapped in an XHTML body. */
    private fun assertWellFormed(fragment: String) {
        val xml = "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body>$fragment</body></html>"
        try {
            DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                .newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray()))
        } catch (e: Exception) {
            throw AssertionError("Not well-formed: ${e.message}\n$fragment", e)
        }
    }

    @Test
    fun removesScriptsStylesClassesAndEventHandlers() {
        val result = ArticleHtml.clean(
            """
            <div class="post" style="color:red" onclick="steal()">
              <script>alert(1)</script><style>p{}</style>
              <p id="x" class="lead" onmouseover="x()">Hello <b>world</b></p>
              <iframe src="https://ads.example/"></iframe>
              <a href="javascript:alert(1)">bad</a>
              <form><input name="q"><button>Go</button></form>
            </div>
            """.trimIndent(),
            base,
        )
        val html = result.html
        assertFalse(html, html.contains("script") || html.contains("alert"))
        assertFalse(html, html.contains("style") || html.contains("class") || html.contains("onclick"))
        assertFalse(html, html.contains("onmouseover") || html.contains("iframe") || html.contains("input"))
        assertFalse(html, html.contains("javascript:"))
        assertTrue(html, html.contains("<p>Hello <b>world</b></p>"))
        assertWellFormed(html)
    }

    @Test
    fun makesLinksAbsolute() {
        val result = ArticleHtml.clean(
            """<p><a href="../about">About</a> <a href="/x?a=1&b=2">X</a> <img src="img/a.png"></p>""",
            base,
        )
        assertTrue(result.html, result.html.contains("href=\"https://example.com/about\""))
        assertTrue(result.html, result.html.contains("href=\"https://example.com/x?a=1&amp;b=2\""))
        assertEquals(listOf("https://example.com/blog/img/a.png"), result.images)
        assertWellFormed(result.html)
    }

    @Test
    fun promotesLazyImages() {
        val result = ArticleHtml.clean(
            """
            <p><img data-src="https://mmbiz.qpic.cn/a/640?wx_fmt=jpeg" src="data:image/gif;base64,R0lGODlhAQABAAAAACw="></p>
            <p><img class="lazy" data-original="/img/b.jpg"></p>
            <p><img srcset="/img/c-320.jpg 320w, /img/c-1280.jpg 1280w, /img/c-640.jpg 640w"></p>
            <picture><source srcset="/img/d.webp 1x, /img/d@2x.webp 2x"><img alt="d"></picture>
            <p><img src="/img/e.png" data-src="/img/e-large.png"></p>
            """.trimIndent(),
            base,
        )
        assertEquals(
            listOf(
                "https://mmbiz.qpic.cn/a/640?wx_fmt=jpeg",
                "https://example.com/img/b.jpg",
                "https://example.com/img/c-1280.jpg",
                "https://example.com/img/d@2x.webp",
                "https://example.com/img/e-large.png",
            ),
            result.images,
        )
        assertFalse(result.html, result.html.contains("data-") || result.html.contains("srcset"))
        assertFalse(result.html, result.html.contains("<source"))
        assertWellFormed(result.html)
    }

    @Test
    fun dropsTrackingPixelsAndImagesWithoutSource() {
        val result = ArticleHtml.clean(
            """
            <p>Text<img src="https://t.example.com/open.gif" width="1" height="1"></p>
            <p><img src="https://t.example.com/pixel.gif"></p>
            <p><img src="https://t.example.com/a/1x1.png"></p>
            <p><img src="https://t.example.com/b.png" style="width:1px;height:1px"></p>
            <p><img alt="nothing"></p>
            <p><img src="https://example.com/real.jpg" width="600"></p>
            """.trimIndent(),
            base,
        )
        assertEquals(listOf("https://example.com/real.jpg"), result.images)
        assertTrue(result.html, result.html.contains("<img src=\"https://example.com/real.jpg\" alt=\"\" />"))
    }

    @Test
    fun keepsArticleStructureAndProducesXhtml() {
        val result = ArticleHtml.clean(
            """
            <section><span>微信段落一</span></section><section>段落二&nbsp;<br>换行</section>
            <h2>Sub</h2><ul><li>a<li>b</ul>
            <blockquote>q</blockquote><pre><code>x &lt; y</code></pre>
            <table><tr><th colspan="2">h</th></tr><tr><td>1<td>2</table>
            <figure><img src="f.jpg"><figcaption>cap</figcaption></figure><hr>
            <p>bad${'\u0001'}char</p>
            """.trimIndent(),
            base,
        )
        val html = result.html
        assertTrue(html, html.contains("<section><span>微信段落一</span></section>"))
        assertTrue(html, html.contains("<br />"))
        assertTrue(html, html.contains("<hr />"))
        assertTrue(html, html.contains("&#xa0;"))
        assertTrue(html, html.contains("<th colspan=\"2\">h</th>"))
        assertTrue(html, html.contains("<pre><code>x &lt; y</code></pre>"))
        assertTrue(html, html.contains("<figcaption>cap</figcaption>"))
        assertTrue(html, html.contains("badchar"))
        assertWellFormed(html)
    }
}
