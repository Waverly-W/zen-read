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

    private const val MODIFIED = "2000-01-01T00:00:00Z"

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
        val headings = if (stats.overflow) emptyList() else ChapterPlanner.plan(stats.candidates, stats.totalChars)
        val language = if (stats.cjkChars > stats.otherLetters) "zh" else "en"

        val book = BookWriter(EpubZipWriter(out), title, language)
        book.zip.writeMimetype()
        book.zip.entry("META-INF/container.xml", CONTAINER)
        open().use { book.writeDocuments(it, encoding, headings, stats.totalChars) }
        book.writeStyle()
        book.writeNav()
        book.writeNcx(identifier)
        book.writeOpf(identifier, author)
        book.zip.finish()

        return TxtConversion(
            title = title,
            author = author,
            language = language,
            charset = encoding.charset.name(),
            documents = book.documents,
            tocEntries = book.toc.size,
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
    fun uuidFrom(sha256: ByteArray): String {
        val b = sha256.copyOf(16)
        b[6] = ((b[6].toInt() and 0x0F) or 0x50).toByte()
        b[8] = ((b[8].toInt() and 0x3F) or 0x80).toByte()
        val hex = b.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20)}"
    }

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
        val candidates = ArrayList<HeadingCandidate>()
        var overflow = false
        var totalChars = 0L
        var cjkChars = 0L
        var otherLetters = 0L

        fun collect(input: InputStream, encoding: TxtEncoding) {
            var current: HeadingCandidate? = null
            var body = 0L
            forEachLine(input, encoding) { index, text, continued ->
                totalChars += text.length
                countScripts(text)
                val kind = if (continued || overflow) null else HeadingMatcher.match(text)
                if (kind == null) {
                    body += text.length
                } else if (candidates.size >= MAX_CANDIDATES) {
                    overflow = true
                    candidates.clear()
                    current = null
                } else {
                    current?.bodyChars = body
                    body = 0
                    current = HeadingCandidate(index, kind, text).also { candidates += it }
                }
            }
            current?.bodyChars = body
        }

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

    private class TocEntry(val href: String, val title: String, val level: Int)

    private class BookWriter(val zip: EpubZipWriter, val title: String, val language: String) {
        val toc = ArrayList<TocEntry>()
        var documents = 0
            private set
        private val line = StringBuilder()
        private var open = false
        private var chars = 0L

        fun writeDocuments(input: InputStream, encoding: TxtEncoding, headings: List<Heading>, totalChars: Long) {
            val fallback = headings.isEmpty()
            // A short text without headings stays a single part named after the book.
            val single = fallback && totalChars <= PART_CHARS + PART_CHARS / 2
            var part = 0
            var next = 0
            var chapterTitle = title

            fun startPart() {
                part++
                val name = if (single) title else part.toString()
                startDocument(name, name, "h2")
                toc += TocEntry(href(documents), name, 1)
            }

            forEachLine(input, encoding) { index, text, _ ->
                if (next < headings.size && headings[next].line == index) {
                    val heading = headings[next++]
                    chapterTitle = heading.title
                    startDocument(heading.title, heading.title, if (heading.kind == HeadingKind.VOLUME) "h1" else "h2")
                    toc += TocEntry(href(documents), heading.title, heading.level)
                    return@forEachLine
                }
                when {
                    fallback && (!open || !single && chars >= PART_CHARS) -> startPart()
                    // Text before the first heading: untitled, not in the TOC.
                    !open -> startDocument(title, null, "h2")
                    chars >= MAX_DOCUMENT_CHARS -> startDocument(chapterTitle, null, "h2")
                }
                line.setLength(0)
                line.append("<p>")
                TxtText.appendXmlEscaped(line, text)
                line.append("</p>\n")
                zip.write(line)
                chars += text.length
            }
            closeDocument()
            check(documents > 0) { "No text was written" }
        }

        private fun startDocument(docTitle: String, heading: String?, tag: String) {
            closeDocument()
            documents++
            zip.begin("OEBPS/" + href(documents))
            zip.write(
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                    "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" " +
                    "xml:lang=\"$language\" lang=\"$language\">\n" +
                    "<head>\n<title>${TxtText.escapeXml(docTitle)}</title>\n" +
                    "<link rel=\"stylesheet\" type=\"text/css\" href=\"../style.css\"/>\n</head>\n<body>\n",
            )
            if (heading != null) zip.write("<$tag>${TxtText.escapeXml(heading)}</$tag>\n")
            open = true
            chars = 0
        }

        private fun closeDocument() {
            if (!open) return
            zip.write("</body>\n</html>\n")
            zip.end()
            open = false
        }

        fun writeStyle() {
            zip.entry("OEBPS/style.css", "h1, h2 { text-align: center; }\n")
        }

        fun writeNav() {
            val heading = if (language == "zh") "目录" else "Contents"
            val out = StringBuilder()
            out.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
                .append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" ")
                .append("xml:lang=\"$language\" lang=\"$language\">\n")
                .append("<head>\n<title>").append(TxtText.escapeXml(title)).append("</title>\n</head>\n<body>\n")
                .append("<nav epub:type=\"toc\" id=\"toc\">\n<h1>").append(heading).append("</h1>\n<ol>\n")
            var inChildren = false
            toc.forEachIndexed { i, entry ->
                val link = "<a href=\"${entry.href}\">${TxtText.escapeXml(entry.title)}</a>"
                if (entry.level == 2) {
                    if (!inChildren) out.append("\n<ol>\n")
                    inChildren = true
                    out.append("<li>").append(link).append("</li>\n")
                } else {
                    if (i > 0) out.append(if (inChildren) "</ol>\n</li>\n" else "</li>\n")
                    inChildren = false
                    out.append("<li>").append(link)
                }
            }
            if (toc.isNotEmpty()) out.append(if (inChildren) "</ol>\n</li>\n" else "</li>\n")
            out.append("</ol>\n</nav>\n</body>\n</html>\n")
            zip.entry("OEBPS/nav.xhtml", out.toString())
        }

        fun writeNcx(identifier: String) {
            val depth = if (toc.any { it.level == 2 }) 2 else 1
            val out = StringBuilder()
            out.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
                .append("<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\" xml:lang=\"$language\">\n")
                .append("<head>\n<meta name=\"dtb:uid\" content=\"$identifier\"/>\n")
                .append("<meta name=\"dtb:depth\" content=\"$depth\"/>\n")
                .append("<meta name=\"dtb:totalPageCount\" content=\"0\"/>\n")
                .append("<meta name=\"dtb:maxPageNumber\" content=\"0\"/>\n</head>\n")
                .append("<docTitle><text>").append(TxtText.escapeXml(title)).append("</text></docTitle>\n<navMap>\n")
            // Level-2 points are closed at once; a level-1 point stays open for its
            // children until the next level-1 point or the end.
            toc.forEachIndexed { i, entry ->
                if (entry.level == 1 && i > 0) out.append("</navPoint>\n")
                out.append("<navPoint id=\"nav").append(i + 1).append("\" playOrder=\"").append(i + 1).append("\">")
                    .append("<navLabel><text>").append(TxtText.escapeXml(entry.title)).append("</text></navLabel>")
                    .append("<content src=\"").append(entry.href).append("\"/>")
                out.append(if (entry.level == 2) "</navPoint>\n" else "\n")
            }
            if (toc.isNotEmpty()) out.append("</navPoint>\n")
            out.append("</navMap>\n</ncx>\n")
            zip.entry("OEBPS/toc.ncx", out.toString())
        }

        fun writeOpf(identifier: String, author: String?) {
            zip.begin("OEBPS/content.opf")
            zip.write(
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                    "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"book-id\" " +
                    "xml:lang=\"$language\">\n" +
                    "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n" +
                    "<dc:identifier id=\"book-id\">$identifier</dc:identifier>\n" +
                    "<dc:title>${TxtText.escapeXml(title)}</dc:title>\n" +
                    (author?.let { "<dc:creator>${TxtText.escapeXml(it)}</dc:creator>\n" } ?: "") +
                    "<dc:language>$language</dc:language>\n" +
                    "<meta property=\"dcterms:modified\">$MODIFIED</meta>\n" +
                    "</metadata>\n<manifest>\n" +
                    "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n" +
                    "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n" +
                    "<item id=\"css\" href=\"style.css\" media-type=\"text/css\"/>\n",
            )
            val item = StringBuilder()
            for (n in 1..documents) {
                item.setLength(0)
                item.append("<item id=\"").append(id(n)).append("\" href=\"").append(href(n))
                    .append("\" media-type=\"application/xhtml+xml\"/>\n")
                zip.write(item)
            }
            zip.write("</manifest>\n<spine toc=\"ncx\">\n")
            for (n in 1..documents) {
                item.setLength(0)
                item.append("<itemref idref=\"").append(id(n)).append("\"/>\n")
                zip.write(item)
            }
            zip.write("</spine>\n</package>\n")
            zip.end()
        }

        private fun id(n: Int) = "d" + n.toString().padStart(5, '0')

        private fun href(n: Int) = "text/" + n.toString().padStart(5, '0') + ".xhtml"
    }

    private const val CONTAINER = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
        "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">\n" +
        "<rootfiles>\n" +
        "<rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/>\n" +
        "</rootfiles>\n</container>\n"
}
