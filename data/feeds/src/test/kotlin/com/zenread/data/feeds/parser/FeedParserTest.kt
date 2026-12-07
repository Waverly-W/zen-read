package com.zenread.data.feeds.parser

import java.nio.charset.Charset
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixtures named `capy-*` are copied unchanged from Capy Reader's
 * rssparser/src/test/resources (https://github.com/jocmp/capyreader, GPL-3.0, at 7639ad30).
 */
class FeedParserTest {
    private val fetchedAt = Instant.parse("2026-12-07T00:00:00Z").toEpochMilli()

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream("feeds/$name")) { name }.use { it.readBytes() }

    private fun millis(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test
    fun rss2WithItunes() {
        val feed = FeedParser.parse(fixture("capy-rss-itunes.xml"), feedUrl = "https://joeroganexp.libsyn.com/rss", fetchedAt = fetchedAt)

        assertEquals(FeedFormat.RSS, feed.format)
        assertEquals("The Joe Rogan Experience", feed.title)
        assertEquals("https://www.joerogan.com/", feed.siteUrl)
        assertEquals("http://static.libsyn.com/p/assets/7/1/f/3/71f3014e14ef2722/JREiTunesImage2.jpg", feed.iconUrl)
        val item = feed.items.single()
        assertEquals("00a5d989b6b2cd8267cf8239f3b5585c", item.id)
        assertEquals("#1109 - Matthew Walker", item.title)
        assertEquals("http://traffic.libsyn.com/joeroganexp/p1109.mp3", item.url)
        assertEquals("Joe Rogan", item.author)
        assertEquals("http://static.libsyn.com/p/assets/6/f/b/6/6fb68f57fbe00fb1/JRE1109.jpg", item.imageUrl)
        assertEquals(millis("2018-04-25T22:37:10Z"), item.publishedAt)
        assertTrue(item.publishedAtFromFeed)
        assertTrue(item.summary!!.startsWith("Matthew Walker is Professor of Neuroscience"))
        val audio = item.enclosures.single()
        assertEquals("http://traffic.libsyn.com/joeroganexp/p1109.mp3?dest-id=19997", audio.url)
        assertEquals("audio/mpeg", audio.type)
        assertEquals(118001817L, audio.lengthBytes)
        assertEquals(2 * 3600L + 2 * 60 + 35, audio.durationSeconds)
    }

    @Test
    fun rss2ContentEncodedAndThumb() {
        val feed = FeedParser.parse(fixture("capy-rss-media-thumbnail.xml"), fetchedAt = fetchedAt)
        val item = feed.items.single()

        assertEquals("https://www.hdblog.it/new_files/templates/theme_darklight/img/logos_wt/logohd.png", feed.iconUrl)
        assertEquals("https://www.hdblog.it/feed/", feed.selfUrl)
        assertEquals("http://www.hdblog.it/?p=573063", item.id)
        assertEquals("HDblog.it", item.author)
        assertEquals(listOf("Android", "Fairphone"), item.categories)
        assertEquals("https://hd2.tudocdn.net/1113460?w=180&h=180&ext=file.jpg", item.imageUrl)
        assertTrue(item.contentHtml!!.contains("<strong>ciclo di vita lungo</strong>"))
        assertEquals("Due fotocamere da 50MP sul retro, 5 anni di garanzia e 10 moduli sostituibili.", item.summary)
        assertEquals(millis("2023-09-02T09:05:00Z"), item.publishedAt)
    }

    @Test
    fun atom() {
        val feed = FeedParser.parse(fixture("capy-atom-example.xml"), fetchedAt = fetchedAt)

        assertEquals(FeedFormat.ATOM, feed.format)
        assertEquals("Example Feed", feed.title)
        assertEquals("A subtitle.", feed.description)
        assertEquals("http://example.org/", feed.siteUrl)
        assertEquals("http://example.org/feed/", feed.selfUrl)
        val entry = feed.items.single()
        assertEquals("urn:uuid:1225c695-cfb8-4ebb-aaaa-80da344efa6a", entry.id)
        // rel=alternate wins over the unlabelled link and rel=edit.
        assertEquals("http://example.org/2003/12/13/atom03.html", entry.url)
        assertEquals("John Doe", entry.author)
        assertEquals("<p>This is the entry content.</p>", entry.contentHtml)
        assertEquals("Some text.", entry.summary)
        assertEquals(millis("2003-12-13T18:30:02Z"), entry.publishedAt)
    }

    @Test
    fun atomYouTubeMediaGroup() {
        val feed = FeedParser.parse(fixture("capy-atom-youtube.xml"), fetchedAt = fetchedAt)

        assertEquals("Digital Foundry", feed.title)
        assertEquals("https://www.youtube.com/channel/UC9PBzalIcEQCsiIkq36PyUA", feed.siteUrl)
        assertEquals(15, feed.items.size)
        val first = feed.items.first()
        assertEquals("yt:video:W_S7iKZZdHw", first.id)
        assertEquals("https://www.youtube.com/watch?v=W_S7iKZZdHw", first.url)
        assertEquals("https://i4.ytimg.com/vi/W_S7iKZZdHw/hqdefault.jpg", first.imageUrl)
        assertEquals("Digital Foundry", first.author)
        assertTrue(first.summary!!.startsWith("As the holiday period begins to unwind"))
        assertEquals(millis("2025-01-01T16:07:24Z"), first.publishedAt)
    }

    @Test
    fun rdf() {
        val feed = FeedParser.parse(fixture("capy-rdf-distrowatch.xml"), fetchedAt = fetchedAt)

        assertEquals(FeedFormat.RDF, feed.format)
        assertEquals("DistroWatch.com: DistroWatch Weekly", feed.title)
        assertEquals("https://distrowatch.com/images/other/dw.png", feed.iconUrl)
        assertEquals(10, feed.items.size)
        val first = feed.items.first()
        assertEquals("https://distrowatch.com/weekly.php?issue=20240819", first.id)
        assertEquals("DistroWatch Weekly, Issue 1084", first.title)
        assertEquals(listOf("weekly"), first.categories)
        assertTrue(first.summary!!.startsWith("The DistroWatch Weekly news feed is brought to you by TUXEDO COMPUTERS."))
        assertTrue(first.contentHtml!!.contains("<a href=\"https://www.tuxedocomputers.com/\">"))
        assertEquals(millis("2024-08-19T00:03:40Z"), first.publishedAt)
    }

    @Test
    fun jsonFeed() {
        val feed = FeedParser.parse(fixture("capy-json-npr.json"), fetchedAt = fetchedAt)

        assertEquals(FeedFormat.JSON_FEED, feed.format)
        assertEquals("World", feed.title)
        assertEquals("https://feeds.npr.org/1004/feed.json", feed.selfUrl)
        assertEquals("https://media.npr.org/images/stations/nprone_logos/npr.png", feed.iconUrl)
        assertEquals(23, feed.items.size)
        val first = feed.items.first()
        assertEquals("1198913145", first.id)
        assertEquals("Eggs and Bananas: Life after a Russian prison", first.title)
        assertEquals("NPR", first.author)
        assertTrue(first.imageUrl!!.endsWith("gettyimages-2164266488-3743ec7bca7a3dfe2a1d959d7913440c39d73824.jpg"))
        assertEquals(millis("2024-08-27T00:32:01Z"), first.publishedAt)
        val audio = first.enclosures.single()
        assertEquals("audio/mp3", audio.type)
        assertEquals(676L, audio.durationSeconds)
    }

    @Test
    fun gbkDeclaredInXmlDeclaration() {
        val bytes = fixture("gbk.xml")
        // Sanity: the fixture really is GBK, not UTF-8.
        assertFalse(String(bytes, Charsets.UTF_8).contains("中文博客"))

        val feed = FeedParser.parse(bytes, httpCharset = null, fetchedAt = fetchedAt)

        assertEquals("中文博客", feed.title)
        assertEquals("用 GBK 编码的订阅源", feed.description)
        val item = feed.items.single()
        assertEquals("第一篇：你好，世界", item.title)
        assertEquals("<p>这是正文，含有生僻字：镕</p>", item.contentHtml)
        assertEquals(millis("2024-12-02T00:00:00Z"), item.publishedAt)
    }

    @Test
    fun httpCharsetWinsOverXmlDeclaration() {
        val text = """<?xml version="1.0" encoding="GBK"?><rss version="2.0"><channel><title>标题</title></channel></rss>"""
        val feed = FeedParser.parse(text.toByteArray(Charsets.UTF_8), httpCharset = Charsets.UTF_8, fetchedAt = fetchedAt)
        assertEquals("标题", feed.title)

        val gbk = FeedParser.parse(text.toByteArray(Charset.forName("GBK")), httpCharset = null, fetchedAt = fetchedAt)
        assertEquals("标题", gbk.title)
    }

    @Test
    fun utf8IsTheDefault() {
        val text = """<rss version="2.0"><channel><title>Grüße 你好</title></channel></rss>"""
        assertEquals("Grüße 你好", FeedParser.parse(text.toByteArray(), fetchedAt = fetchedAt).title)
    }

    @Test
    fun rss091WithDoctypeAndRelativeLinks() {
        val feed = FeedParser.parse(
            fixture("rss091-doctype.xml"),
            feedUrl = "http://oldschool.example.com/rss.xml",
            fetchedAt = fetchedAt,
        )

        assertEquals(FeedFormat.RSS, feed.format)
        assertEquals("Old School & Proud", feed.title)
        assertEquals("http://oldschool.example.com/images/logo.gif", feed.iconUrl)
        assertEquals(2, feed.items.size)
        val first = feed.items[0]
        assertEquals("Café opens downtown", first.title)
        assertEquals("http://oldschool.example.com/news/cafe.html", first.url)
        // No guid: the normalised link is the id. No date: the fetch time stands in.
        assertEquals("http://oldschool.example.com/news/cafe.html", first.id)
        assertEquals(fetchedAt, first.publishedAt)
        assertFalse(first.publishedAtFromFeed)
        assertEquals("Fresh coffee & pastries.", first.summary)
        assertNull(feed.items[1].contentHtml)
    }

    @Test
    fun futureDatesFallBackToFetchTime() {
        val text = rss(
            item(guid = "a", pubDate = "Tue, 07 Dec 2027 00:00:00 GMT"),
            item(guid = "b", pubDate = "Mon, 07 Dec 2026 02:00:00 GMT"),
            item(guid = "c", pubDate = "not a date"),
        )
        val items = FeedParser.parse(text, fetchedAt = fetchedAt).items

        assertEquals(fetchedAt, items[0].publishedAt)
        assertFalse(items[0].publishedAtFromFeed)
        // Two hours ahead is within the one-day tolerance (clock skew, wrong zones).
        assertEquals(millis("2026-12-07T02:00:00Z"), items[1].publishedAt)
        assertTrue(items[1].publishedAtFromFeed)
        assertEquals(fetchedAt, items[2].publishedAt)
        assertFalse(items[2].publishedAtFromFeed)
    }

    @Test
    fun itemIdsWithoutGuid() {
        val text = rss(
            item(link = "https://Example.com/post?utm_source=rss&b=2&a=1#comments", title = "Linked"),
            item(title = "No link", pubDate = "Mon, 02 Dec 2024 08:00:00 GMT"),
        )
        val first = FeedParser.parse(text, fetchedAt = fetchedAt).items
        val again = FeedParser.parse(text, fetchedAt = fetchedAt + 3_600_000).items

        assertEquals("https://example.com/post?a=1&b=2", first[0].id)
        assertEquals("https://example.com/post?utm_source=rss&b=2&a=1#comments", first[0].url)
        assertTrue(first[1].id.startsWith("sha256:"))
        // The hash uses the feed's date text, not the fetch time, so it is stable across refreshes.
        assertEquals(first[1].id, again[1].id)
        val renamed = FeedParser.parse(rss(item(title = "Other", pubDate = "Mon, 02 Dec 2024 08:00:00 GMT")), fetchedAt = fetchedAt)
        assertNotEquals(first[1].id, renamed.items.single().id)
    }

    @Test
    fun duplicateIdsKeepTheFirstItem() {
        val items = FeedParser.parse(rss(item(guid = "x", title = "One"), item(guid = "x", title = "Two")), fetchedAt = fetchedAt).items
        assertEquals(listOf("One"), items.map { it.title })
    }

    @Test
    fun mediaContentAndEnclosures() {
        val text = rss(
            """
            <item xmlns:media="http://search.yahoo.com/mrss/">
              <title>Media</title><link>https://example.com/m</link>
              <media:content url="https://example.com/video.mp4" type="video/mp4" fileSize="1000" duration="61"/>
              <media:content url="https://example.com/photo.jpg" medium="image"/>
              <enclosure url="https://example.com/cover.png" type="image/png" length="10"/>
              <description>&lt;p&gt;Hi &lt;img src="/inline.jpg"&gt;&lt;/p&gt;</description>
            </item>
            """.trimIndent(),
        )
        val item = FeedParser.parse(text, fetchedAt = fetchedAt).items.single()

        assertEquals("https://example.com/photo.jpg", item.imageUrl)
        assertEquals(
            listOf("https://example.com/video.mp4", "https://example.com/photo.jpg", "https://example.com/cover.png"),
            item.enclosures.map { it.url },
        )
        assertEquals(61L, item.enclosures[0].durationSeconds)
        assertEquals(1000L, item.enclosures[0].lengthBytes)
        assertEquals("Hi", item.summary)
    }

    @Test
    fun imageFallsBackToFirstImgInContent() {
        val text = rss(item(link = "https://example.com/a/post", description = "&lt;p&gt;&lt;img src=\"pic.png\"&gt;Text&lt;/p&gt;"))
        assertEquals("https://example.com/a/pic.png", FeedParser.parse(text, fetchedAt = fetchedAt).items.single().imageUrl)
    }

    @Test(expected = FeedParseException::class)
    fun htmlIsNotAFeed() {
        FeedParser.parse("<!doctype html><html><head><title>x</title></head><body></body></html>".toByteArray())
    }

    @Test
    fun jsonWithoutJsonFeedVersionIsNotAFeed() {
        assertNull(FeedParser.parseOrNull("""{"title":"x","items":[]}""".toByteArray()))
    }

    private fun rss(vararg items: String) =
        """<?xml version="1.0"?><rss version="2.0"><channel><title>T</title><link>https://example.com/</link>${items.joinToString("")}</channel></rss>"""

    private fun item(
        guid: String? = null,
        title: String = "Title",
        link: String? = null,
        pubDate: String? = null,
        description: String? = null,
    ) = buildString {
        append("<item><title>").append(title).append("</title>")
        guid?.let { append("<guid>").append(it).append("</guid>") }
        link?.let { append("<link>").append(it.replace("&", "&amp;")).append("</link>") }
        pubDate?.let { append("<pubDate>").append(it).append("</pubDate>") }
        description?.let { append("<description>").append(it).append("</description>") }
        append("</item>")
    }
}
