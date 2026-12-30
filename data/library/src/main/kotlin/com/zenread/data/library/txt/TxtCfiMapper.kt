package com.zenread.data.library.txt

import java.security.MessageDigest

/**
 * Moves CFIs from one split of a text into files to another. The text is the same, so a position
 * is exact: only the file and the element change, whatever follows them (the character offset) is
 * kept as it is.
 *
 * In our files the body holds one element per line with a line break between them, so element k is
 * step `2k` and the break after it `2k+1`; file n is `/6/2n`.
 */
internal class TxtCfiMapper(private val from: TxtLayout, private val to: TxtLayout) {
    init {
        require(from.lineCount == to.lineCount) { "Layouts of different texts" }
    }

    /** A part of a mapped range: lines [firstLine]..[lastLine] of the text, in one file. */
    data class Piece(val cfi: String, val firstLine: Int, val lastLine: Int)

    /** [cfi] as a point, or null when it is not a position in the old files. */
    fun point(cfi: String): String? {
        val parsed = parse(cfi) ?: return null
        val at = start(parsed.document, parsed.start)
        val document = to.documentOf(at.line)
        return "epubcfi(/6/${2 * (document + 1)}!/4${step(document, at.line)}${at.rest})"
    }

    /**
     * [cfi] in the new files, one piece per file it now touches; empty when it is not a position in
     * the old files. A point stays a point.
     */
    fun range(cfi: String): List<Piece> {
        val parsed = parse(cfi) ?: return emptyList()
        val start = start(parsed.document, parsed.start)
        if (parsed.end == null) return listOf(Piece(point(cfi)!!, start.line, start.line))
        // A range within a heading that is gone selects the line after it.
        val end = end(parsed.document, parsed.end)?.takeIf { it.line >= start.line } ?: Position(start.line, null)
        return (to.documentOf(start.line)..to.documentOf(end.line)).map { document ->
            val first = maxOf(start.line, to.firstLine(document))
            val last = minOf(end.line, to.firstLine(document + 1) - 1)
            val head = if (first == start.line) start.rest!! else LINE_START
            val tail = if (last == end.line) end.rest else null
            val base = "epubcfi(/6/${2 * (document + 1)}!/4"
            val text = when {
                // The end of a line is the break after it: its length is not known here.
                tail == null -> "$base,${step(document, first)}$head,${step(document, last, after = true)}:0)"
                first == last -> "$base${step(document, first)},$head,$tail)"
                else -> "$base,${step(document, first)}$head,${step(document, last)}$tail)"
            }
            Piece(text, first, last)
        }
    }

    private class Path(val child: Int, val rest: String)
    private class Parsed(val document: Int, val start: Path, val end: Path?)

    /** [rest] is what follows the element in the CFI; null for the end of the line. */
    private class Position(val line: Int, val rest: String?)

    private fun step(document: Int, line: Int, after: Boolean = false): String {
        val element = line - to.firstLine(document) + to.extraElements(document) + 1
        return "/${2 * element + if (after) 1 else 0}"
    }

    /** Where text begins at [path]: between two lines, or in a heading that is gone, the next line. */
    private fun start(document: Int, path: Path): Position {
        val line = lineAt(document, path.child / 2)
        val inText = path.child % 2 == 0 && line >= from.firstLine(document) && line < from.firstLine(document + 1)
        if (inText) return Position(line, path.rest.ifEmpty { LINE_START })
        val next = if (path.child % 2 == 0) line else line + 1
        return Position(next.coerceIn(from.firstLine(document), from.lineCount - 1), LINE_START)
    }

    /** Where text ends at [path]; null when that is before the file's first line. */
    private fun end(document: Int, path: Path): Position? {
        val line = lineAt(document, path.child / 2)
        val last = from.firstLine(document + 1) - 1
        return when {
            line < from.firstLine(document) -> null
            line > last -> Position(last, null)
            path.child % 2 != 0 -> Position(line, null)
            else -> Position(line, path.rest.ifEmpty { null })
        }
    }

    /** The line of the 1-based [element]; one before the first line for an added heading. */
    private fun lineAt(document: Int, element: Int) =
        from.firstLine(document) + element - 1 - from.extraElements(document)

    private fun parse(cfi: String): Parsed? {
        if (!cfi.startsWith(PREFIX) || !cfi.endsWith(")")) return null
        val parts = cfi.substring(PREFIX.length, cfi.length - 1).replace(ASSERTION, "").split(',')
        val start = when (parts.size) {
            1 -> parts[0]
            3 -> parts[0] + parts[1]
            else -> return null
        }
        val match = PATH.matchEntire(start) ?: return null
        val document = (match.groupValues[1].toIntOrNull() ?: return null) / 2 - 1
        if (document !in from.documents.indices) return null
        val startPath = path(match)
        if (parts.size == 1) return Parsed(document, startPath, null)
        val end = PATH.matchEntire(parts[0] + parts[2]) ?: return null
        if (end.groupValues[1] != match.groupValues[1]) return null
        return Parsed(document, startPath, path(end))
    }

    /** A CFI that stops at the file or its body is the start of the file. */
    private fun path(match: MatchResult) =
        Path(match.groupValues[2].toIntOrNull()?.coerceAtMost(MAX_STEP) ?: 1, match.groupValues[3])

    companion object {
        private const val PREFIX = "epubcfi("
        private const val LINE_START = "/1:0"
        private const val MAX_STEP = 1_000_000_000
        private val ASSERTION = Regex("\\[(?:[^\\]^]|\\^.)*]")
        private val PATH = Regex("/6/(\\d+)!?(?:/4(?:/(\\d+)((?:[/:~@].*)?)|(?::\\d+)?)?)?")

        /** The id of piece [index] of an annotation: the same on every device. */
        fun pieceUuid(uuid: String, index: Int): String {
            if (index == 0) return uuid
            return EpubParts.uuidFrom(MessageDigest.getInstance("SHA-256").digest("$uuid/$index".toByteArray()))
        }

        /**
         * The text of each piece. Selected text has its lines on lines of their own; when it does
         * not add up, every piece keeps the whole text rather than lose some.
         */
        fun pieceTexts(text: String, pieces: List<Piece>): List<String> {
            if (pieces.size <= 1) return pieces.map { text }
            val lines = text.split('\n').filter { it.isNotBlank() }
            val first = pieces.first().firstLine
            if (lines.size != pieces.last().lastLine - first + 1) return pieces.map { text }
            return pieces.map { lines.subList(it.firstLine - first, it.lastLine - first + 1).joinToString("\n") }
        }
    }
}
