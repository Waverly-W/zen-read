package com.zenread.data.feeds.extract

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadabilityPrepTest {
    private fun prepared(body: String): Document =
        Jsoup.parse("<html><body>$body</body></html>").also(ReadabilityPrep::prepare)

    /** BBC News: every few paragraphs sit four `<div>`s below the list of blocks. */
    private fun bbcBlock(text: String) =
        """<div class="ssrcss-vxwoax-ComponentWrapper"><div class="ssrcss-126h8e-Spacer"><div>
           <div class="ssrcss-nqezkk-RichTextContainer" data-block="text"><p>$text one.</p><p>$text two.</p></div>
           </div></div></div>"""

    @Test
    fun wrapperChainsCollapseSoTheBlocksBecomeSiblingsOfTheirParagraphs() {
        val doc = prepared("""<article><div class="Stack">${bbcBlock("A")} ${bbcBlock("B")} ${bbcBlock("C")}</div></article>""")

        val stack = doc.selectFirst("article > div")!!
        assertEquals(3, stack.childrenSize())
        for (block in stack.children()) {
            assertEquals(listOf("p", "p"), block.children().map { it.normalName() })
            // Class hints of every level are kept.
            assertEquals(
                setOf("ssrcss-vxwoax-ComponentWrapper", "ssrcss-126h8e-Spacer", "ssrcss-nqezkk-RichTextContainer"),
                block.classNames(),
            )
        }
        assertEquals("A one. A two. B one. B two. C one. C two.", stack.text())
    }

    @Test
    fun theOuterIdWinsAndAnInnerIdIsKept() {
        val doc = prepared("""<div id="outer"><section id="inner"><p>x</p></section></div><div><div id="body"><p>y</p></div></div>""")

        assertEquals(1, doc.select("#outer").size)
        assertTrue(doc.select("#inner").isEmpty())
        assertEquals("y", doc.selectFirst("#body > p")!!.text())
    }

    @Test
    fun wrappersAroundInlineContentOrWithTheirOwnTextStay() {
        val doc = prepared(
            """<div class="container--ads"><div class="ads"><span>Advertisement</span></div></div>
               <div id="text">Lead <div><p>x</p></div></div>
               <div id="two"><div><p>a</p></div><div><p>b</p></div></div>
               <div id="list"><ul><li>a</li></ul></div>""",
        )

        assertEquals(1, doc.select("div.container--ads > div.ads > span").size)
        assertEquals(1, doc.select("#text > div > p").size)
        assertEquals(2, doc.select("#two > div").size)
        assertEquals(1, doc.select("#list > ul").size)
    }

    @Test
    fun screenReaderOnlyTextIsRemoved() {
        val doc = prepared(
            """<p><span class="visually-hidden ssrcss-i2z2ig-VisuallyHidden">By</span><span>Paul Birch</span></p>
               <figcaption><span class="ssrcss-1f39n02-VisuallyHidden e16en2lz0">Image caption, </span>A caption</figcaption>
               <p><span class="sr-only">Opens in a new window</span>Link</p>
               <p><span class="screen-reader-text">Share</span>Text</p>
               <p><span class="sr-only md:not-sr-only">Shown on large screens</span></p>
               <p><span class="md:sr-only">Shown on phones</span></p>
               <p class="hidden-tablet">Kept</p>""",
        )

        val text = doc.body().text()
        assertEquals("Paul Birch", doc.selectFirst("p")!!.text())
        assertEquals("A caption", doc.selectFirst("figcaption")!!.text())
        listOf("By", "Image caption", "Opens in a new window", "Share").forEach { assertFalse(text, text.contains(it)) }
        listOf("Link", "Text", "Shown on large screens", "Shown on phones", "Kept").forEach { assertTrue(text, text.contains(it)) }
    }

    @Test
    fun sanitizeRunsThePreparation() {
        val out = Jsoup.parse(
            HtmlSanitizer.sanitize(
                """<html><body><div><div><p><span class="visually-hidden">By</span>Text</p></div></div><script>x()</script></body></html>""",
                "https://example.com/",
                ReadabilityPrep::prepare,
            ),
        )

        assertEquals(1, out.select("body > div > p").size)
        assertEquals("Text", out.body().text())
        assertTrue(out.select("script").isEmpty())
    }
}
