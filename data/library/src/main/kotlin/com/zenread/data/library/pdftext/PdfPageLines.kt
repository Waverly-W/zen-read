package com.zenread.data.library.pdftext

import com.zenread.data.library.txt.TxtText
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A piece of text where the PDF puts it: points, [y] is the baseline counted from the page's top. */
internal data class TextRun(val x: Float, val y: Float, val width: Float, val size: Float, val text: String) {
    val right: Float get() = x + width
}

/** One page as `pdf-text.js` reads it. */
internal class PdfPage(
    val index: Int,
    val width: Float,
    val height: Float,
    val runs: List<TextRun>,
    /** Little or no text, but something to see: kept as a picture. */
    val picture: Boolean = false,
)

/** Runs on one baseline, left to right. */
internal class PdfLine(val runs: List<TextRun>) {
    val text: String = PdfPageLines.textOf(runs)
    val left: Float = runs.first().x
    val right: Float = runs.maxOf { it.right }

    /** Font size of most of the characters. */
    val size: Float = runs.groupingBy { it.size }.fold(0) { n, run -> n + run.text.length }.maxBy { it.value }.key
    val baseline: Float = runs.filter { it.size == size }.maxBy { it.text.length }.y
    val width: Float get() = right - left
}

/** Everything on one baseline across the page. */
internal class PdfRow(val runs: List<TextRun>) {
    val line = PdfLine(runs)
    val baseline: Float get() = line.baseline
    val size: Float get() = line.size

    /** Whether text runs over [x], or stands so close on both sides that it is one line. */
    fun crosses(x: Float): Boolean {
        var before = Float.NEGATIVE_INFINITY
        var after = Float.POSITIVE_INFINITY
        for (run in runs) when {
            run.text.isBlank() -> Unit
            run.right <= x + 1 -> before = max(before, run.right)
            run.x >= x - 1 -> after = min(after, run.x)
            else -> return true
        }
        return after - before < PdfPageLines.MIN_GUTTER * size
    }
}

internal enum class ColumnKind { FULL, LEFT, RIGHT }

/** Lines that follow each other, top to bottom. */
internal class PdfColumn(val kind: ColumnKind, val lines: List<PdfLine>)

/**
 * From positioned runs to lines in reading order (docs/pdf-reflow.md §3.1): rows by baseline, then
 * one column or two (left before right, between lines that cross both).
 */
internal object PdfPageLines {
    /** The space between two columns is at least this wide, in font sizes. */
    const val MIN_GUTTER = 0.8f

    /** Columns shorter than this are not columns. */
    private const val MIN_COLUMN_LINES = 5

    fun rows(page: PdfPage): List<PdfRow> {
        val runs = withDropCaps(withoutDoubles(page.runs.filter { it.size > 0 && it.text.isNotEmpty() }))
            .sortedWith(compareBy({ it.y }, { it.x }))
        val rows = ArrayList<PdfRow>()
        val row = ArrayList<TextRun>()
        var main: TextRun? = null
        fun close() {
            row.sortBy { it.x }
            val runs = row.dropWhile { clean(it.text).isEmpty() }.dropLastWhile { clean(it.text).isEmpty() }
            if (runs.isNotEmpty()) rows += PdfRow(runs)
            row.clear()
            main = null
        }
        for (run in runs) {
            val reference = main
            if (reference != null && run.y - reference.y > SAME_ROW * max(run.size, reference.size)) close()
            row += run
            // The largest text sets the baseline; superscripts come first and join it.
            if (run.text.isNotBlank() && (main?.let { run.size > it.size } != false)) main = run
            if (main == null) main = run
        }
        if (row.isNotEmpty()) close()
        return rows
    }

    /** Columns of [rows] in the order they are read. */
    fun columns(rows: List<PdfRow>): List<PdfColumn> {
        val gutter = gutter(rows) ?: return if (rows.isEmpty()) emptyList() else listOf(PdfColumn(ColumnKind.FULL, rows.map { it.line }))
        val columns = ArrayList<PdfColumn>()
        val full = ArrayList<PdfLine>()
        val left = ArrayList<PdfLine>()
        val right = ArrayList<PdfLine>()
        fun flush(kind: ColumnKind, lines: ArrayList<PdfLine>) {
            if (lines.isNotEmpty()) columns += PdfColumn(kind, lines.sortedBy { it.baseline })
            lines.clear()
        }
        for (row in rows) {
            if (row.crosses(gutter)) {
                flush(ColumnKind.LEFT, left)
                flush(ColumnKind.RIGHT, right)
                full += row.line
                continue
            }
            flush(ColumnKind.FULL, full)
            val (l, r) = row.runs.filter { it.text.isNotBlank() || it.right <= gutter || it.x >= gutter }.partition { it.x < gutter - 1 }
            part(l)?.let { left += it }
            part(r)?.let { right += it }
        }
        flush(ColumnKind.FULL, full)
        flush(ColumnKind.LEFT, left)
        flush(ColumnKind.RIGHT, right)
        return columns
    }

    /** The text of runs that follow each other on one line, with the spaces the gaps stand for. */
    fun textOf(runs: List<TextRun>): String {
        val out = StringBuilder()
        var right = 0f
        var spaced = false
        for (run in runs) {
            val text = clean(run.text)
            if (text.isEmpty()) {
                spaced = true
                continue
            }
            if (out.isNotEmpty()) {
                val gap = (run.x - right) / run.size
                val blank = spaced || run.text[0].isWhitespace()
                val cjk = (if (isCjk(out[out.length - 1])) 1 else 0) + if (isCjk(text[0])) 1 else 0
                // Justified Chinese has small gaps everywhere; only a wide one is a space.
                val space = when (cjk) {
                    2 -> gap > if (blank) 0.2f else 0.7f
                    1 -> gap > 0.35f
                    else -> blank || gap > 0.15f
                }
                if (space) out.append(' ')
            }
            out.append(text)
            right = max(right, run.right)
            spaced = run.text.last().isWhitespace()
        }
        return out.toString()
    }

    fun isCjk(c: Char): Boolean = c in '\u2E80'..'\uA4CF' || c in '\uF900'..'\uFAFF' || c in '\uFF00'..'\uFFEF' ||
        c in '\uFE30'..'\uFE4F' || c in '\uD840'..'\uD8BF' || c in "“”‘’…—·"

    /** XML-safe and trimmed, so offsets into it are offsets into the finished book. */
    private fun clean(text: String): String {
        val plain = if (text.none(::isVariant)) text else buildString {
            for (c in text) if (isVariant(c)) append(Normalizer.normalize(c.toString(), Normalizer.Form.NFKC)) else append(c)
        }
        return TxtText.collapseSpaces(TxtText.clean(plain))
    }

    /** Radicals and ligatures many PDFs have in place of the ordinary characters (⽂ for 文, ﬁ for fi). */
    private fun isVariant(c: Char) = c in '\u2E80'..'\u2FDF' || c in '\uFB00'..'\uFB06' || c in '\uF900'..'\uFAFF'

    private fun part(runs: List<TextRun>): PdfLine? =
        runs.dropWhile { it.text.isBlank() }.dropLastWhile { it.text.isBlank() }.takeIf { it.isNotEmpty() }?.let(::PdfLine)

    /** Where the space between two columns is, or null on a page with one. */
    private fun gutter(rows: List<PdfRow>): Float? {
        if (rows.size < MIN_COLUMN_LINES) return null
        val areaLeft = rows.minOf { it.line.left }
        val areaRight = rows.maxOf { it.line.right }
        val area = areaRight - areaLeft
        val candidates = generateSequence(areaLeft + area * 0.35f) { it + 2 }.takeWhile { it < areaLeft + area * 0.65f }
            .map { x -> x to rows.count { it.crosses(x) } }.toList()
        val fewest = candidates.minOfOrNull { it.second } ?: return null
        if (fewest > rows.size * 0.4f) return null
        val x = middleOfLongest(candidates, fewest)
        val left = ArrayList<PdfLine>()
        val right = ArrayList<PdfLine>()
        for (row in rows) if (!row.crosses(x)) {
            val (l, r) = row.runs.partition { it.x < x - 1 }
            part(l)?.let { left += it }
            part(r)?.let { right += it }
        }
        if (left.size < MIN_COLUMN_LINES || right.size < MIN_COLUMN_LINES) return null
        // Page numbers of a contents page are a narrow column of their own; they stay with their lines.
        if (median(left.map { it.width }) < (x - areaLeft) * 0.55f) return null
        if (median(right.map { it.width }) < (areaRight - x) * 0.55f) return null
        val shared = min(left.last().baseline, right.last().baseline) - max(left[0].baseline, right[0].baseline)
        val shorter = min(left.last().baseline - left[0].baseline, right.last().baseline - right[0].baseline)
        return x.takeIf { shared > 0 && shared >= shorter * 0.5f }
    }

    /** The middle of the longest stretch of [candidates] with [count] crossings. */
    private fun middleOfLongest(candidates: List<Pair<Float, Int>>, count: Int): Float {
        var best = 0..-1
        var from = -1
        for (i in 0..candidates.size) {
            if (candidates.getOrNull(i)?.second == count) {
                if (from < 0) from = i
            } else if (from >= 0) {
                if (i - from > best.last - best.first + 1) best = from until i
                from = -1
            }
        }
        return (candidates[best.first].first + candidates[best.last].first) / 2
    }

    /** Bold imitated by printing the same text twice, a hair apart. */
    private fun withoutDoubles(runs: List<TextRun>): List<TextRun> {
        val seen = HashMap<String, MutableList<TextRun>>()
        return runs.filter { run ->
            if (run.text.isBlank()) return@filter true
            val same = seen.getOrPut(run.text) { ArrayList(1) }
            val double = same.any { abs(it.x - run.x) < 0.2f * run.size && abs(it.y - run.y) < 0.2f * run.size }
            if (!double) same += run
            !double
        }
    }

    /** Moves a big first letter in front of the first of the lines beside it. */
    private fun withDropCaps(runs: List<TextRun>): List<TextRun> {
        if (runs.none { it.text.trim().length == 1 }) return runs
        return runs.map { cap ->
            if (cap.text.trim().length != 1 || !cap.text.trim()[0].isLetter()) return@map cap
            val beside = runs.filter {
                it !== cap && it.text.isNotBlank() && cap.size > 1.8f * it.size && it.x >= cap.right - 1 && it.x - cap.right < it.size &&
                    it.y < cap.y + 1 && it.y > cap.y - cap.size
            }
            val first = beside.minByOrNull { it.y }
            // On one baseline it is a big word, not a drop cap.
            if (first == null || cap.y - first.y < first.size * 0.5f) return@map cap
            TextRun(first.x - first.size * 0.5f, first.y, first.size * 0.5f, first.size, cap.text.trim())
        }
    }

    private const val SAME_ROW = 0.4f
}

internal fun median(values: List<Float>): Float = values.sorted().let { it[it.size / 2] }
