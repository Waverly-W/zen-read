package com.zenread.data.feeds.discovery

import com.zenread.data.feeds.fetch.FeedFetcher
import com.zenread.data.feeds.fetch.FetchResult
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FeedFinderTest {
    private lateinit var server: MockWebServer
    private val routes = mutableMapOf<String, MockResponse>()
    private val finder = FeedFinder(FeedFetcher(OkHttpClient()), clock = { 1_800_000_000_000L })

    @Before
    fun start() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val key = request.url.encodedPath + (request.url.encodedQuery?.let { "?$it" } ?: "")
                return routes[key] ?: MockResponse.Builder().code(404).body("not found").build()
            }
        }
        server.start()
    }

    @After
    fun stop() {
        server.close()
    }

    private fun url(path: String) = server.url(path).toString()

    private fun html(head: String) = MockResponse.Builder()
        .addHeader("Content-Type", "text/html; charset=utf-8")
        .body("<!doctype html><html><head><title>Site</title>$head</head><body><p>Hello</p></body></html>")
        .build()

    private fun rss(title: String, vararg items: String) = MockResponse.Builder()
        .addHeader("Content-Type", "application/rss+xml")
        .body(
            "<?xml version=\"1.0\"?><rss version=\"2.0\"><channel><title>$title</title><link>${url("/")}</link>" +
                items.joinToString("") { "<item><title>$it</title><guid>$it</guid><pubDate>Mon, 02 Dec 2024 08:00:00 GMT</pubDate></item>" } +
                "</channel></rss>",
        )
        .build()

    private fun atom(title: String) = MockResponse.Builder()
        .addHeader("Content-Type", "application/atom+xml")
        .body(
            "<feed xmlns=\"http://www.w3.org/2005/Atom\"><title>$title</title>" +
                "<entry><id>1</id><title>Older</title><updated>2024-01-01T00:00:00Z</updated></entry>" +
                "<entry><id>2</id><title>Newest</title><updated>2024-06-01T00:00:00Z</updated></entry></feed>",
        )
        .build()

    @Test
    fun addressIsAFeed() = runBlocking {
        routes["/feed.xml"] = rss("Direct", "Post")

        val result = finder.find(url("/feed.xml")) as DiscoveryResult.Found

        val candidate = result.candidates.single()
        assertEquals(DiscoverySource.DIRECT, candidate.source)
        assertEquals(url("/feed.xml"), candidate.url)
        assertEquals("Direct", candidate.title)
        assertEquals("Post", candidate.latestItemTitle)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun jsonFeedIsRecognised() = runBlocking {
        routes["/feed.json"] = MockResponse.Builder()
            .addHeader("Content-Type", "application/feed+json")
            .body("""{"version":"https://jsonfeed.org/version/1.1","title":"J","items":[{"id":"1","title":"Hi","content_text":"x"}]}""")
            .build()

        val candidate = (finder.find(url("/feed.json")) as DiscoveryResult.Found).candidates.single()

        assertEquals("J", candidate.title)
        assertEquals(DiscoverySource.DIRECT, candidate.source)
    }

    @Test
    fun linkAlternateInHtml() = runBlocking {
        routes["/blog/"] = html(
            """
            <link rel="alternate" type="application/rss+xml" title="Posts" href="/blog/rss.xml">
            <link rel="alternate" type="application/atom+xml" href="atom.xml">
            <link rel="alternate" type="application/rss+xml" href="/broken.xml">
            <link rel="alternate" type="application/json" href="/wp-json/wp/v2/pages/2">
            <link rel="stylesheet" type="text/css" href="/style.css">
            """.trimIndent(),
        )
        routes["/blog/rss.xml"] = rss("Blog posts", "First")
        routes["/blog/atom.xml"] = atom("Blog atom")
        routes["/feed"] = rss("Should not be guessed")

        val result = finder.find(url("/blog/")) as DiscoveryResult.Found

        assertEquals(listOf(url("/blog/rss.xml"), url("/blog/atom.xml")), result.candidates.map { it.url })
        assertTrue(result.candidates.all { it.source == DiscoverySource.LINK_ALTERNATE })
        assertEquals("Newest", result.candidates[1].latestItemTitle)
        val requested = (0 until server.requestCount).map { server.takeRequest().url.encodedPath }.toSet()
        assertTrue("/wp-json" !in requested.joinToString())
        assertTrue("/feed" !in requested)
    }

    @Test
    fun guessesCommonPathsLast() = runBlocking {
        routes["/"] = html("")
        routes["/index.xml"] = rss("Hugo site", "A")
        routes["/atom.xml"] = atom("Hugo atom")

        val result = finder.find(url("/")) as DiscoveryResult.Found

        assertEquals(listOf(url("/atom.xml"), url("/index.xml")), result.candidates.map { it.url })
        assertTrue(result.candidates.all { it.source == DiscoverySource.GUESS })
    }

    @Test
    fun guessedRedirectsCollapseToOneCandidate() = runBlocking {
        routes["/"] = html("")
        routes["/feed.xml"] = rss("Only feed", "A")
        routes["/rss"] = MockResponse.Builder().code(301).addHeader("Location", "/feed.xml").build()
        routes["/feed"] = MockResponse.Builder().code(302).addHeader("Location", "/feed.xml").build()

        val result = finder.find(url("/")) as DiscoveryResult.Found

        assertEquals(listOf(url("/feed.xml")), result.candidates.map { it.url })
    }

    @Test
    fun nothingFound() = runBlocking {
        routes["/"] = html("")

        assertEquals(DiscoveryResult.NotFound, finder.find(url("/")))
    }

    @Test
    fun unreachableAddress() = runBlocking {
        val dead = url("/")
        server.close()

        val result = finder.find(dead) as DiscoveryResult.Failed
        assertEquals(FetchResult.Reason.NETWORK, result.failure.reason)
    }

    @Test
    fun errorPageIsAFailure() = runBlocking {
        val result = finder.find(url("/missing")) as DiscoveryResult.Failed
        assertEquals(404, result.failure.httpCode)
    }

    @Test
    fun withProtocol() {
        assertEquals("https://example.com/", FeedFinder.withProtocol(" example.com "))
        assertEquals("https://example.com/feed", FeedFinder.withProtocol("feed://example.com/feed"))
        assertEquals("http://example.com/rss", FeedFinder.withProtocol("feed:http://example.com/rss"))
        assertEquals("http://example.com/", FeedFinder.withProtocol("http://example.com"))
        assertNull(FeedFinder.withProtocol(""))
        assertNull(FeedFinder.withProtocol("ftp://example.com"))
    }

    @Test
    fun knownSiteRulesFromUrl() {
        assertEquals(
            listOf("https://www.youtube.com/feeds/videos.xml?channel_id=UC9PBzalIcEQCsiIkq36PyUA"),
            KnownSites.fromUrl("https://www.youtube.com/channel/UC9PBzalIcEQCsiIkq36PyUA/videos"),
        )
        assertEquals(
            listOf("https://www.youtube.com/feeds/videos.xml?playlist_id=PL123"),
            KnownSites.fromUrl("https://m.youtube.com/playlist?list=PL123"),
        )
        assertEquals(listOf("https://www.reddit.com/r/androiddev.rss"), KnownSites.fromUrl("https://old.reddit.com/r/androiddev/"))
        assertEquals(emptyList<String>(), KnownSites.fromUrl("https://example.com/channel/x"))
    }

    @Test
    fun youTubeHandlePageResolvesChannelId() {
        val pageUrl = "https://www.youtube.com/@DigitalFoundry"
        val fromMeta = Jsoup.parse(
            "<html><head><meta itemprop=\"identifier\" content=\"UC9PBzalIcEQCsiIkq36PyUA\"></head></html>",
            pageUrl,
        )
        val expected = listOf("https://www.youtube.com/feeds/videos.xml?channel_id=UC9PBzalIcEQCsiIkq36PyUA")
        assertEquals(expected, KnownSites.fromPage(pageUrl, fromMeta, null, emptyMap()))

        val script = """<script>var ytInitialData = {"metadata":{"externalId":"UC9PBzalIcEQCsiIkq36PyUA"}};</script>"""
        assertEquals(expected, KnownSites.fromPage(pageUrl, Jsoup.parse(script, pageUrl), script, emptyMap()))
    }

    @Test
    fun mastodonProfile() {
        assertEquals(
            listOf("https://mastodon.social/@someone.rss"),
            KnownSites.fromPage("https://mastodon.social/@someone", null, null, mapOf("server" to listOf("Mastodon"))),
        )
    }
}
