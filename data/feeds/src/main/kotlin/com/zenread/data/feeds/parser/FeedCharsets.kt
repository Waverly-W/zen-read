package com.zenread.data.feeds.parser

import java.nio.charset.Charset

/**
 * Picks the charset for a feed body (docs/feeds.md §5.2): a byte-order mark, then the HTTP
 * `Content-Type` charset, then the XML declaration's `encoding`, then UTF-8.
 */
internal object FeedCharsets {
    private val XML_ENCODING = Regex("""^\s*<\?xml[^>]*?\bencoding\s*=\s*["']([A-Za-z0-9._:-]+)["']""")

    fun decode(bytes: ByteArray, httpCharset: Charset?): String {
        bom(bytes)?.let { (charset, length) -> return String(bytes, length, bytes.size - length, charset) }
        val charset = httpCharset?.let(::widen) ?: declared(bytes) ?: Charsets.UTF_8
        return String(bytes, charset)
    }

    /** The charset named by the XML declaration, if it is one this runtime knows. */
    fun declared(bytes: ByteArray): Charset? {
        // The declaration is ASCII in every ASCII-compatible encoding.
        val head = String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1)
        val name = XML_ENCODING.find(head)?.groupValues?.get(1) ?: return null
        return forName(name)
    }

    fun forName(name: String): Charset? =
        runCatching { Charset.forName(name.trim()) }.getOrNull()?.let(::widen)

    /**
     * Supersets that browsers substitute too: feeds labelled GB2312/GBK routinely contain
     * characters only GB18030 has, and "ISO-8859-1" content is nearly always windows-1252.
     */
    private fun widen(charset: Charset): Charset = when (charset.name().uppercase()) {
        "GB2312", "GBK", "EUC-CN", "X-EUC-CN" -> runCatching { Charset.forName("GB18030") }.getOrDefault(charset)
        "ISO-8859-1", "US-ASCII" -> runCatching { Charset.forName("windows-1252") }.getOrDefault(charset)
        else -> charset
    }

    private fun bom(bytes: ByteArray): Pair<Charset, Int>? {
        fun at(i: Int) = if (i < bytes.size) bytes[i].toInt() and 0xff else -1
        return when {
            at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF -> Charsets.UTF_8 to 3
            at(0) == 0xFE && at(1) == 0xFF -> Charsets.UTF_16BE to 2
            at(0) == 0xFF && at(1) == 0xFE -> Charsets.UTF_16LE to 2
            else -> null
        }
    }
}
