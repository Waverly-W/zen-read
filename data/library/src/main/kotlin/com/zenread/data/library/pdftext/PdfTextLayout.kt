package com.zenread.data.library.pdftext

import com.zenread.data.library.txt.HeadingKind
import kotlin.math.roundToInt

/** An entry of the PDF's own table of contents; [level] from 1, [page] from 0. */
internal data class PdfOutlineEntry(val label: String, val level: Int, val page: Int)

/**
 * The text of a whole PDF as blocks in reading order (docs/pdf-reflow.md §3).
 *
 * [pages] is read three times, so that only one page's runs are in memory at once: to learn what
 * repeats on every page and the body size, then where the columns usually are, then to join lines.
 */
internal object PdfTextLayout {
    fun blocks(pages: () -> Sequence<PdfPage>): List<PdfBlock> {
        val running = PdfRunningText()
        val sizes = HashMap<Int, Int>()
        val hyphenated = HashSet<String>()
        for (page in pages()) {
            if (page.picture) continue
            val rows = PdfPageLines.rows(page)
            running.see(page, rows)
            for (line in rows.map { it.line }) {
                sizes.merge((line.size * 2).roundToInt(), line.text.length, Int::plus)
                COMPOUND.findAll(line.text).forEach { hyphenated += it.value.lowercase() }
            }
        }
        val bodySize = (sizes.maxByOrNull { it.value }?.key ?: 20) / 2f

        val lefts = HashMap<Pair<ColumnKind, Int>, MutableList<Float>>()
        val rights = HashMap<Pair<ColumnKind, Int>, MutableList<Float>>()
        for (page in pages()) {
            if (page.picture) continue
            for (column in columns(page, running)) {
                if (column.lines.size < MEASURED_LINES) continue
                val key = column.kind to page.index % 2
                lefts.getOrPut(key) { ArrayList() } += column.lines.map { it.left }.sorted()[column.lines.size / 10]
                rights.getOrPut(key) { ArrayList() } += column.lines.map { it.right }.sorted()[column.lines.size * 9 / 10]
            }
        }
        val edges = lefts.mapValues { (key, values) -> median(values)..median(rights.getValue(key)) }

        val blocks = ArrayList<PdfBlock>()
        val paragraphs = PdfParagraphs(PdfTextMeasures(bodySize, edges, hyphenated)) { blocks += it }
        for (page in pages()) {
            if (page.picture) paragraphs.picture(page.index) else paragraphs.page(page, columns(page, running))
        }
        paragraphs.finish()
        return blocks
    }

    private fun columns(page: PdfPage, running: PdfRunningText) =
        PdfPageLines.columns(running.clean(page, PdfPageLines.rows(page)))

    private const val MEASURED_LINES = 8
    private val COMPOUND = Regex("\\p{L}+-\\p{L}+")
}

/** One file of the text version: the blocks [from] until [until]. */
internal data class PdfTextDocument(val from: Int, val until: Int)

/** [block] is where the entry leads. */
internal data class PdfTocTarget(val label: String, val level: Int, val block: Int)

/** Chapters and files of the text version (docs/pdf-reflow.md §3.4). */
internal class PdfTextPlan(
    val documents: List<PdfTextDocument>,
    val toc: List<PdfTocTarget>,
    /** Heading level (1–3) by block. */
    val levels: Map<Int, Int>,
) {
    companion object {
        /** A chapter longer than this is spread over several files, which open faster. */
        const val MAX_DOCUMENT = 20_000

        /** Characters per part when the PDF shows no chapters. */
        const val PART = 10_000
        private const val MAX_LEVEL = 3
        private const val SAME_SIZE = 0.08f

        fun of(blocks: List<PdfBlock>, outline: List<PdfOutlineEntry>, partLabel: (first: Int, last: Int) -> String): PdfTextPlan {
            val levels = levels(blocks)
            val fromOutline = targets(blocks, outline)
            val chapters = when {
                fromOutline.size >= 2 -> fromOutline
                isTableOfContents(blocks, levels) -> levels.entries.sortedBy { it.key }.map { (i, level) -> PdfTocTarget(blocks[i].text, level, i) }
                else -> null
            }
            val top = chapters?.minOf { it.level }
            val starts = chapters?.filter { it.level == top }?.mapTo(HashSet()) { it.block }.orEmpty()
            val limit = if (chapters == null) PART else MAX_DOCUMENT
            val documents = ArrayList<PdfTextDocument>()
            var from = 0
            var length = 0
            for (i in blocks.indices) {
                if (i > from && (i in starts || length >= limit)) {
                    documents += PdfTextDocument(from, i)
                    from = i
                    length = 0
                }
                length += blocks[i].text.length
            }
            if (from < blocks.size) documents += PdfTextDocument(from, blocks.size)
            val toc = chapters ?: documents.map { part ->
                val pages = blocks.subList(part.from, part.until).flatMap { block -> block.starts.map { it.page } }
                PdfTocTarget(partLabel(pages.min(), pages.max()), 1, part.from)
            }
            return PdfTextPlan(documents, toc, levels)
        }

        /** Larger headings are higher; those recognised by their words follow 卷 > 章. */
        private fun levels(blocks: List<PdfBlock>): Map<Int, Int> {
            val headings = blocks.withIndex().filter { it.value.kind == BlockKind.HEADING }
            val groups = ArrayList<MutableList<IndexedValue<PdfBlock>>>()
            for (heading in headings.filter { it.value.words == null }.sortedByDescending { it.value.size }) {
                val group = groups.lastOrNull()
                if (group != null && heading.value.size >= group[0].value.size * (1 - SAME_SIZE)) group += heading else groups += mutableListOf(heading)
            }
            // The title page: larger than anything else, once.
            val titles = if (groups.any { it.size > 1 }) groups.takeWhile { it.size == 1 }.size else 0
            val volumes = headings.any { it.value.words == HeadingKind.VOLUME }
            val out = HashMap<Int, Int>()
            groups.forEachIndexed { rank, group -> group.forEach { out[it.index] = (rank - titles + 1).coerceIn(1, MAX_LEVEL) } }
            for ((i, block) in headings) {
                if (block.words != null) out[i] = if (block.words == HeadingKind.CHAPTER && volumes) 2 else 1
            }
            return out
        }

        /** Some documents (slides, forms) are full of large text that heads nothing. */
        private fun isTableOfContents(blocks: List<PdfBlock>, levels: Map<Int, Int>): Boolean =
            levels.size >= 2 && levels.size <= blocks.count { it.kind != BlockKind.HEADING }

        /** The outline names pages; on the page, the heading with the same words is the place. */
        private fun targets(blocks: List<PdfBlock>, outline: List<PdfOutlineEntry>): List<PdfTocTarget> {
            val byPage = blocks.indices.groupBy { blocks[it].page }
            val out = ArrayList<PdfTocTarget>()
            for (entry in outline) {
                val words = letters(entry.label)
                val here = byPage[entry.page].orEmpty()
                val block = here.firstOrNull { blocks[it].kind == BlockKind.HEADING && matches(letters(blocks[it].text), words) }
                    ?: here.firstOrNull { words.isNotEmpty() && blocks[it].text.length < 200 && matches(letters(blocks[it].text), words) }
                    ?: here.firstOrNull()
                    ?: blocks.indexOfFirst { it.page >= entry.page }
                if (block >= 0) out += PdfTocTarget(entry.label, entry.level, block)
            }
            return out
        }

        private fun matches(text: String, label: String) =
            text.isNotEmpty() && label.isNotEmpty() && (text.startsWith(label) || label.endsWith(text) || label.startsWith(text) && text.length >= 4)

        private fun letters(text: String) = text.filter { it.isLetterOrDigit() }.lowercase()
    }
}
