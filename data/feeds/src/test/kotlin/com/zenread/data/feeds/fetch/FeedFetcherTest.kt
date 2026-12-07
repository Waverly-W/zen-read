package com.zenread.data.feeds.fetch

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Cache
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FeedFetcherTest {
    private lateinit var server: MockWebServer
    private val now = 1_700_000_000_000L
    private val fetcher = FeedFetcher(OkHttpClient(), maxBytes = 1024, clock = { now })

    @Before
    fun start() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun stop() {
        server.close()
    }

    private fun url(path: String = "/feed.xml") = server.url(path).toString()

    @Test
    fun fetchedCarriesBodyCharsetAndValidators() = runBlocking {
        server.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "application/rss+xml; charset=GBK")
                .addHeader("ETag", "\"v1\"")
                .addHeader("Last-Modified", "Mon, 02 Dec 2024 08:00:00 GMT")
                .body("<rss/>")
                .build(),
        )

        val result = fetcher.fetch(url()) as FetchResult.Fetched

        assertArrayEquals("<rss/>".toByteArray(), result.bytes)
        assertEquals("GBK", result.charset?.name())
        assertEquals("\"v1\"", result.etag)
        assertEquals("Mon, 02 Dec 2024 08:00:00 GMT", result.lastModified)
        assertEquals(url(), result.finalUrl)
        val request = server.takeRequest()
        assertNull(request.headers["If-None-Match"])
        assertNull(request.headers["If-Modified-Since"])
    }

    @Test
    fun conditionalRequestAndNotModified() = runBlocking {
        server.enqueue(MockResponse.Builder().code(304).build())

        val sent = ConditionalGet(etag = "\"v1\"", lastModified = "Mon, 02 Dec 2024 08:00:00 GMT")
        val result = fetcher.fetch(url(), sent)

        assertEquals(FetchResult.NotModified(sent), result)
        val request = server.takeRequest()
        assertEquals("\"v1\"", request.headers["If-None-Match"])
        assertEquals("Mon, 02 Dec 2024 08:00:00 GMT", request.headers["If-Modified-Since"])
    }

    @Test
    fun notModifiedTakesNewValidators() = runBlocking {
        server.enqueue(MockResponse.Builder().code(304).addHeader("ETag", "\"v2\"").build())

        val result = fetcher.fetch(url(), ConditionalGet(etag = "\"v1\"", lastModified = "x")) as FetchResult.NotModified

        assertEquals(ConditionalGet(etag = "\"v2\"", lastModified = "x"), result.conditionalGet)
    }

    @Test
    fun tooManyRequestsReadsRetryAfterSeconds() = runBlocking {
        server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "120").build())

        val result = fetcher.fetch(url()) as FetchResult.Failed

        assertEquals(FetchResult.Reason.HTTP, result.reason)
        assertEquals(429, result.httpCode)
        assertEquals(120_000L, result.retryAfterMillis)
        assertTrue(result.isRateLimited)
    }

    @Test
    fun serviceUnavailableReadsRetryAfterDate() = runBlocking {
        // now = 2023-11-14T22:13:20Z
        server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "Tue, 14 Nov 2023 22:15:20 GMT").build())

        val result = fetcher.fetch(url()) as FetchResult.Failed

        assertEquals(503, result.httpCode)
        assertEquals(120_000L, result.retryAfterMillis)
    }

    @Test
    fun otherErrorsHaveNoRetryAfter() = runBlocking {
        server.enqueue(MockResponse.Builder().code(404).addHeader("Retry-After", "5").build())

        val result = fetcher.fetch(url()) as FetchResult.Failed

        assertEquals(404, result.httpCode)
        assertNull(result.retryAfterMillis)
    }

    @Test
    fun retryAfterParsing() {
        assertEquals(0L, parseRetryAfter("-3", now))
        assertNull(parseRetryAfter("soon", now))
        assertNull(parseRetryAfter(null, now))
        assertEquals(0L, parseRetryAfter("Tue, 14 Nov 2023 22:00:00 GMT", now))
    }

    @Test
    fun imagesAreNotFeeds() = runBlocking {
        val png = Buffer().write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0))
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/xml").body(png).build())

        assertEquals(FetchResult.Reason.NOT_A_FEED, (fetcher.fetch(url()) as FetchResult.Failed).reason)
    }

    @Test
    fun oversizedBodiesAreRejected() = runBlocking {
        server.enqueue(MockResponse.Builder().body("x".repeat(2048)).build())

        assertEquals(FetchResult.Reason.TOO_LARGE, (fetcher.fetch(url()) as FetchResult.Failed).reason)
    }

    @Test
    fun networkErrorsAndBadUrls() = runBlocking {
        val dead = url()
        server.close()

        assertEquals(FetchResult.Reason.NETWORK, (fetcher.fetch(dead) as FetchResult.Failed).reason)
        assertEquals(FetchResult.Reason.INVALID_URL, (fetcher.fetch("ftp://example.com/feed") as FetchResult.Failed).reason)
    }

    @Test
    fun httpCacheOfTheInjectedClientIsBypassed() = runBlocking {
        val dir: File = Files.createTempDirectory("feed-cache").toFile()
        try {
            val cached = OkHttpClient.Builder().cache(Cache(dir, 1024 * 1024)).build()
            val fetcher = FeedFetcher(cached)
            repeat(2) {
                server.enqueue(MockResponse.Builder().addHeader("Cache-Control", "max-age=31536000").body("<rss/>").build())
            }

            fetcher.fetch(url())
            fetcher.fetch(url())

            assertEquals(2, server.requestCount)
        } finally {
            dir.deleteRecursively()
        }
    }
}
