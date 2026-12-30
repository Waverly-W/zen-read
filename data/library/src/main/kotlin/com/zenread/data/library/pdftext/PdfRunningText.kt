package com.zenread.data.library.pdftext

import kotlin.math.abs

/**
 * Finds what is printed on every page around the text: running headers, footers, page numbers
 * (docs/pdf-reflow.md §3.2). [see] every page first; [clean] then drops those rows.
 */
internal class PdfRunningText {
    private enum class Edge { TOP, BOTTOM }

    private class Mark(val page: Int, val edge: Edge, val y: Float, val size: Float, val signature: String)

    /** A height at which most pages have a header, e.g. one that names the chapter. */
    private class Band(val edge: Edge, val y: Float, val size: Float)

    private val marks = ArrayList<Mark>()
    private var pages = 0
    private var bands: List<Band> = emptyList()
    private var repeated: Map<Pair<Edge, String>, List<Mark>>? = null

    fun see(page: PdfPage, rows: List<PdfRow>) {
        if (rows.isEmpty()) return
        pages++
        marks += edges(page, rows).map { it.second }
    }

    /** The rows of [page] without its running text. */
    fun clean(page: PdfPage, rows: List<PdfRow>): List<PdfRow> {
        val known = repeated ?: learn().also { repeated = it }
        val drop = HashSet<PdfRow>()
        for ((row, mark) in edges(page, rows)) {
            val group = known[mark.edge to mark.signature]
            val repeats = group != null && group.count { abs(it.y - mark.y) < SAME_HEIGHT } >= if (isNumber(mark.signature)) 2 else MIN_REPEATS
            val outermost = when (mark.edge) {
                Edge.TOP -> rows.takeWhile { it !== row }.all { it in drop }
                Edge.BOTTOM -> rows.takeLastWhile { it !== row }.all { it in drop }
            }
            val inBand = outermost && bands.any {
                it.edge == mark.edge && abs(it.y - mark.y) < BAND && abs(it.size - mark.size) < 0.08f * it.size
            }
            if (repeats || inBand) drop += row
        }
        return if (drop.isEmpty()) rows else rows.filterNot { it in drop }
    }

    private fun learn(): Map<Pair<Edge, String>, List<Mark>> {
        val groups = marks.groupBy { it.edge to it.signature }.filterValues { it.size >= 2 }
        bands = Edge.entries.flatMap { edge ->
            val confirmed = groups.filterKeys { it.first == edge }.values.filter { it.size >= MIN_REPEATS }.flatten()
            if (confirmed.map { it.page }.distinct().size < pages * 0.4f) return@flatMap emptyList()
            confirmed.groupBy { Math.round(it.y / BAND) }.values
                .filter { it.size >= maxOf(MIN_REPEATS.toFloat(), pages * 0.15f) }
                .map { near -> Band(edge, median(near.map { it.y }), median(near.map { it.size })) }
        }
        marks.clear()
        return groups
    }

    /** Rows near the top (outermost first), then near the bottom (outermost first). */
    private fun edges(page: PdfPage, rows: List<PdfRow>): List<Pair<PdfRow, Mark>> {
        fun mark(row: PdfRow, edge: Edge) = row to Mark(page.index, edge, row.baseline / page.height, row.size, signature(row.line.text))
        val top = rows.take(EDGE_ROWS).takeWhile { it.baseline < page.height * TOP_ZONE }.map { mark(it, Edge.TOP) }
        val bottom = rows.takeLast(EDGE_ROWS).reversed().takeWhile { it.baseline > page.height * BOTTOM_ZONE }.map { mark(it, Edge.BOTTOM) }
        return top + bottom
    }

    internal companion object {
        const val MIN_REPEATS = 3
        private const val EDGE_ROWS = 3
        private const val TOP_ZONE = 0.14f
        private const val BOTTOM_ZONE = 0.86f
        private const val SAME_HEIGHT = 0.012f
        private const val BAND = 0.004f
        private val DIGITS = Regex("[0-9０-９]+")
        private val ROMAN = Regex("^[ivxlc]{1,7}$")
        private val AROUND_NUMBER = Regex("[-–—·•|/\\[\\](){}.~]|第|页|頁|共|page|of")

        /** The text without what changes from page to page. */
        fun signature(text: String): String {
            val plain = text.filterNot { it.isWhitespace() }.lowercase()
            return if (ROMAN.matches(plain)) "#" else DIGITS.replace(plain, "#")
        }

        fun isNumber(signature: String): Boolean = AROUND_NUMBER.replace(signature, "").let { it == "#" || it == "##" }
    }
}
