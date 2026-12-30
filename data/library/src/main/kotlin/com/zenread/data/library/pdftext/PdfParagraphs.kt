package com.zenread.data.library.pdftext

import com.zenread.data.library.txt.HeadingKind
import com.zenread.data.library.txt.HeadingMatcher
import kotlin.math.abs
import kotlin.math.max

internal enum class BlockKind { PARAGRAPH, NOTE, HEADING, PICTURE }

/** Text from [page] (0-based) begins at character [offset] of a block. */
internal data class PageStart(val page: Int, val offset: Int)

/** One paragraph, heading or page picture of the text version. */
internal class PdfBlock(
    val kind: BlockKind,
    val text: String,
    /** Where the pages it runs over begin; the first one at 0. */
    val starts: List<PageStart>,
    val size: Float = 0f,
    /** For headings recognised by their words (第一章, Chapter 1) and not by their size. */
    val words: HeadingKind? = null,
) {
    val page: Int get() = starts[0].page
}

/** What holds for the whole document. */
internal class PdfTextMeasures(
    /** Font size of the body text. */
    val bodySize: Float,
    /** Usual edges of a column by kind and by odd / even page, from pages with enough lines. */
    val edges: Map<Pair<ColumnKind, Int>, ClosedFloatingPointRange<Float>> = emptyMap(),
    /** Words the document writes with a hyphen, lower case: a line break keeps theirs. */
    val hyphenated: Set<String> = emptySet(),
)

/**
 * Joins lines into paragraphs, over columns and pages (docs/pdf-reflow.md §3.3). Feed the pages in
 * order with [page] and [picture], then [finish]; finished blocks go to [emit] in reading order.
 *
 * A paragraph that runs on past a footnote or a full-page picture stays in one piece; what was in
 * between comes after it.
 */
internal class PdfParagraphs(private val measures: PdfTextMeasures, private val emit: (PdfBlock) -> Unit) {
    private class Open(
        val size: Float,
        val left: Float,
        /** A list item, whose other lines are indented under its text. */
        val item: Boolean,
    ) {
        val text = StringBuilder()
        val starts = ArrayList<PageStart>()
        var lines = 0
    }

    /** The last line added, and the right edge it could have reached. */
    private class Previous(val line: PdfLine, val right: Float, val indented: Boolean, val centered: Boolean)

    private class Edges(val left: Float, val right: Float, val hanging: Boolean, val leading: Float)

    private val body = Flow(notes = false)
    private val notes = Flow(notes = true)
    private val waiting = ArrayList<PdfBlock>()
    private var contents = false

    /** Whether paragraphs begin with an indent here; then an unindented line goes on. */
    private var indents = 0

    fun page(page: PdfPage, columns: List<PdfColumn>) {
        contents = isContents(columns)
        for (column in columns) {
            val edges = edges(column, page.index)
            val noteLines = footnotes(column)
            body.column(page.index, column.lines.dropLast(noteLines), edges)
            notes.column(page.index, column.lines.takeLast(noteLines), edges)
        }
        notes.close()
        release()
    }

    fun picture(page: Int) {
        waiting += PdfBlock(BlockKind.PICTURE, "", listOf(PageStart(page, 0)))
        release()
    }

    fun finish() {
        body.close()
        notes.close()
        release()
    }

    /** Notes and pictures wait until the paragraph they interrupt has ended. */
    private fun release() {
        if (body.open != null) return
        waiting.forEach(emit)
        waiting.clear()
    }

    private inner class Flow(private val notes: Boolean) {
        var open: Open? = null
            private set
        private var previous: Previous? = null

        fun column(page: Int, lines: List<PdfLine>, edges: Edges) {
            var above: PdfLine? = null
            for (line in lines) {
                val centered = isCentered(line, edges)
                val indented = !centered && line.left > edges.left + INDENT * line.size
                if (starts(line, above, edges, indented, centered)) {
                    close()
                    open = Open(line.size, line.left, line.text[0] in BULLETS || NUMBERED.containsMatchIn(line.text))
                }
                val paragraph = open!!
                val offset = append(paragraph.text, line.text)
                if (paragraph.starts.lastOrNull()?.page != page) paragraph.starts += PageStart(page, offset)
                paragraph.lines++
                previous = Previous(line, edges.right, indented, centered)
                above = line
            }
        }

        /** Whether [line] begins a paragraph; [above] is the line over it in the same column. */
        private fun starts(line: PdfLine, above: PdfLine?, edges: Edges, indented: Boolean, centered: Boolean): Boolean {
            val paragraph = open ?: return true
            val last = previous ?: return true
            if (contents && !notes || LEADERS.containsMatchIn(last.line.text)) return true
            if (abs(line.size - paragraph.size) > SAME_SIZE * max(line.size, paragraph.size)) return true
            val large = isLarge(line)
            if (above != null) {
                val gap = line.baseline - above.baseline
                if (gap <= 0) return true
                // A title over several lines has its own, wider spacing.
                if (large) return gap > 1.8f * line.size
                if (gap > PARAGRAPH_GAP * edges.leading) return true
            } else if (large) {
                return true
            }
            if (centered || last.centered) return true
            if (line.text[0] in BULLETS) return true
            if (endsEarly(last, line)) return true
            val sentenceEnded = last.line.text.trimEnd { it in CLOSING }.lastOrNull().let { it != null && it in SENTENCE_END }
            if (sentenceEnded && NUMBERED.containsMatchIn(line.text)) return true
            if (paragraph.item && line.left > paragraph.left + 0.4f * line.size) return false
            if (edges.hanging) {
                if (!indented && last.indented) return true
            } else if (indented && line.left < edges.left + MAX_INDENT * (edges.right - edges.left)) {
                // A block quote is indented all the way; a new paragraph only on its first line.
                val same = above != null && abs(above.left - line.left) < 0.5f * line.size
                if (!same || sentenceEnded) {
                    indents++
                    return true
                }
            }
            // Nothing says whether a full last line on a page ended the paragraph. Where paragraphs
            // are indented, a missing indent does; elsewhere the full stop has to.
            return above == null && sentenceEnded && indents < 3
        }

        /** Whether the next line's first word still fitted on [last]: then the break was meant. */
        private fun endsEarly(last: Previous, next: PdfLine): Boolean {
            val room = last.right - last.line.right
            val text = last.line.text
            if (text.last() in HYPHENS) return false
            val size = last.line.size
            if (PdfPageLines.isCjk(next.text[0]) || PdfPageLines.isCjk(text.last())) return room > 2.2f * size
            val word = next.text.indexOf(' ').let { if (it < 0) next.text.length else it }
            val width = next.width * word / next.text.length
            return room > width + 0.8f * size
        }

        fun close() {
            val paragraph = open ?: return
            open = null
            previous = null
            val lineCount = paragraph.lines
            val leaders = LEADERS.containsMatchIn(paragraph.text)
            // A row of dots across the page would be several lines of dots on a phone.
            val text = if (leaders && lineCount == 1) LEADERS.replace(paragraph.text, " … ").replace(SPACES, " ") else paragraph.text.toString()
            // In a list of chapters only a title larger than the list is a heading.
            val readable = text.any { it.isLetter() } && !leaders && !(contents && TRAILING_NUMBER.containsMatchIn(text))
            val words = if (readable && !contents && lineCount == 1 && !TRAILING_NUMBER.containsMatchIn(text)) HeadingMatcher.match(text) else null
            val large = readable && paragraph.size >= LARGE * measures.bodySize && lineCount <= 4 && text.length <= MAX_HEADING
            val kind = when {
                notes -> BlockKind.NOTE
                large || words != null -> BlockKind.HEADING
                paragraph.size <= SMALL * measures.bodySize -> BlockKind.NOTE
                else -> BlockKind.PARAGRAPH
            }
            val block = PdfBlock(kind, text, paragraph.starts, paragraph.size, words.takeUnless { large })
            if (notes) {
                waiting += block
            } else {
                emit(block)
                release()
            }
        }
    }

    private fun isLarge(line: PdfLine) = line.size >= LARGE * measures.bodySize

    /** Adds the next line of a paragraph; returns where its text begins. */
    private fun append(text: StringBuilder, next: String): Int {
        if (text.isEmpty()) {
            text.append(next)
            return 0
        }
        val last = text[text.length - 1]
        if (last in HYPHENS && text.length > 1 && text[text.length - 2].isLetter()) {
            // "exam-" + "ple"; but "well-" + "known" and "X-" + "Ray" keep the hyphen.
            val keep = last != SOFT_HYPHEN && (!next[0].isLowerCase() || compound(text, next) in measures.hyphenated)
            if (!keep) text.setLength(text.length - 1)
        } else if (!(PdfPageLines.isCjk(last) || PdfPageLines.isCjk(next[0]) || last == '-')) {
            text.append(' ')
        }
        val offset = text.length
        text.append(next)
        return offset
    }

    private fun compound(text: CharSequence, next: String): String {
        val from = text.lastIndexOf(' ') + 1
        return (text.substring(from).trimStart { !it.isLetter() } + next.takeWhile { it.isLetter() }).lowercase()
    }

    private fun isCentered(line: PdfLine, edges: Edges): Boolean {
        val before = line.left - edges.left
        val after = edges.right - line.right
        return before > 2.5f * line.size && after > 2.5f * line.size && abs(before - after) < 1.5f * line.size
    }

    /** How many lines at the bottom of the column are footnotes: smaller print under body text. */
    private fun footnotes(column: PdfColumn): Int {
        val small = column.lines.takeLastWhile { it.size <= SMALL * measures.bodySize }.size
        return if (small == column.lines.size) 0 else small
    }

    private fun edges(column: PdfColumn, page: Int): Edges {
        val lines = column.lines.filter { !isLarge(it) }.ifEmpty { column.lines }
        val size = median(lines.map { it.size })
        val lefts = lines.map { it.left }.sorted()
        // The leftmost edge that more than a stray line shares.
        val enough = max(2, lines.size / 8)
        var left = lefts.firstOrNull { l -> lefts.count { it >= l && it < l + 0.6f * size } >= enough } ?: lefts[0]
        val rights = lines.map { it.right }.sorted()
        var right = rights[(rights.size - 1) * 9 / 10]
        // A page with few or short lines does not show its own edges.
        measures.edges[column.kind to page % 2]?.let { usual ->
            if (abs(left - usual.start) < 4 * size) left = minOf(left, usual.start)
            if (right < usual.endInclusive || abs(right - usual.endInclusive) < 4 * size) right = max(right, usual.endInclusive)
        }
        val gaps = column.lines.zipWithNext { a, b -> b.baseline - a.baseline }.filter { it > 0.8f * size && it < 3 * size }
        return Edges(left, right, hanging(lines, left, right, size), if (gaps.isEmpty()) 1.5f * size else gaps.sorted()[gaps.size / 3])
    }

    /** Lists and references whose lines are indented except the first. */
    private fun hanging(lines: List<PdfLine>, left: Float, right: Float, size: Float): Boolean {
        var flush = 0
        var indented = 0
        var after = 0
        lines.zipWithNext { a, b ->
            val inward = b.left > left + INDENT * size && b.left < left + 5 * size
            if (a.right < right - 3 * size) {
                if (inward) indented++ else flush++
            } else if (inward) {
                after++
            }
        }
        return flush > indented && after >= 3 && after > lines.size / 5
    }

    /** A table of contents: its lines stand alone and are not headings. */
    private fun isContents(columns: List<PdfColumn>): Boolean {
        val lines = columns.flatMap { it.lines }
        val entries = lines.count { LEADERS.containsMatchIn(it.text) || HeadingMatcher.match(it.text) != null }
        return entries >= 4 && entries >= lines.size * 0.4f
    }

    internal companion object {
        /** Text this much larger than the body is a heading; this much smaller, a note. */
        const val LARGE = 1.15f
        const val SMALL = 0.88f
        private const val SAME_SIZE = 0.12f
        private const val PARAGRAPH_GAP = 1.35f
        private const val INDENT = 0.8f
        private const val MAX_INDENT = 0.4f
        private const val MAX_HEADING = 120
        private const val SOFT_HYPHEN = '\u00AD'
        private const val HYPHENS = "-\u2010\u00AD"
        private const val SENTENCE_END = ".!?。！？…:：;；"
        private const val CLOSING = "\"'”’」』）)】》"
        private const val BULLETS = "•●○■□▪◆◇►▶※"
        private val LEADERS = Regex("(?:[.·…⋯]\\s?){4,}|…{2,}")
        private val SPACES = Regex(" {2,}")
        private val TRAILING_NUMBER = Regex("\\s\\d{1,4}$")
        private val NUMBERED = Regex("^(?:\\d{1,3}[.)、．]|[(（]\\d{1,3}[)）]|[一二三四五六七八九十]{1,3}、|[①-⑳])")
    }
}
