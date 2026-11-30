package com.zenread.data.library.transfer

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale

/** The request line and headers of one HTTP/1.x request; the body stays in the socket. */
internal data class HttpRequest(
    val method: String,
    /** Path without the query, e.g. `/k7m2x9qh/upload`. */
    val path: String,
    val headers: Map<String, String>,
) {
    /** Header value by lower-case [name]. */
    fun header(name: String): String? = headers[name]

    /**
     * The declared body length: null when absent, -1 when it is not a valid non-negative number.
     */
    val contentLength: Long?
        get() = headers["content-length"]?.let { it.toLongOrNull()?.takeIf { n -> n >= 0 } ?: -1 }
}

/** A request that cannot be served; the server answers with [status] and closes. */
internal class HttpException(val status: Int, message: String) : IOException(message)

/**
 * Reads the head of an HTTP/1.x request (request line and headers) byte by byte, so nothing of
 * the body is consumed. Bounded: [MAX_HEAD_BYTES] in total and [MAX_HEADERS] header lines.
 */
internal object HttpRequestParser {
    const val MAX_HEAD_BYTES = 16 * 1024
    const val MAX_HEADERS = 64

    fun parse(input: InputStream): HttpRequest {
        val lines = readHead(input)
        val requestLine = lines.firstOrNull() ?: throw HttpException(400, "Empty request")
        val parts = requestLine.split(' ')
        if (parts.size != 3) throw HttpException(400, "Bad request line")
        val (method, target, version) = parts
        if (version != "HTTP/1.1" && version != "HTTP/1.0") throw HttpException(505, "Unsupported version")
        if (method.isEmpty() || !method.all { it in 'A'..'Z' }) throw HttpException(400, "Bad method")
        if (!target.startsWith('/')) throw HttpException(400, "Bad target")

        if (lines.size - 1 > MAX_HEADERS) throw HttpException(431, "Too many headers")
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            // Obsolete line folding (a header continued on a line starting with whitespace) is rejected.
            if (colon <= 0 || line[0] == ' ' || line[0] == '\t') throw HttpException(400, "Bad header")
            val name = line.substring(0, colon).lowercase()
            if (name.any { it == ' ' || it == '\t' }) throw HttpException(400, "Bad header name")
            val value = line.substring(colon + 1).trim()
            val previous = headers.put(name, value)
            // Two different lengths would let the body boundary be read two ways.
            if (name == "content-length" && previous != null && previous != value) {
                throw HttpException(400, "Conflicting Content-Length")
            }
        }
        return HttpRequest(method, target.substringBefore('?'), headers)
    }

    /** Lines of the head up to the empty line; accepts CRLF and bare LF. */
    private fun readHead(input: InputStream): List<String> {
        val lines = ArrayList<String>()
        val line = java.io.ByteArrayOutputStream(128)
        var total = 0
        while (true) {
            val b = input.read()
            if (b < 0) {
                if (total == 0) throw EOFException("Connection closed before a request")
                throw HttpException(400, "Truncated request")
            }
            if (++total > MAX_HEAD_BYTES) throw HttpException(431, "Request head too large")
            when (b) {
                '\n'.code -> {
                    val bytes = line.toByteArray()
                    val end = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                    val text = String(bytes, 0, end, StandardCharsets.ISO_8859_1)
                    line.reset()
                    if (text.isEmpty()) {
                        // Tolerate blank lines before the request line (RFC 9112 §2.2).
                        if (lines.isEmpty()) continue
                        return lines
                    }
                    if (text.any { it.code < 0x20 && it != '\t' || it.code == 0x7f }) {
                        throw HttpException(400, "Control character in head")
                    }
                    lines += text
                }
                else -> line.write(b)
            }
        }
    }
}

internal object HttpResponses {
    private val reasons = mapOf(
        200 to "OK", 301 to "Moved Permanently", 400 to "Bad Request", 403 to "Forbidden",
        404 to "Not Found", 405 to "Method Not Allowed", 408 to "Request Timeout",
        411 to "Length Required", 413 to "Content Too Large", 415 to "Unsupported Media Type",
        421 to "Misdirected Request", 431 to "Request Header Fields Too Large",
        500 to "Internal Server Error", 501 to "Not Implemented", 503 to "Service Unavailable",
        505 to "HTTP Version Not Supported", 507 to "Insufficient Storage",
    )

    /**
     * Headers on every response: nothing is cached or framed, and the page may only talk to
     * this server (inline script and style are part of the single self-contained page).
     */
    private const val COMMON_HEADERS =
        "Cache-Control: no-store\r\n" +
            "X-Content-Type-Options: nosniff\r\n" +
            "X-Frame-Options: DENY\r\n" +
            "Referrer-Policy: no-referrer\r\n" +
            "Content-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; " +
            "style-src 'unsafe-inline'; connect-src 'self'; img-src data:; base-uri 'none'; " +
            "form-action 'none'; frame-ancestors 'none'\r\n" +
            "Connection: close\r\n"

    fun write(
        out: OutputStream,
        status: Int,
        contentType: String,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap(),
        headOnly: Boolean = false,
    ) {
        val head = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reasons[status] ?: "Status").append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            extraHeaders.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
            append(COMMON_HEADERS)
            append("\r\n")
        }
        out.write(head.toByteArray(StandardCharsets.ISO_8859_1))
        if (!headOnly) out.write(body)
        out.flush()
    }

    fun text(out: OutputStream, status: Int, message: String) =
        write(out, status, "text/plain; charset=utf-8", message.toByteArray(StandardCharsets.UTF_8))

    fun json(out: OutputStream, status: Int, json: String) =
        write(out, status, "application/json; charset=utf-8", json.toByteArray(StandardCharsets.UTF_8))
}

/** Percent-decodes a UTF-8 header value (`encodeURIComponent` on the page); null if malformed. */
internal fun decodeComponent(value: String): String? {
    // Not URLDecoder: it turns '+' into a space and silently replaces invalid UTF-8.
    val bytes = java.io.ByteArrayOutputStream(value.length)
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c == '%') {
            if (i + 2 >= value.length) return null
            val high = Character.digit(value[i + 1], 16)
            val low = Character.digit(value[i + 2], 16)
            if (high < 0 || low < 0) return null
            bytes.write(high * 16 + low)
            i += 3
        } else {
            // Header values are Latin-1 on the wire; anything else must arrive percent-encoded.
            if (c.code > 0x7f) return null
            bytes.write(c.code)
            i++
        }
    }
    return try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes.toByteArray()))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }
}

/** Minimal JSON string literal. */
internal fun jsonString(value: String): String = buildString(value.length + 2) {
    append('"')
    for (c in value) {
        when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' || c.code == 0x2028 || c.code == 0x2029 -> append(String.format(Locale.ROOT, "\\u%04x", c.code))
            else -> append(c)
        }
    }
    append('"')
}

/**
 * Copies exactly [length] bytes from [input] to [output].
 * @throws EOFException if the stream ends first (the client gave up mid-upload).
 */
internal fun copyExactly(input: InputStream, output: OutputStream, length: Long, buffer: ByteArray = ByteArray(64 * 1024)) {
    var remaining = length
    while (remaining > 0) {
        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
        if (read < 0) throw EOFException("Upload ended after ${length - remaining} of $length bytes")
        output.write(buffer, 0, read)
        remaining -= read
    }
}
