package com.zenread.data.library.txt

/**
 * How the lines of a text are spread over the XHTML files of its EPUB. Together with a CFI it says
 * which line and character that is ([TxtCfiMapper]), whatever the text. Synced with a book whose
 * chapters were redone, so the format of [encode] must stay readable.
 */
internal class TxtLayout(val documents: List<Document>) {
    /** [lines] counts the lines of the text in the file, the one shown as its heading included. */
    data class Document(val start: DocStart, val lines: Int)

    private val firstLines = IntArray(documents.size + 1).also { first ->
        documents.forEachIndexed { i, document -> first[i + 1] = first[i] + document.lines }
    }
    val lineCount get() = firstLines[documents.size]

    /** First line of the file [document] (0-based); [lineCount] for the one after the last. */
    fun firstLine(document: Int) = firstLines[document]

    /** The file (0-based) holding [line]. */
    fun documentOf(line: Int): Int {
        val found = firstLines.binarySearch(line)
        // Every file has at least one line, so the values are distinct.
        return if (found >= 0) found else -found - 2
    }

    /** Headings that are not lines of the text come before the first line. */
    fun extraElements(document: Int) = if (documents[document].start == DocStart.PART) 1 else 0

    fun encode(): String = documents.joinToString(",") { it.start.code + it.lines.toString(36) }

    override fun equals(other: Any?) = other is TxtLayout && other.documents == documents
    override fun hashCode() = documents.hashCode()

    companion object {
        /** Null when [text] is not the result of [encode]. */
        fun decode(text: String): TxtLayout? {
            val documents = text.split(',').map { item ->
                val start = DocStart.entries.firstOrNull { item.startsWith(it.code) } ?: return null
                val lines = item.substring(1).toIntOrNull(36)?.takeIf { it > 0 } ?: return null
                Document(start, lines)
            }
            if (documents.sumOf { it.lines.toLong() } > MAX_LINES) return null
            return TxtLayout(documents)
        }

        private const val MAX_LINES = 100_000_000L
    }
}
