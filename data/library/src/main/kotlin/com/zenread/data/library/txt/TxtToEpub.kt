// Behaviour modelled on upstream lib/service/convert_to_epub/txt/convert_from_txt.dart
// and lib/service/convert_to_epub/create_epub.dart (sobranie2406/modureader 83e39a79),
// rewritten for streaming and byte-for-byte reproducible output.
package com.zenread.data.library.txt

import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream

/** What a conversion produced; mostly for logging and tests. */
internal data class TxtConversion(
    val title: String,
    val author: String?,
    val language: String,
    val charset: String,
    /** XHTML files in the spine. */
    val documents: Int,
    /** Entries in the table of contents. */
    val tocEntries: Int,
    /** Whether chapter headings were recognised (otherwise fixed-size parts). */
    val headingsFound: Boolean,
)

/**
 * Converts a plain-text book into an EPUB 3 (with an NCX for older readers),
 * because foliate-js cannot open TXT. The output is a pure function of the
 * input bytes and the file name: a book's id is the SHA-256 of its stored file,
 * so importing the same TXT twice must give the same EPUB.
 *
 * The source is read three times instead of being held in memory: once to hash
 * it and detect the encoding, once to find headings, once to write the EPUB.
 */
internal object TxtToEpub {
    /** Fallback parts when the text has no headings. */
    const val PART_CHARS = 10_000

    /** Longest XHTML file; longer chapters continue in files without a heading. */
    const val MAX_DOCUMENT_CHARS = 20_000

    /** More heading candidates than this is noise, not a table of contents. */
    const val MAX_CANDIDATES = 50_000

    fun isTxt(fileName: String): Boolean =
        fileName.substringAfterLast('.', missingDelimiterValue = "").equals("txt", ignoreCase = true)

    /**
     * @param open opens the TXT from the start; called three times.
     * @throws IllegalArgumentException if the file holds no text.
     */
    fun convert(fileName: String, open: () -> InputStream, out: OutputStream): TxtConversion {
        val scan = open().use { TxtEncodingDetector.scan(it) }
        val encoding = scan.encoding
        val (title, author) = titleAndAuthor(fileName)
        val identifier = "urn:uuid:" + uuidFrom(scan.sha256)

        val stats = TextStats()
        open().use { stats.collect(it, encoding) }
        require(stats.totalChars > 0) { "The file contains no text" }
        val headings = stats.plan()
        val language = if (stats.cjkChars > stats.otherLetters) "zh" else "en"

        val book = TxtEpubWriter(out, title, language)
        val cutter = DocumentCutter(headings, stats.totalChars)
        open().use { input ->
            forEachLine(input, encoding) { index, text, _ ->
                val start = cutter.cut(index, text.length)
                when (start) {
                    DocStart.VOLUME, DocStart.CHAPTER -> cutter.heading.let { book.heading(it.title, it.kind, it.level) }
                    DocStart.PART -> book.part(cutter.single)
                    DocStart.PLAIN -> book.plain()
                    null -> Unit
                }
                if (start != DocStart.VOLUME && start != DocStart.CHAPTER) book.paragraph(text)
            }
        }
        book.finish(identifier, author)

        return TxtConversion(
            title = title,
            author = author,
            language = language,
            charset = encoding.charset.name(),
            documents = book.documents,
            tocEntries = book.tocEntries,
            headingsFound = headings.isNotEmpty(),
        )
    }

    /** `《书名》作者：某某.txt` is a common naming scheme for web novels. */
    fun titleAndAuthor(fileName: String): Pair<String, String?> {
        val base = fileName.substringAfterLast('/').let { if (isTxt(it)) it.substringBeforeLast('.') else it }
        val title = Regex("《([^》]+)》").find(base)?.groupValues?.get(1)
        val author = Regex("作者\\s*[:：]\\s*(.+)$").find(base)?.groupValues?.get(1)
        val cleanTitle = TxtText.collapseSpaces(TxtText.clean(title ?: base)).ifEmpty { base.ifEmpty { "Untitled" } }
        val cleanAuthor = author?.let { TxtText.collapseSpaces(TxtText.clean(it)) }?.takeIf { it.isNotEmpty() }
        return cleanTitle to cleanAuthor
    }

    /** A name-based (version 5 layout) UUID taken from the file's SHA-256. */
    fun uuidFrom(sha256: ByteArray): String = EpubParts.uuidFrom(sha256)

    /** Calls [action] for every non-blank cleaned line with its index among them. */
    inline fun forEachLine(
        input: InputStream,
        encoding: TxtEncoding,
        action: (index: Int, text: String, continued: Boolean) -> Unit,
    ) {
        var skip = encoding.bomLength.toLong()
        while (skip > 0) {
            val skipped = input.skip(skip)
            if (skipped <= 0) {
                if (input.read() < 0) return
                skip--
            } else {
                skip -= skipped
            }
        }
        val lines = TxtLineReader(InputStreamReader(input, encoding.charset))
        var index = 0
        while (true) {
            val raw = lines.next() ?: break
            val text = TxtText.clean(raw)
            if (text.isNotEmpty()) action(index++, text, lines.continued)
        }
    }

    private class TextStats {
        private val collector = CandidateCollector(HeadingMatcher::match)
        val totalChars get() = collector.totalChars
        var cjkChars = 0L
        var otherLetters = 0L

        fun collect(input: InputStream, encoding: TxtEncoding) = forEachLine(input, encoding) { index, text, continued ->
            collector.add(index, text, continued)
            countScripts(text)
        }

        fun plan() = collector.plan()

        private fun countScripts(text: String) {
            for (c in text) {
                when {
                    c in '\u3400'..'\u9FFF' || c in '\uF900'..'\uFAFF' || c in '\u3040'..'\u30FF' ||
                        c in '\uAC00'..'\uD7AF' -> cjkChars++
                    c.isLetter() -> otherLetters++
                }
            }
        }
    }
}
