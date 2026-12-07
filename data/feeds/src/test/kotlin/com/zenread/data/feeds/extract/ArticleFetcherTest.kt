package com.zenread.data.feeds.extract

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ArticleFetcherTest {
    private lateinit var server: MockWebServer
    private val fetcher = ArticleFetcher(OkHttpClient(), maxBytes = 1_024)

    @Before
    fun start() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun stop() {
        server.close()
    }

    private fun enqueue(bytes: ByteArray, contentType: String? = "text/html", code: Int = 200) {
        val builder = MockResponse.Builder().code(code).body(Buffer().write(bytes))
        if (contentType != null) builder.setHeader("Content-Type", contentType)
        server.enqueue(builder.build())
    }

    private fun fetch(path: String = "/a") = runBlocking { fetcher.fetch(server.url(path).toString()) }

    private fun fetchError(path: String = "/a"): ArticleFetchException = try {
        fetch(path)
        fail("expected ArticleFetchException")
        error("unreachable")
    } catch (e: ArticleFetchException) {
        e
    }

    @Test
    fun sendsMobileChromeUserAgent() {
        enqueue("<p>x</p>".toByteArray())
        fetch()
        val ua = server.takeRequest().headers["User-Agent"]!!
        assertTrue(ua, ua.contains("Mobile") && ua.contains("Chrome/"))
    }

    @Test
    fun decodesHeaderCharset() {
        enqueue("<p>中文</p>".toByteArray(charset("GBK")), "text/html; charset=GBK")
        assertEquals("<p>中文</p>", fetch().html)
    }

    @Test
    fun headerCharsetBeatsMeta() {
        enqueue("<meta charset=gbk><p>中文</p>".toByteArray(), "text/html; charset=utf-8")
        assertTrue(fetch().html.contains("中文"))
    }

    @Test
    fun decodesMetaCharset() {
        enqueue("""<html><head><meta charset="gb2312"></head><body>中文</body></html>""".toByteArray(charset("GB18030")))
        assertTrue(fetch().html.contains("中文"))
    }

    @Test
    fun decodesHttpEquivCharset() {
        val html = """<meta http-equiv="Content-Type" content="text/html; charset=Shift_JIS"><p>日本語</p>"""
        enqueue(html.toByteArray(charset("Shift_JIS")), "text/html")
        assertTrue(fetch().html.contains("日本語"))
    }

    @Test
    fun defaultsToUtf8AndStripsBom() {
        enqueue(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "<p>中文</p>".toByteArray(), contentType = null)
        assertEquals("<p>中文</p>", fetch().html)
        enqueue("<p>中文</p>".toByteArray(), "text/html; charset=nonsense-charset")
        assertEquals("<p>中文</p>", fetch().html)
    }

    @Test
    fun followsRedirectsAndReportsFinalUrl() {
        server.enqueue(MockResponse.Builder().code(301).setHeader("Location", "/final?x=1").build())
        enqueue("<p>done</p>".toByteArray())
        val page = fetch("/start")
        assertEquals(server.url("/final?x=1").toString(), page.url)
        assertEquals("<p>done</p>", page.html)
    }

    @Test
    fun rejectsOversizedBodies() {
        enqueue(ByteArray(2_048) { 'a'.code.toByte() })
        assertTrue(fetchError().message!!.contains("larger"))
        // Without Content-Length (chunked), the limit is enforced while reading.
        server.enqueue(
            MockResponse.Builder().setHeader("Content-Type", "text/html")
                .chunkedBody("b".repeat(4_096), 512).build(),
        )
        assertTrue(fetchError().message!!.contains("larger"))
    }

    @Test
    fun acceptsBodyAtTheLimit() {
        enqueue(ByteArray(1_024) { 'a'.code.toByte() })
        assertEquals(1_024, fetch().html.length)
    }

    @Test
    fun rejectsHttpErrorsAndNonHtml() {
        enqueue("nope".toByteArray(), code = 404)
        assertEquals(404, fetchError().code)
        enqueue(byteArrayOf(1, 2, 3), "application/pdf")
        assertTrue(fetchError().message!!.contains("application/pdf"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonHttpUrls() {
        runBlocking { fetcher.fetch("file:///etc/passwd") }
    }
}
