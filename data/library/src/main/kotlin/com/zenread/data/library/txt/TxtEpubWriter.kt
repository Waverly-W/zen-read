package com.zenread.data.library.txt

import java.io.OutputStream

/**
 * Writes the EPUB of a text book, one line at a time: start a file with [heading], [part] or
 * [plain], add its lines with [paragraph], and end with [finish]. The bytes depend only on the
 * calls. [TxtEpub] reads the result back, so a change here has to be made there too.
 */
internal class TxtEpubWriter(out: OutputStream, private val title: String, private val language: String) {
    private class TocEntry(val href: String, val title: String, val level: Int)

    private val zip = EpubZipWriter(out)
    private val toc = ArrayList<TocEntry>()
    private val line = StringBuilder()
    private var open = false
    private var parts = 0
    private var chapterTitle = title

    /** XHTML files written so far. */
    var documents = 0
        private set
    val tocEntries get() = toc.size

    init {
        zip.writeMimetype()
        zip.entry("META-INF/container.xml", EpubParts.CONTAINER_XML)
    }

    /** Starts a chapter or volume whose heading reads [text]; the contents show it with single spaces. */
    fun heading(text: String, kind: HeadingKind, level: Int) {
        chapterTitle = TxtText.collapseSpaces(text)
        startDocument(chapterTitle, text, if (kind == HeadingKind.VOLUME) "h1" else "h2")
        toc += TocEntry(href(documents), chapterTitle, level)
    }

    /** Starts the next numbered part; the [only] one is named after the book. */
    fun part(only: Boolean) {
        parts++
        val name = if (only) title else parts.toString()
        startDocument(name, name, "h2")
        toc += TocEntry(href(documents), name, 1)
    }

    /** Starts a file without a heading; it is not in the contents. */
    fun plain() = startDocument(chapterTitle, null, "h2")

    fun paragraph(text: String) {
        line.setLength(0)
        line.append("<p>")
        TxtText.appendXmlEscaped(line, text)
        line.append("</p>\n")
        zip.write(line)
    }

    /** Writes the contents and the package; [note] becomes the entry [TxtEpub.NOTE]. */
    fun finish(identifier: String, author: String?, note: String? = null) {
        closeDocument()
        check(documents > 0) { "No text was written" }
        writeStyle()
        writeNav()
        writeNcx(identifier)
        zip.entry("OEBPS/content.opf", packageDocument(title, author, language, identifier, documents))
        if (note != null) zip.entry(TxtEpub.NOTE, note)
        zip.finish()
    }

    private fun startDocument(docTitle: String, heading: String?, tag: String) {
        closeDocument()
        documents++
        zip.begin("OEBPS/" + href(documents))
        zip.write(documentHead(docTitle, language))
        if (heading != null) zip.write("<$tag>${TxtText.escapeXml(heading)}</$tag>\n")
        open = true
    }

    private fun closeDocument() {
        if (!open) return
        zip.write(DOCUMENT_END)
        zip.end()
        open = false
    }

    private fun writeStyle() {
        zip.entry("OEBPS/style.css", STYLE)
    }

    private fun writeNav() {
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

    private fun writeNcx(identifier: String) {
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

    companion object {
        const val STYLE = "h1, h2 { text-align: center; }\n"
        const val DOCUMENT_END = "</body>\n</html>\n"

        fun href(n: Int) = "text/" + n.toString().padStart(5, '0') + ".xhtml"

        /** Everything of an XHTML file up to its first line. */
        fun documentHead(title: String, language: String): String =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" " +
                "xml:lang=\"$language\" lang=\"$language\">\n" +
                "<head>\n<title>${TxtText.escapeXml(title)}</title>\n" +
                "<link rel=\"stylesheet\" type=\"text/css\" href=\"../style.css\"/>\n</head>\n<body>\n"

        /** `content.opf`. [TxtEpub] compares a book's own with this to tell whether it is ours. */
        fun packageDocument(title: String, author: String?, language: String, identifier: String, documents: Int): String {
            val out = StringBuilder(1024 + documents * 110)
            out.append(
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
                    "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"book-id\" " +
                    "xml:lang=\"$language\">\n" +
                    "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n" +
                    "<dc:identifier id=\"book-id\">$identifier</dc:identifier>\n" +
                    "<dc:title>${TxtText.escapeXml(title)}</dc:title>\n" +
                    (author?.let { "<dc:creator>${TxtText.escapeXml(it)}</dc:creator>\n" } ?: "") +
                    "<dc:language>$language</dc:language>\n" +
                    "<meta property=\"dcterms:modified\">${EpubParts.MODIFIED}</meta>\n" +
                    "</metadata>\n<manifest>\n" +
                    "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n" +
                    "<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n" +
                    "<item id=\"css\" href=\"style.css\" media-type=\"text/css\"/>\n",
            )
            for (n in 1..documents) {
                out.append("<item id=\"").append(id(n)).append("\" href=\"").append(href(n))
                    .append("\" media-type=\"application/xhtml+xml\"/>\n")
            }
            out.append("</manifest>\n<spine toc=\"ncx\">\n")
            for (n in 1..documents) out.append("<itemref idref=\"").append(id(n)).append("\"/>\n")
            out.append("</spine>\n</package>\n")
            return out.toString()
        }

        private fun id(n: Int) = "d" + n.toString().padStart(5, '0')
    }
}
