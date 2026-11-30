package com.zenread.data.library.transfer

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The real server on a loopback socket. */
class TransferServerTest {
    @get:Rule val temp = TemporaryFolder()

    private val token = "abcd2345"
    private val page = "<html>page</html>".toByteArray()
    private val received = Collections.synchronizedList(mutableListOf<Pair<String, ByteArray>>())
    private val items = CopyOnWriteArrayList<TransferItem>()
    @Volatile private var freeSpace = Long.MAX_VALUE
    @Volatile private var result = UploadResult(TransferStatus.IMPORTED)
    private lateinit var tempDir: File
    private lateinit var server: TransferServer

    private fun startServer(maxBytes: Long = 1_000_000, maxConnections: Int = 8, headDeadlineMs: Long = 20_000) {
        tempDir = temp.newFolder()
        server = TransferServer(
            bindAddress = InetAddress.getLoopbackAddress(),
            token = token,
            page = page,
            tempDir = tempDir,
            handler = { file ->
                try {
                    received += file.name to file.file.readBytes()
                    result
                } finally {
                    file.discard()
                }
            },
            freeBytes = { freeSpace },
            onItem = { items += it },
            maxFileBytes = maxBytes,
            maxConnections = maxConnections,
            headDeadlineMs = headDeadlineMs,
            readTimeoutMs = 2_000,
            wrongTokenDelayMs = 10,
        )
        server.start(listOf(0))
    }

    @Before
    fun setUp() = startServer()

    @After
    fun tearDown() = server.stop()

    private val host get() = "127.0.0.1:${server.port}"

    private class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        val text get() = body.decodeToString()
    }

    /** Sends [head] (and [body]) and reads until the server closes the connection. */
    private fun send(head: String, body: ByteArray? = null, closeAfterBody: Boolean = false): Response {
        Socket(InetAddress.getLoopbackAddress(), server.port).use { socket ->
            socket.soTimeout = 10_000
            val out = socket.getOutputStream()
            out.write(head.toByteArray(Charsets.UTF_8))
            body?.let { out.write(it) }
            out.flush()
            if (closeAfterBody) socket.shutdownOutput()
            val all = ByteArrayOutputStream()
            runCatching { socket.getInputStream().copyTo(all) }
            return parseResponse(all.toByteArray())
        }
    }

    private fun parseResponse(bytes: ByteArray): Response {
        val text = bytes.toString(Charsets.ISO_8859_1)
        // Skip interim 100 Continue responses.
        var start = 0
        while (text.startsWith("HTTP/1.1 100", start)) start = text.indexOf("\r\n\r\n", start) + 4
        val end = text.indexOf("\r\n\r\n", start)
        if (end < 0) return Response(-1, emptyMap(), ByteArray(0))
        val lines = text.substring(start, end).split("\r\n")
        val status = lines[0].split(' ')[1].toInt()
        val headers = lines.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        return Response(status, headers, bytes.copyOfRange(end + 4, bytes.size))
    }

    private fun get(path: String, hostHeader: String = host, extra: String = "") =
        send("GET $path HTTP/1.1\r\nHost: $hostHeader\r\n$extra\r\n")

    private fun put(name: String, body: ByteArray, extra: String = ""): Response {
        val encoded = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        return send(
            "PUT /$token/upload HTTP/1.1\r\nHost: $host\r\nX-File-Name: $encoded\r\n" +
                "Content-Length: ${body.size}\r\n$extra\r\n",
            body,
        )
    }

    @Test
    fun servesThePageWithSafeHeaders() {
        val response = get("/$token/")
        assertEquals(200, response.status)
        assertArrayEquals(page, response.body)
        assertEquals("nosniff", response.headers["x-content-type-options"])
        assertEquals("no-store", response.headers["cache-control"])
        assertTrue(response.headers["content-security-policy"]!!.contains("default-src 'none'"))
        assertTrue(server.url.endsWith(":${server.port}/$token/"))
    }

    @Test
    fun redirectsTheBareToken() {
        val response = get("/$token")
        assertEquals(301, response.status)
        assertEquals("/$token/", response.headers["location"])
    }

    @Test
    fun rejectsWrongOrMissingToken() {
        assertEquals(404, get("/").status)
        assertEquals(404, get("/abcd2346/").status)
        assertEquals(404, get("/ABCD2345/").status)
        assertEquals(404, get("/favicon.ico").status)
        assertEquals(404, send("PUT /wrong/upload HTTP/1.1\r\nHost: $host\r\nContent-Length: 0\r\n\r\n").status)
        assertTrue(received.isEmpty())
    }

    @Test
    fun rejectsOtherHostsAndOrigins() {
        assertEquals(421, get("/$token/", hostHeader = "evil.example:${server.port}").status)
        assertEquals(421, send("GET /$token/ HTTP/1.0\r\n\r\n").status)
        assertEquals(403, get("/$token/", extra = "Origin: http://evil.example\r\n").status)
        assertEquals(200, get("/$token/", extra = "Origin: http://$host\r\n").status)
    }

    @Test
    fun wrongMethodsAreRejected() {
        assertEquals(405, get("/$token/upload").status)
        assertEquals(405, send("POST /$token/ HTTP/1.1\r\nHost: $host\r\nContent-Length: 0\r\n\r\n").status)
    }

    @Test
    fun uploadsStreamToTheHandler() {
        val data = Random(1).nextBytes(300_000)
        val response = put("三体 第一部.epub", data, extra = "Origin: http://$host\r\n")
        assertEquals(200, response.status)
        assertEquals("""{"name":"三体 第一部.epub","status":"imported"}""", response.body.toString(Charsets.UTF_8))
        assertEquals(1, received.size)
        assertEquals("三体 第一部.epub", received[0].first)
        assertArrayEquals(data, received[0].second)
        // Phone list: receiving, importing, then the result.
        assertEquals(TransferStatus.RECEIVING, items.first().status)
        assertEquals(TransferStatus.IMPORTING, items[items.size - 2].status)
        assertEquals(TransferStatus.IMPORTED, items.last().status)
        assertEquals(0, tempDir.listFiles()!!.size)
        assertEquals(0, server.activeUploads)
    }

    @Test
    fun reportsImporterResults() {
        result = UploadResult(TransferStatus.FAILED, "Bad \"zip\"")
        val response = put("a.txt", "hello".toByteArray())
        assertEquals("""{"name":"a.txt","status":"failed","message":"Bad \"zip\""}""", response.text)
        result = UploadResult(TransferStatus.DUPLICATE)
        assertEquals("""{"name":"a.txt","status":"duplicate"}""", put("a.txt", "hello".toByteArray()).text)
    }

    @Test
    fun sanitizesNames() {
        assertEquals(200, put("../../evil.pdf", byteArrayOf(1, 2, 3)).status)
        assertEquals("evil.pdf", received.single().first)
    }

    @Test
    fun rejectsUnsupportedFiles() {
        val response = put("virus.exe", ByteArray(100))
        assertEquals(415, response.status)
        assertTrue(response.text.contains("\"status\":\"unsupported\""))
        assertEquals(TransferStatus.UNSUPPORTED, items.single().status)
        assertTrue(received.isEmpty())
    }

    @Test
    fun enforcesTheSizeLimit() {
        // Small enough to be read away, so the answer arrives cleanly.
        val response = put("big.epub", ByteArray(1_000_001))
        assertEquals(413, response.status)
        assertTrue(response.text.contains("\"status\":\"too_large\""))
        // A huge declared length is refused before any body is sent.
        val huge = send("PUT /$token/upload HTTP/1.1\r\nHost: $host\r\nX-File-Name: a.epub\r\nContent-Length: 50000000000\r\n\r\n")
        assertEquals(413, huge.status)
        assertTrue(received.isEmpty())
        assertEquals(0, tempDir.listFiles()!!.size)
    }

    @Test
    fun refusesWhenStorageIsLow() {
        freeSpace = 1_000
        val response = put("a.epub", ByteArray(100))
        assertEquals(507, response.status)
        assertTrue(response.text.contains("\"status\":\"no_space\""))
        assertTrue(received.isEmpty())
    }

    @Test
    fun answersExpectContinue() {
        val data = ByteArray(5000) { 7 }
        val response = put("a.cbz", data, extra = "Expect: 100-continue\r\n")
        assertEquals(200, response.status)
        assertArrayEquals(data, received.single().second)
    }

    @Test
    fun requiresLengthAndName() {
        assertEquals(411, send("PUT /$token/upload HTTP/1.1\r\nHost: $host\r\nX-File-Name: a.epub\r\n\r\n").status)
        assertEquals(400, send("PUT /$token/upload HTTP/1.1\r\nHost: $host\r\nContent-Length: 3\r\n\r\n", "abc".toByteArray()).status)
        assertEquals(400, send("PUT /$token/upload HTTP/1.1\r\nHost: $host\r\nX-File-Name: a.epub\r\nContent-Length: x\r\n\r\n").status)
        assertEquals(501, send("PUT /$token/upload HTTP/1.1\r\nHost: $host\r\nX-File-Name: a.epub\r\nTransfer-Encoding: chunked\r\n\r\n").status)
        assertEquals(400, put("empty.epub", ByteArray(0)).status)
    }

    @Test
    fun interruptedUploadIsDiscarded() {
        send(
            "PUT /$token/upload HTTP/1.1\r\nHost: $host\r\nX-File-Name: a.epub\r\nContent-Length: 1000\r\n\r\n",
            ByteArray(10),
            closeAfterBody = true,
        )
        waitFor { items.lastOrNull()?.status == TransferStatus.INTERRUPTED }
        assertTrue(received.isEmpty())
        waitFor { tempDir.listFiles()!!.isEmpty() }
    }

    @Test
    fun survivesMalformedRequests() {
        assertEquals(400, send("GARBAGE\r\n\r\n").status)
        assertEquals(400, send("\u0000\u0001\u0002\r\n\r\n").status)
        // Connect and close without sending anything.
        Socket(InetAddress.getLoopbackAddress(), server.port).close()
        assertEquals(200, get("/$token/").status)
    }

    @Test
    fun handlesConcurrentUploads() {
        val payloads = (1..4).map { Random(it).nextBytes(200_000) }
        val threads = payloads.mapIndexed { i, data -> Thread { assertEquals(200, put("book$i.fb2", data).status) } }
        threads.forEach { it.start() }
        threads.forEach { it.join(20_000) }
        assertEquals(4, received.size)
        payloads.forEachIndexed { i, data -> assertArrayEquals(data, received.first { it.first == "book$i.fb2" }.second) }
    }

    @Test
    fun closesIdleConnections() {
        server.stop()
        startServer(headDeadlineMs = 300)
        Socket(InetAddress.getLoopbackAddress(), server.port).use { socket ->
            socket.soTimeout = 5_000
            val started = System.nanoTime()
            // Nothing sent: the server gives up and closes, so the read sees the end of stream.
            assertEquals(-1, runCatching { socket.getInputStream().read() }.getOrDefault(-1))
            assertTrue((System.nanoTime() - started) / 1_000_000 < 4_000)
        }
        assertEquals(200, get("/$token/").status)
    }

    @Test
    fun refusesConnectionsBeyondTheLimit() {
        server.stop()
        startServer(maxConnections = 1)
        Socket(InetAddress.getLoopbackAddress(), server.port).use { idle ->
            idle.getOutputStream().write("GET".toByteArray()) // holds the only slot
            Thread.sleep(200)
            assertEquals(503, get("/$token/").status)
        }
        waitFor { get("/$token/").status == 200 }
    }

    @Test
    fun stopClosesTheListeningSocket() {
        val port = server.port
        server.stop()
        assertTrue(runCatching { Socket(InetAddress.getLoopbackAddress(), port).close() }.isFailure)
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out" }
            Thread.sleep(20)
        }
    }
}
