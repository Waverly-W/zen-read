package com.zenread.reader.engine

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Checks the shipped OpenCC tables (`assets/reader/opencc/`) that `chinese-convert.js` uses.
 * The page rewrites text in place and every saved position addresses characters by UTF-16
 * offset, so no mapping may change the length of the text.
 */
class ChineseConversionTablesTest {
    private class Table(val chars: Map<String, String>, val phrases: Map<String, String>) {
        private val longest = phrases.keys.groupBy { it[0] }.mapValues { (_, keys) -> keys.maxOf { it.length } }

        /** Mirrors `convertText` in chinese-convert.js: longest phrase first, then characters. */
        fun convert(text: String): String {
            val out = StringBuilder()
            var i = 0
            while (i < text.length) {
                val max = longest[text[i]]
                if (max != null) {
                    val match = (minOf(max, text.length - i) downTo 2).firstNotNullOfOrNull { len ->
                        phrases[text.substring(i, i + len)]?.let { len to it }
                    }
                    if (match != null) {
                        out.append(match.second)
                        i += match.first
                        continue
                    }
                }
                val size = if (Character.isHighSurrogate(text[i]) && i + 1 < text.length) 2 else 1
                val char = text.substring(i, i + size)
                out.append(chars[char] ?: char)
                i += size
            }
            return out.toString()
        }
    }

    private fun lines(name: String): List<String> {
        val file = File("src/main/assets/reader/opencc/$name")
        assertTrue("$file is missing", file.isFile)
        // Keep the lazily loaded asset small.
        assertTrue("$name is ${file.length()} bytes", file.length() < 300_000)
        return file.readLines(Charsets.UTF_8).filter { it.isNotEmpty() && !it.startsWith("#") }
    }

    private fun load(name: String): Table {
        val chars = mutableMapOf<String, String>()
        val phrases = mutableMapOf<String, String>()
        for (line in lines(name)) {
            val parts = line.split('\t')
            assertEquals("one tab in '$line'", 2, parts.size)
            val (from, to) = parts
            assertTrue("empty mapping '$line'", from.isNotEmpty())
            // The hard rule: same UTF-16 length, so offsets stay valid.
            assertEquals("length changes in '$line'", from.length, to.length)
            val single = from.codePointCount(0, from.length) == 1
            val target = if (single) chars else phrases
            assertNull("duplicate '$from'", target.put(from, to))
            if (single) {
                assertEquals("'$line' maps to more than one character", 1, to.codePointCount(0, to.length))
                assertFalse("identity mapping '$line'", from == to)
            }
            // Nothing below U+2E80 is converted; the page skips those code units.
            assertTrue("'$line' starts below U+2E80", from[0].code >= 0x2E80)
        }
        return Table(chars, phrases)
    }

    private val s2t by lazy { load("s2t.txt") }
    private val t2s by lazy { load("t2s.txt") }

    @Test
    fun `simplified to traditional characters`() {
        assertEquals("後", s2t.chars["后"])
        assertEquals("發", s2t.chars["发"])
        assertEquals("臺", s2t.chars["台"])
        assertEquals("國", s2t.chars["国"])
    }

    @Test
    fun `traditional to simplified characters`() {
        assertEquals("后", t2s.chars["後"])
        assertEquals("发", t2s.chars["發"])
        assertEquals("发", t2s.chars["髮"])
        assertEquals("台", t2s.chars["臺"])
        // 台 is already simplified.
        assertNull(t2s.chars["台"])
    }

    @Test
    fun `phrases resolve one-to-many characters`() {
        assertEquals("皇后的頭髮很乾淨", s2t.convert("皇后的头发很干净"))
        assertEquals("以後發現", s2t.convert("以后发现"))
        assertEquals("五公里", s2t.convert("五公里"))
        assertEquals("头发后来干了", t2s.convert("頭髮後來乾了"))
        assertEquals("乾隆", t2s.convert("乾隆"))
    }

    @Test
    fun `conversion keeps the length of mixed text`() {
        val text = "第一章 后来 2024 年，他在台北发现了𠀀 English 头发。"
        for (table in listOf(s2t, t2s)) {
            val converted = table.convert(text)
            assertEquals(text.length, converted.length)
            assertEquals(text.length, t2s.convert(s2t.convert(text)).length)
        }
    }
}
