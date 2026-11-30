package com.zenread.data.library.txt

import java.io.ByteArrayInputStream
import java.io.StringReader
import java.nio.charset.Charset
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TxtTextTest {
    private val sample = "第一章 开始\n\u3000\u3000他说：“你好，世界。”\nThe end.\n"

    private fun detect(bytes: ByteArray) = TxtEncodingDetector.scan(ByteArrayInputStream(bytes)).encoding

    private fun decode(bytes: ByteArray): List<String> {
        val encoding = detect(bytes)
        val lines = mutableListOf<String>()
        TxtToEpub.forEachLine(ByteArrayInputStream(bytes), encoding) { _, text, _ -> lines += text }
        return lines
    }

    @Test
    fun `utf-8 without a bom`() {
        val encoding = detect(sample.toByteArray(Charsets.UTF_8))
        assertEquals(Charsets.UTF_8, encoding.charset)
        assertEquals(0, encoding.bomLength)
        assertEquals(listOf("第一章 开始", "他说：“你好，世界。”", "The end."), decode(sample.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `plain ascii is utf-8`() {
        assertEquals(Charsets.UTF_8, detect("Hello\nworld\n".toByteArray(Charsets.US_ASCII)).charset)
    }

    @Test
    fun `utf-8 bom is skipped`() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + sample.toByteArray(Charsets.UTF_8)
        val encoding = detect(bytes)
        assertEquals(Charsets.UTF_8, encoding.charset)
        assertEquals(3, encoding.bomLength)
        assertEquals("第一章 开始", decode(bytes).first())
    }

    @Test
    fun `utf-16 with a bom`() {
        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + sample.toByteArray(Charsets.UTF_16LE)
        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + sample.toByteArray(Charsets.UTF_16BE)
        assertEquals(TxtEncoding(Charsets.UTF_16LE, 2), detect(le))
        assertEquals(TxtEncoding(Charsets.UTF_16BE, 2), detect(be))
        assertEquals(decode(sample.toByteArray(Charsets.UTF_8)), decode(le))
        assertEquals(decode(sample.toByteArray(Charsets.UTF_8)), decode(be))
    }

    @Test
    fun `utf-16 without a bom is recognised by its zero bytes`() {
        val text = "Chapter 1\nIt was a dark and stormy night.\n"
        assertEquals(Charsets.UTF_16LE, detect(text.toByteArray(Charsets.UTF_16LE)).charset)
        assertEquals(Charsets.UTF_16BE, detect(text.toByteArray(Charsets.UTF_16BE)).charset)
    }

    @Test
    fun `gbk text falls back to gb18030`() {
        val bytes = sample.toByteArray(Charset.forName("GBK"))
        assertEquals(TxtEncodingDetector.GB18030, detect(bytes).charset)
        assertEquals(decode(sample.toByteArray(Charsets.UTF_8)), decode(bytes))
    }

    @Test
    fun `gb18030 four-byte characters decode`() {
        val text = "第一章 𠀀字与€\n正文"
        val bytes = text.toByteArray(TxtEncodingDetector.GB18030)
        assertEquals(TxtEncodingDetector.GB18030, detect(bytes).charset)
        assertEquals(listOf("第一章 𠀀字与€", "正文"), decode(bytes))
    }

    @Test
    fun `utf-8 sequence split across read chunks is still utf-8`() {
        val text = "a".repeat(64 * 1024 - 1) + "中文".repeat(10)
        assertEquals(Charsets.UTF_8, detect(text.toByteArray(Charsets.UTF_8)).charset)
    }

    @Test
    fun `invalid utf-8 late in the file still falls back`() {
        val bytes = ("a".repeat(200_000) + "\n").toByteArray() + "中文".toByteArray(Charset.forName("GBK"))
        assertEquals(TxtEncodingDetector.GB18030, detect(bytes).charset)
    }

    @Test
    fun `scan hashes the whole file`() {
        val bytes = sample.toByteArray()
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        assertArrayEquals(expected, TxtEncodingDetector.scan(ByteArrayInputStream(bytes)).sha256)
    }

    @Test
    fun `line endings are normalised`() {
        val reader = TxtLineReader(StringReader("a\r\nb\rc\n\nd"))
        assertEquals(listOf("a", "b", "c", "", "d"), generateSequence { reader.next() }.toList())
    }

    @Test
    fun `long lines are cut after a sentence end`() {
        val sentence = "这是一个很长的句子。"
        val line = sentence.repeat(1000)
        val reader = TxtLineReader(StringReader(line + "\n下一行"))
        val pieces = mutableListOf<Pair<String, Boolean>>()
        while (true) pieces += (reader.next() ?: break) to reader.continued
        assertEquals("下一行", pieces.last().first)
        assertFalse(pieces.last().second)
        val cut = pieces.dropLast(1)
        assertTrue(cut.size > 1)
        assertFalse(cut.first().second)
        assertTrue(cut.drop(1).all { it.second })
        assertTrue(cut.all { it.first.length <= TxtLineReader.MAX_PIECE && it.first.endsWith("。") })
        assertEquals(line, cut.joinToString("") { it.first })
    }

    @Test
    fun `hard cuts never split a surrogate pair`() {
        val line = "😀".repeat(5000)
        val reader = TxtLineReader(StringReader(line), maxPiece = 101)
        val pieces = generateSequence { reader.next() }.toList()
        assertEquals(line, pieces.joinToString(""))
        assertTrue(pieces.all { !Character.isHighSurrogate(it.last()) && !Character.isLowSurrogate(it.first()) })
    }

    @Test
    fun `clean trims indentation and drops characters xml cannot hold`() {
        assertEquals("正文", TxtText.clean("\u3000\u3000正文 \t"))
        assertEquals("ab", TxtText.clean("\u00A0a\u0001\u0008b\uFEFF"))
        assertEquals("a\tb", TxtText.clean("a\tb"))
        assertEquals("ab", TxtText.clean("a\uD800b\uDC00"))
        assertEquals("😀", TxtText.clean(" 😀 "))
        assertEquals("x", TxtText.clean("\u0001 x"))
        assertEquals("", TxtText.clean(" \u3000\u0002 "))
    }

    @Test
    fun `xml escaping`() {
        assertEquals("a &lt;b&gt; &amp; &quot;c&quot; &apos;d&apos;", TxtText.escapeXml("a <b> & \"c\" 'd'"))
        assertEquals("ok", TxtText.escapeXml("o\u0000k"))
        assertEquals("第 1 章", TxtText.collapseSpaces("第\u3000 1\t章 "))
    }
}
