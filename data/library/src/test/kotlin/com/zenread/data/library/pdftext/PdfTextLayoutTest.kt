package com.zenread.data.library.pdftext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Paragraphs from positioned text (docs/pdf-reflow.md §3), on pages made up here: 400 × 600 points. */
class PdfTextLayoutTest {
    /** A line of [text]; Latin letters are half as wide as the font size, Chinese ones as wide. */
    private fun line(text: String, x: Float, y: Float, size: Float = 10f) =
        TextRun(x, y, text.sumOf { (if (PdfPageLines.isCjk(it)) size else size / 2).toDouble() }.toFloat(), size, text)

    private fun page(index: Int, vararg runs: TextRun, picture: Boolean = false) = PdfPage(index, 400f, 600f, runs.toList(), picture)

    /** [lines] from [y] down, 14 points apart. */
    private fun lines(x: Float, y: Float, vararg lines: String, size: Float = 10f) =
        lines.mapIndexed { i, text -> line(text, x, y + i * 14f, size) }.toTypedArray()

    private fun blocks(vararg pages: PdfPage) = PdfTextLayout.blocks { pages.asSequence() }
    private fun texts(vararg pages: PdfPage) = blocks(*pages).map { it.text }

    /** A full line of 60 letters (300 points). */
    private fun full(start: String) = (start + " " + "lorem ipsum dolor sit amet ".repeat(4)).take(59).trimEnd().padEnd(60, 'x')

    @Test
    fun linesBecomeParagraphs() {
        val result = texts(
            page(
                0,
                *lines(50f, 100f, full("One"), full("two"), "ends here."),
                *lines(50f, 142f, full("Another"), full("goes on"), "and stops."),
            ),
        )
        assertEquals(2, result.size)
        assertEquals("${full("One")} ${full("two")} ends here.", result[0])
        assertTrue(result[1].startsWith("Another"))
    }

    @Test
    fun indentAndGapStartParagraphs() {
        val result = texts(
            page(
                0,
                *lines(50f, 100f, full("A"), full("B")),
                *lines(70f, 128f, full("Indented").take(56)),
                *lines(50f, 142f, full("C"), full("D")),
                *lines(50f, 184f, full("After a gap"), full("E")),
            ),
        )
        assertEquals(listOf("A", "Indented", "After a gap"), result.map { r -> listOf("After a gap", "Indented", "A").first { r.startsWith(it) } })
    }

    @Test
    fun chineseLinesJoinWithoutSpaces() {
        val result = texts(
            page(
                0,
                line("　　这是第一段的第一行文字，它一直写到了这一行的末尾处", 50f, 100f),
                line("第二行接着写，中间不应该有空格，也写到了这一行的末尾处再", 50f, 118f),
                line("第一段结束。", 50f, 136f),
                line("这是第二段的第一行文字，前面缩进了两格的那种段落写法", 70f, 154f),
                line("第二段用了 PDF 这个词。", 50f, 172f),
            ),
        )
        assertEquals(2, result.size)
        assertFalse(' ' in result[0])
        assertTrue(result[0], result[0].endsWith("末尾处再第一段结束。"))
        assertTrue(result[1], result[1].endsWith("第二段用了 PDF 这个词。"))
    }

    @Test
    fun hyphensAtLineEnds() {
        val result = texts(
            page(
                0,
                line("a well-known fact is that this line is broken in an exam-", 50f, 100f),
                line("ple, and that the next one ends in a word that is well-", 50f, 114f),
                line("known, while names such as the one of Jean-Paul or Anne-", 50f, 128f),
                line("Marie keep theirs.", 50f, 142f),
            ),
        ).single()
        assertTrue(result, "an example, and" in result && "is well-known, while" in result && "Anne-Marie keep" in result)
    }

    @Test
    fun runsOnOneLineGetTheSpacesOfTheirGaps() {
        fun text(vararg runs: TextRun) = PdfPageLines.textOf(runs.toList())
        assertEquals("in one word", text(TextRun(0f, 0f, 10f, 10f, "in"), TextRun(13f, 0f, 9f, 10f, "o"), TextRun(22f, 0f, 10f, 10f, "ne word")))
        assertEquals("中文之间", text(TextRun(0f, 0f, 20f, 10f, "中文"), TextRun(24f, 0f, 20f, 10f, "之间")))
        assertEquals("a b", text(TextRun(0f, 0f, 5f, 10f, "a"), TextRun(5f, 0f, 0f, 10f, " "), TextRun(5.5f, 0f, 5f, 10f, "b")))
    }

    @Test
    fun paragraphRunsOverThePageAndKnowsWhere() {
        val result = blocks(
            page(0, *lines(50f, 500f, full("One"), full("two"))),
            page(1, *lines(50f, 60f, full("three"), "the end.")),
        ).single()
        assertEquals(listOf(0, 1), result.starts.map { it.page })
        assertTrue(result.text.substring(result.starts[1].offset).startsWith("three"))
    }

    @Test
    fun twoColumnsAreReadOneAfterTheOther() {
        fun column(x: Float, name: String) = lines(x, 120f, *Array(10) { i -> "$name$i has thirty letters in it".take(30).padEnd(30, 'x') })
        val result = texts(page(0, line("A title over both columns of the page and more words to it", 50f, 80f), *column(30f, "left"), *column(210f, "right")))
        val all = result.joinToString(" ")
        assertTrue(all, all.startsWith("A title"))
        assertTrue(all, (0..9).map { all.indexOf("left$it") } + (0..9).map { all.indexOf("right$it") } == ((0..9).map { all.indexOf("left$it") } + (0..9).map { all.indexOf("right$it") }).sorted())
        assertTrue(all, all.indexOf("left9") in 0 until all.indexOf("right0"))
    }

    @Test
    fun headersFootersAndPageNumbersGo() {
        val pages = Array(6) { i ->
            page(
                i,
                line(if (i % 2 == 0) "The Name of the Book" else "Chapter ${if (i < 3) "One" else "Two"}", 100f, 30f, 8f),
                *lines(50f, 100f, full("Text$i"), "ends $i."),
                line("${i + 11}", 195f, 580f, 8f),
            )
        }
        val result = texts(*pages)
        assertEquals(6, result.size)
        assertTrue(result.toString(), result.none { "Name" in it || "Chapter" in it || Regex("^\\d+$").matches(it) })
    }

    @Test
    fun largeAndNumberedLinesAreHeadings() {
        val result = blocks(
            page(
                0,
                line("Large heading over", 50f, 60f, 18f),
                line("two lines", 50f, 82f, 18f),
                *lines(50f, 120f, full("One"), "ends."),
                line("第一章 开始", 50f, 170f),
                *lines(50f, 200f, full("Two"), "ends."),
            ),
        )
        assertEquals(listOf("Large heading over two lines", "第一章 开始"), result.filter { it.kind == BlockKind.HEADING }.map { it.text })
    }

    @Test
    fun footnotesAndPicturesWaitForTheParagraph() {
        val result = blocks(
            page(0, *lines(50f, 100f, *Array(8) { full("body$it") }), line("1 A note in small print.", 50f, 560f, 7f)),
            page(1, picture = true),
            page(2, *lines(50f, 60f, full("more"), "and the end.")),
        )
        assertEquals(listOf(BlockKind.PARAGRAPH, BlockKind.NOTE, BlockKind.PICTURE), result.map { it.kind })
        assertTrue(result[0].text.endsWith("and the end."))
    }

    @Test
    fun contentsPageStaysAListWithoutHeadings() {
        val result = blocks(
            page(0, *lines(50f, 100f, *Array(6) { "第${"一二三四五六"[it]}章 标题 ............ ${it * 9 + 1}" })),
            page(1, *lines(50f, 100f, *Array(8) { full("body$it") })),
        )
        assertEquals(6, result.count { it.text.startsWith("第") && it.kind == BlockKind.PARAGRAPH })
        assertEquals(0, result.count { it.kind == BlockKind.HEADING })
    }
}
