package com.zenread.data.feeds.opml

import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpmlTest {
    @Test
    fun readsNestedFoldersAndKeepsNames() {
        val opml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <opml version="1.0">
              <head><title>My feeds</title></head>
              <body>
                <outline text="Loose" title="Loose feed" type="rss" xmlUrl="https://a.example/feed" htmlUrl="https://a.example/"/>
                <outline text="Tech">
                  <outline text="B text only" type="rss" xmlUrl="https://b.example/rss?x=1&amp;y=2"/>
                  <outline title="Deep" text="Deep">
                    <outline title="C" xmlurl="https://c.example/atom.xml"/>
                  </outline>
                  <outline text="Empty folder"/>
                </outline>
              </body>
            </opml>
        """.trimIndent()

        val document = Opml.parse(opml.toByteArray())

        assertEquals("My feeds", document.title)
        assertEquals(2, document.outlines.size)
        val loose = document.outlines[0] as OpmlOutline.Feed
        assertEquals("Loose feed", loose.title)
        assertEquals("Loose", loose.text)
        assertEquals("https://a.example/", loose.htmlUrl)
        val tech = document.outlines[1] as OpmlOutline.Folder
        assertEquals("Tech", tech.name)
        assertEquals(2, tech.children.size) // the empty folder is dropped
        val b = tech.children[0] as OpmlOutline.Feed
        assertEquals("B text only", b.name)
        assertEquals("https://b.example/rss?x=1&y=2", b.xmlUrl)

        val entries = document.feeds()
        assertEquals(listOf("https://a.example/feed", "https://b.example/rss?x=1&y=2", "https://c.example/atom.xml"), entries.map { it.feed.xmlUrl })
        assertEquals(listOf(emptyList(), listOf("Tech"), listOf("Tech", "Deep")), entries.map { it.folderPath })
    }

    @Test
    fun roundTripEscapesSpecialCharacters() {
        val original = OpmlDocument(
            title = "Zen Read & friends",
            outlines = listOf(
                OpmlOutline.Folder(
                    title = "News & \"Views\"",
                    text = "News & \"Views\"",
                    children = listOf(
                        OpmlOutline.Feed(
                            title = "A <b>bold</b> 'blog'",
                            text = "A <b>bold</b> 'blog'",
                            xmlUrl = "https://example.com/feed?a=1&b=2",
                            htmlUrl = "https://example.com/?q=x&y=z",
                        ),
                    ),
                ),
                OpmlOutline.Feed(title = "中文 订阅", text = "中文 订阅", xmlUrl = "https://cn.example/rss", htmlUrl = null),
            ),
        )

        val xml = Opml.write(original)

        assertTrue(xml, xml.contains("xmlUrl=\"https://example.com/feed?a=1&amp;b=2\""))
        assertTrue(xml, xml.contains("<title>Zen Read &amp; friends</title>"))
        assertTrue(xml, !Regex("&(?!amp;|lt;|gt;|quot;|apos;|#)").containsMatchIn(xml))
        assertEquals(original, Opml.parse(xml.toByteArray()))
    }

    @Test
    fun declaredEncodingIsHonoured() {
        val opml = """<?xml version="1.0" encoding="GBK"?><opml version="2.0"><body><outline text="中文" xmlUrl="https://cn.example/rss"/></body></opml>"""

        val document = Opml.parse(opml.toByteArray(Charset.forName("GBK")))

        assertEquals("中文", (document.outlines.single() as OpmlOutline.Feed).name)
    }

    @Test(expected = OpmlParseException::class)
    fun notOpml() {
        Opml.parse("<rss version=\"2.0\"><channel/></rss>".toByteArray())
    }
}
