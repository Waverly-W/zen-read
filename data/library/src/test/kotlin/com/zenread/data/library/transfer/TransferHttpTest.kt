package com.zenread.data.library.transfer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class TransferHttpTest {
    private fun parse(text: String) = HttpRequestParser.parse(ByteArrayInputStream(text.toByteArray(Charsets.ISO_8859_1)))

    private fun status(text: String): Int = assertThrows(HttpException::class.java) { parse(text) }.status

    @Test
    fun parsesRequestLineAndHeaders() {
        val request = parse("PUT /abc/upload?x=1 HTTP/1.1\r\nHost: 1.2.3.4:8123\r\nContent-Length: 42\r\nX-File-Name: a%20b.epub\r\n\r\n")
        assertEquals("PUT", request.method)
        assertEquals("/abc/upload", request.path)
        assertEquals("1.2.3.4:8123", request.header("host"))
        assertEquals(42L, request.contentLength)
        assertEquals("a%20b.epub", request.header("x-file-name"))
    }

    @Test
    fun acceptsBareLineFeedsAndLeadingBlankLine() {
        val request = parse("\r\nGET / HTTP/1.0\nHost: x\n\n")
        assertEquals("GET", request.method)
        assertEquals("x", request.header("host"))
        assertNull(request.contentLength)
    }

    @Test
    fun leavesTheBodyUnread() {
        val input = ByteArrayInputStream("PUT /t HTTP/1.1\r\nContent-Length: 4\r\n\r\nBODY".toByteArray())
        HttpRequestParser.parse(input)
        assertEquals("BODY", input.readBytes().decodeToString())
    }

    @Test
    fun rejectsMalformedRequests() {
        assertEquals(400, status("GARBAGE\r\n\r\n"))
        assertEquals(400, status("GET  / HTTP/1.1\r\n\r\n"))
        assertEquals(400, status("get / HTTP/1.1\r\n\r\n"))
        assertEquals(400, status("GET http://x/ HTTP/1.1\r\n\r\n"))
        assertEquals(505, status("GET / HTTP/2.0\r\n\r\n"))
        assertEquals(400, status("GET / HTTP/1.1\r\nNoColon\r\n\r\n"))
        assertEquals(400, status("GET / HTTP/1.1\r\nA: b\r\n folded\r\n\r\n"))
        assertEquals(400, status("GET / HTTP/1.1\r\nBad Name: b\r\n\r\n"))
        assertEquals(400, status("GET / HTTP/1.1\r\nA: b\u0000c\r\n\r\n"))
        assertEquals(400, status("GET / HTTP/1.1\r\nHost: x\r\n")) // ends before the blank line
    }

    @Test
    fun rejectsConflictingContentLength() {
        assertEquals(400, status("PUT / HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\n"))
        assertEquals(1L, parse("PUT / HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 1\r\n\r\n").contentLength)
    }

    @Test
    fun invalidContentLengthIsMinusOne() {
        assertEquals(-1L, parse("PUT / HTTP/1.1\r\nContent-Length: -5\r\n\r\n").contentLength)
        assertEquals(-1L, parse("PUT / HTTP/1.1\r\nContent-Length: 12abc\r\n\r\n").contentLength)
        assertEquals(-1L, parse("PUT / HTTP/1.1\r\nContent-Length: 99999999999999999999\r\n\r\n").contentLength)
    }

    @Test
    fun boundsTheHead() {
        val longHeader = "GET / HTTP/1.1\r\nX: " + "a".repeat(HttpRequestParser.MAX_HEAD_BYTES) + "\r\n\r\n"
        assertEquals(431, status(longHeader))
        val many = "GET / HTTP/1.1\r\n" + (1..HttpRequestParser.MAX_HEADERS + 1).joinToString("") { "H$it: v\r\n" } + "\r\n"
        assertEquals(431, status(many))
    }

    @Test
    fun emptyConnectionIsEof() {
        assertThrows(EOFException::class.java) { parse("") }
    }

    @Test
    fun decodesComponents() {
        assertEquals("三体 第一部.txt", decodeComponent("%E4%B8%89%E4%BD%93%20%E7%AC%AC%E4%B8%80%E9%83%A8.txt"))
        assertEquals("a+b.epub", decodeComponent("a+b.epub"))
        assertNull(decodeComponent("%E4%B8"))
        assertNull(decodeComponent("%zz"))
        assertNull(decodeComponent("%-1"))
        assertNull(decodeComponent("%4"))
    }

    @Test
    fun escapesJson() {
        assertEquals("\"a\\\"b\\\\c\\n\\u0001\\u2028\"", jsonString("a\"b\\c\n\u0001\u2028"))
        assertEquals("\"书\"", jsonString("书"))
    }

    @Test
    fun copiesExactlyOrFails() {
        val out = ByteArrayOutputStream()
        val data = ByteArray(200_000) { it.toByte() }
        copyExactly(ByteArrayInputStream(data + ByteArray(10)), out, data.size.toLong(), ByteArray(1000))
        assertArrayEquals(data, out.toByteArray())
        assertThrows(EOFException::class.java) {
            copyExactly(ByteArrayInputStream(ByteArray(10)), ByteArrayOutputStream(), 11)
        }
    }
}
