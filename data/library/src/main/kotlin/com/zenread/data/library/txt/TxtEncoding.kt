package com.zenread.data.library.txt

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** How to decode a text file: the charset and how many BOM bytes to skip first. */
internal data class TxtEncoding(val charset: Charset, val bomLength: Int)

internal class TxtScan(val encoding: TxtEncoding, val sha256: ByteArray)

/**
 * Encoding detection for plain-text books, in one streaming pass that also
 * hashes the file (the hash becomes the EPUB identifier):
 *
 * 1. A BOM decides (UTF-8, UTF-16LE, UTF-16BE).
 * 2. Without a BOM, mostly-ASCII UTF-16 is recognised by its zero bytes.
 * 3. Otherwise the whole file is decoded as strict UTF-8; any malformed sequence
 *    means GB18030 (a superset of GBK and GB2312, which is what non-UTF-8
 *    Chinese TXT files almost always are).
 */
internal object TxtEncodingDetector {
    val GB18030: Charset = Charset.forName("GB18030")

    private const val CHUNK = 64 * 1024
    private const val UTF16_SAMPLE = 4096

    fun scan(input: InputStream): TxtScan {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(CHUNK)
        var read = readFully(input, buffer)
        val known = bomOf(buffer, read) ?: utf16WithoutBom(buffer, read)?.let { TxtEncoding(it, 0) }
        // Only validated while it still looks like UTF-8; dropped at the first error.
        var utf8: StrictUtf8? = if (known == null) StrictUtf8() else null

        while (read > 0) {
            digest.update(buffer, 0, read)
            if (utf8 != null && !utf8.feed(buffer, read)) utf8 = null
            read = readFully(input, buffer)
        }
        val detected = known ?: if (utf8 != null && utf8.finish()) {
            TxtEncoding(Charsets.UTF_8, 0)
        } else {
            TxtEncoding(GB18030, 0)
        }
        return TxtScan(detected, digest.digest())
    }

    private fun bomOf(bytes: ByteArray, length: Int): TxtEncoding? {
        fun at(i: Int) = bytes[i].toInt() and 0xFF
        return when {
            length >= 3 && at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF -> TxtEncoding(Charsets.UTF_8, 3)
            length >= 2 && at(0) == 0xFF && at(1) == 0xFE -> TxtEncoding(Charsets.UTF_16LE, 2)
            length >= 2 && at(0) == 0xFE && at(1) == 0xFF -> TxtEncoding(Charsets.UTF_16BE, 2)
            else -> null
        }
    }

    /** BOM-less UTF-16 of mostly Latin text has a zero in every other byte. */
    private fun utf16WithoutBom(bytes: ByteArray, length: Int): Charset? {
        val pairs = minOf(length, UTF16_SAMPLE) / 2
        if (pairs < 2) return null
        var evenZeros = 0
        var oddZeros = 0
        for (i in 0 until pairs) {
            if (bytes[2 * i].toInt() == 0) evenZeros++
            if (bytes[2 * i + 1].toInt() == 0) oddZeros++
        }
        return when {
            oddZeros * 10 >= pairs * 3 && evenZeros * 20 < pairs -> Charsets.UTF_16LE
            evenZeros * 10 >= pairs * 3 && oddZeros * 20 < pairs -> Charsets.UTF_16BE
            else -> null
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val n = input.read(buffer, total, buffer.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    /** Validates a byte stream as UTF-8 chunk by chunk, keeping no decoded text. */
    private class StrictUtf8 {
        private val decoder: CharsetDecoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        // A chunk plus up to three bytes of a sequence cut at the previous chunk's end.
        private val input: ByteBuffer = ByteBuffer.allocate(CHUNK + 4)
        private val output: CharBuffer = CharBuffer.allocate(CHUNK)

        fun feed(bytes: ByteArray, length: Int): Boolean {
            input.put(bytes, 0, length)
            input.flip()
            val ok = decode(endOfInput = false)
            input.compact()
            return ok
        }

        fun finish(): Boolean {
            input.flip()
            if (!decode(endOfInput = true)) return false
            output.clear()
            return !decoder.flush(output).isError
        }

        private fun decode(endOfInput: Boolean): Boolean {
            while (true) {
                output.clear()
                val result = decoder.decode(input, output, endOfInput)
                if (result.isError) return false
                if (result.isUnderflow) return true
            }
        }
    }
}
