package com.zenread.data.feeds.work

import com.zenread.data.feeds.db.FullTextStatus
import com.zenread.data.feeds.fetch.FeedFetcher
import com.zenread.data.feeds.repo.FeedRepository
import com.zenread.data.feeds.repo.ItemFilter
import com.zenread.data.feeds.testing.DAY
import com.zenread.data.feeds.testing.TestClock
import com.zenread.data.feeds.testing.candidate
import com.zenread.data.feeds.testing.testFeedsDatabase
import com.zenread.data.feeds.testing.testStore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FeedRefresherTest {
    private lateinit var server: MockWebServer
    private val db = testFeedsDatabase()
    private val store = testStore(db)
    private val clock = TestClock()
    private val repo = FeedRepository(store, clock)
    private val dao = db.feeds()
    private var unmetered = false
    private val extracted = mutableListOf<String>()
    private val fullTextProgressSeen = mutableListOf<BatchProgress?>()
    private val refresher: FeedRefresher = FeedRefresher(
        store = store,
        fetcher = FeedFetcher(OkHttpClient(), FeedFetcher.DEFAULT_MAX_BYTES, clock),
        network = { unmetered },
        fullText = { url ->
            extracted += url
            fullTextProgressSeen += refresher.fullTextProgress.value
            if (url.endsWith("/fail")) null else "<article>full text of $url</article>" },
        clock = clock,
    )

    @Before
    fun start() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun stop() {
        server.close()
        db.close()
    }

    private fun url(path: String, host: String? = null): String =
        server.url(path).let { if (host == null) it else it.newBuilder().host(host).build() }.toString()

    private suspend fun subscribe(url: String): Long = repo.subscribe(candidate(url, emptyList()))

    private fun rss(vararg items: Pair<String, String>) = """
        <?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0"><channel><title>Feed</title><link>https://example.com/</link>
        ${items.joinToString("") { (id, text) -> "<item><guid>$id</guid><title>$id</title><link>https://example.com/$id</link><description>$text</description><pubDate>Mon, 02 Dec 2024 08:00:00 GMT</pubDate></item>" }}
        </channel></rss>
    """.trimIndent()

    private fun ok(body: String, etag: String? = null) = MockResponse.Builder()
        .addHeader("Content-Type", "application/rss+xml; charset=UTF-8")
        .apply { if (etag != null) addHeader("ETag", etag) }
        .body(body)
        .build()

    @Test
    fun parsesStoresValidatorsThenSendsThemAndHonours304() = runBlocking {
        val id = subscribe(url("/feed"))
        server.enqueue(ok(rss("a" to "short", "b" to "short too"), etag = "\"v1\""))
        val first = refresher.refreshAll()
        assertEquals(RefreshOutcome.UPDATED, first.results.single().outcome)
        assertEquals(2, first.newItems)
        val feed = dao.feed(id)!!
        assertEquals("\"v1\"", feed.etag)
        assertEquals(clock.now, feed.lastParsedAt)
        // Two short items: the median is far below 500 chars.
        assertTrue(feed.suggestFullText)
        assertNull(server.takeRequest().headers["If-None-Match"])

        clock.advance(60_000)
        server.enqueue(MockResponse.Builder().code(304).build())
        val second = refresher.refreshAll()
        assertEquals(RefreshOutcome.NOT_MODIFIED, second.results.single().outcome)
        assertEquals("\"v1\"", server.takeRequest().headers["If-None-Match"])
        val after = dao.feed(id)!!
        assertEquals(clock.now, after.lastFetchedAt)
        assertEquals(feed.lastParsedAt, after.lastParsedAt)
        assertEquals(2, repo.observeItems(ItemFilter()).first().size)
    }

    @Test
    fun rateLimitPausesTheWholeHostForRetryAfter() = runBlocking {
        val a = subscribe(url("/a"))
        val b = subscribe(url("/b"))
        server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "120").build())
        val summary = refresher.refreshAll()
        assertEquals(listOf(RefreshOutcome.RATE_LIMITED, RefreshOutcome.RATE_LIMITED), summary.results.map { it.outcome })
        assertEquals(1, server.requestCount) // b was not requested
        val feedA = dao.feed(a)!!
        assertEquals(clock.now + 120_000, feedA.nextFetchAt)
        assertEquals(1, feedA.errorCount)
        assertEquals("HTTP 429", feedA.lastError)
        assertEquals(0, dao.feed(b)!!.errorCount)

        clock.advance(60_000)
        refresher.refreshAll()
        assertEquals(1, server.requestCount)

        clock.advance(61_000)
        server.enqueue(ok(rss("x" to "x")))
        server.enqueue(ok(rss("y" to "y")))
        val later = refresher.refreshAll()
        assertEquals(2, later.results.count { it.outcome == RefreshOutcome.UPDATED })
        assertEquals(0, dao.feed(a)!!.errorCount)
        assertEquals(0L, dao.feed(a)!!.nextFetchAt)
    }

    @Test
    fun rateLimitWithoutRetryAfterBacksOffExponentially() = runBlocking {
        val a = subscribe(url("/a"))
        server.enqueue(MockResponse.Builder().code(503).build())
        refresher.refreshAll()
        assertEquals(clock.now + FeedRefresher.backoff(1), dao.feed(a)!!.nextFetchAt)
        clock.now = dao.feed(a)!!.nextFetchAt
        server.enqueue(MockResponse.Builder().code(503).build())
        refresher.refreshAll()
        assertEquals(clock.now + FeedRefresher.backoff(2), dao.feed(a)!!.nextFetchAt)
        assertEquals(2 * FeedRefresher.backoff(1), FeedRefresher.backoff(2))
        assertEquals(FeedRefresher.DAY_MILLIS, FeedRefresher.backoff(30))
    }

    @Test
    fun failuresAreCountedAndAWeekOfThemMeansDaily() = runBlocking {
        val id = subscribe(url("/feed"))
        val start = clock.now
        server.enqueue(MockResponse.Builder().code(500).build())
        refresher.refreshAll(manual = false)
        dao.feed(id)!!.let {
            assertEquals(1, it.errorCount)
            assertEquals("HTTP 500", it.lastError)
            assertEquals(start, it.errorSince)
        }

        clock.advance(8 * DAY)
        server.enqueue(MockResponse.Builder().code(200).body("<html>not a feed</html>").build())
        refresher.refreshAll(manual = false)
        dao.feed(id)!!.let {
            assertEquals(2, it.errorCount)
            assertEquals("not a feed", it.lastError)
            assertEquals(start, it.errorSince)
        }

        clock.advance(60 * 60 * 1000L)
        assertEquals(RefreshSummary(emptyList()), refresher.refreshAll(manual = false))
        assertEquals(2, server.requestCount)

        // Pull-to-refresh still tries it.
        server.enqueue(MockResponse.Builder().code(500).build())
        refresher.refreshAll(manual = true)
        assertEquals(3, server.requestCount)

        clock.advance(DAY)
        server.enqueue(ok(rss("a" to "a")))
        refresher.refreshAll(manual = false)
        assertEquals(4, server.requestCount)
        dao.feed(id)!!.let {
            assertEquals(0, it.errorCount)
            assertNull(it.lastError)
            assertNull(it.errorSince)
        }
    }

    @Test
    fun openingTheTabSkipsFeedsFetchedWithinTheIntervalButRetriesFailingOnes() = runBlocking {
        var failingOk = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.url.encodedPath == "/failing" && !failingOk) MockResponse.Builder().code(500).build()
                else ok(rss(request.url.encodedPath to "x"))
        }
        val fresh = subscribe(url("/fresh"))
        val failing = subscribe(url("/failing"))
        val interval = 3 * FeedRefresher.HOUR_MILLIS
        refresher.refreshAll()
        assertEquals(2, server.requestCount)

        // An hour later only the failing feed is fetched.
        clock.advance(FeedRefresher.HOUR_MILLIS)
        assertEquals(listOf(failing), refresher.refreshStale(interval).results.map { it.feedId })
        assertEquals(3, server.requestCount)

        // Past the interval both are due again.
        clock.advance(interval)
        failingOk = true
        assertEquals(setOf(fresh, failing), refresher.refreshStale(interval).results.map { it.feedId }.toSet())
        assertEquals(5, server.requestCount)

        // Both fine now: opening the tab again right away fetches nothing.
        assertEquals(RefreshSummary(emptyList()), refresher.refreshStale(interval))
        assertEquals(5, server.requestCount)
    }

    @Test
    fun sameHostSeriallyOtherHostsInParallel() = runBlocking {
        val active = ConcurrentHashMap<String, AtomicInteger>()
        val maxPerHost = ConcurrentHashMap<String, Int>()
        val total = AtomicInteger()
        var maxTotal = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val host = request.headers["Host"]!!.substringBefore(':')
                val now = active.getOrPut(host) { AtomicInteger() }.incrementAndGet()
                maxPerHost.merge(host, now, ::maxOf)
                synchronized(this) { maxTotal = maxOf(maxTotal, total.incrementAndGet()) }
                Thread.sleep(150)
                active.getValue(host).decrementAndGet()
                total.decrementAndGet()
                return ok(rss(request.url.encodedPath to "x"))
            }
        }
        (1..3).forEach { subscribe(url("/a$it", host = "localhost")) }
        (1..3).forEach { subscribe(url("/b$it", host = "127.0.0.1")) }
        val summary = refresher.refreshAll()
        assertEquals(6, summary.results.count { it.outcome == RefreshOutcome.UPDATED })
        assertEquals(mapOf("localhost" to 1, "127.0.0.1" to 1), maxPerHost.toMap())
        assertEquals(2, maxTotal)
    }

    @Test
    fun fullTextFeedsAreExtractedOnUnmeteredNetworksOnly() = runBlocking {
        val id = subscribe(url("/feed"))
        repo.setFullText(id, true)
        server.enqueue(ok(rss("ok" to "summary", "fail" to "keep me")))
        refresher.refreshAll()
        val items = dao.storedItems(id, listOf("ok", "fail")).associateBy { it.guid }
        assertTrue(items.values.all { it.fullTextStatus == FullTextStatus.PENDING })
        assertEquals(0, refresher.extractPendingOnUnmetered())
        assertTrue(extracted.isEmpty())

        unmetered = true
        server.enqueue(MockResponse.Builder().code(304).build())
        // Refreshing never extracts by itself: the spinner only covers downloading feeds.
        refresher.refreshAll()
        assertTrue(extracted.isEmpty())
        assertEquals(1, refresher.extractPendingOnUnmetered())
        assertEquals(2, extracted.size)
        val ok = dao.item(items.getValue("ok").id)!!
        assertEquals(FullTextStatus.DONE, ok.fullTextStatus)
        assertEquals("<article>full text of https://example.com/ok</article>", ok.contentHtml)
        val failed = dao.item(items.getValue("fail").id)!!
        assertEquals(FullTextStatus.FAILED, failed.fullTextStatus)
        assertEquals("keep me", failed.contentHtml)
        assertEquals(listOf("ok"), repo.search("full text").map { it.title })

        // A later refresh with the feed's short copy does not undo the extraction.
        server.enqueue(ok(rss("ok" to "summary changed", "fail" to "keep me")))
        refresher.refreshAll()
        assertEquals(ok.contentHtml, dao.item(ok.id)!!.contentHtml)
        assertFalse(dao.feed(id)!!.suggestFullText)
    }

    @Test
    fun progressCountsFeedsThenArticlesAndClearsWhenDone() = runBlocking {
        val a = subscribe(url("/a"))
        subscribe(url("/b"))
        repo.setFullText(a, true)
        server.enqueue(ok(rss("one" to "summary", "two" to "summary")))
        server.enqueue(ok(rss("three" to "summary")))
        val seen = mutableListOf<BatchProgress?>()
        val watcher = launch(Dispatchers.Unconfined) { refresher.refreshProgress.collect { seen += it } }
        refresher.refreshAll()
        watcher.cancel()
        assertEquals(BatchProgress(0, 2), seen[1])
        assertNull(seen.last())
        assertTrue(seen.filterNotNull().all { it.total == 2 && it.done in 0..2 })
        assertNull(refresher.refreshProgress.value)

        // Only the 「抓取全文」 feed's two articles are queued; each sees how many came before it.
        assertEquals(2, refresher.extractPendingFullText())
        assertEquals(listOf(BatchProgress(0, 2), BatchProgress(1, 2)), fullTextProgressSeen)
        assertNull(refresher.fullTextProgress.value)
        // Nothing queued: no progress at all.
        assertEquals(0, refresher.extractPendingFullText())
        assertEquals(2, fullTextProgressSeen.size)
    }

    @Test
    fun extractNowWorksWithoutTheFullTextSwitchOnAnyNetwork() = runBlocking {
        val id = subscribe(url("/feed"))
        server.enqueue(ok(rss("ok" to "teaser", "fail" to "keep me")))
        refresher.refreshAll()
        val items = dao.storedItems(id, listOf("ok", "fail")).associateBy { it.guid }

        assertTrue(refresher.extractNow(items.getValue("ok").id))
        val ok = dao.item(items.getValue("ok").id)!!
        assertEquals(FullTextStatus.DONE, ok.fullTextStatus)
        assertEquals("<article>full text of https://example.com/ok</article>", ok.contentHtml)
        assertEquals(listOf("ok"), repo.search("full text").map { it.title })
        // Already extracted: no second fetch.
        assertTrue(refresher.extractNow(ok.id))
        assertEquals(1, extracted.size)

        assertFalse(refresher.extractNow(items.getValue("fail").id))
        val failed = dao.item(items.getValue("fail").id)!!
        assertEquals(FullTextStatus.FAILED, failed.fullTextStatus)
        assertEquals("keep me", failed.contentHtml)
    }
}
