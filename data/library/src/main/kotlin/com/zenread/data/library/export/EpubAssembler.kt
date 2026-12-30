package com.zenread.data.library.export

import com.zenread.data.library.txt.EpubParts
import com.zenread.data.library.txt.EpubZipWriter
import java.io.OutputStream

/** A table-of-contents entry; [href] is relative to `OEBPS/text/`, like `00003.xhtml#c2`. */
data class ExportTocEntry(val label: String, val href: String, val level: Int)

/**
 * Writes an EPUB 3 (with an EPUB 2 NCX, for older readers) from documents converted elsewhere
 * (docs/book-export.md §3). Documents and resources are written as they come; the package
 * document and the tables of contents at [finish].
 *
 * Layout: `OEBPS/text/NNNNN.xhtml` (one per section of the source book, numbered from 1 by
 * its spine index), `OEBPS/res/…` (images, styles, fonts), `OEBPS/nav.xhtml`, `OEBPS/toc.ncx`,
 * `OEBPS/content.opf`.
 */
class EpubAssembler(
    out: OutputStream,
    private val title: String,
    private val author: String?,
    private val language: String,
    private val identifier: String,
) {
    private class Doc(val file: String, val linear: Boolean, val svg: Boolean)
    private class Res(val name: String, val type: String, val properties: String?)

    private val zip = EpubZipWriter(out)
    private val docs = ArrayList<Doc>()
    private val resources = ArrayList<Res>()
    private val names = HashSet<String>()

    init {
        zip.writeMimetype()
        zip.entry("META-INF/container.xml", EpubParts.CONTAINER_XML)
    }

    /**
     * Adds the section at spine [index] (0-based). [xhtml] is the serialized `<html>` element;
     * the XML declaration is added here. Sections must come in spine order.
     */
    fun addDocument(index: Int, xhtml: String, linear: Boolean = true) {
        val file = fileOf(index)
        require(names.add("text/$file")) { "Duplicate document $file" }
        zip.begin("OEBPS/text/$file")
        zip.write("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<!DOCTYPE html>\n")
        zip.write(withoutProlog(xhtml))
        zip.end()
        docs += Doc(file, linear, svg = SVG.containsMatchIn(xhtml))
    }

    /** Adds a resource at [name] (relative to `OEBPS/`, like `res/3.jpg`); a name already written is skipped. */
    fun addResource(name: String, type: String, bytes: ByteArray, cover: Boolean = false) {
        if (!names.add(name)) return
        zip.binaryEntry("OEBPS/$name", bytes, stored = type.startsWith("image/") && type != "image/svg+xml" && type != "image/bmp")
        resources += Res(name, type, if (cover) "cover-image" else null)
    }

    /** Adds a file about the book that is not part of its content; [name] starts with `META-INF/`. */
    fun addMetaInf(name: String, content: String) {
        zip.entry(name, content)
    }

    /** Writes the tables of contents and the package document; the stream stays open. */
    fun finish(toc: List<ExportTocEntry>) {
        check(docs.isNotEmpty()) { "No documents were written" }
        val written = docs.mapTo(HashSet()) { it.file }
        val entries = toc.filter { it.label.isNotBlank() && it.href.substringBefore('#') in written }
            .ifEmpty { docs.filter { it.linear }.mapIndexed { i, d -> ExportTocEntry((i + 1).toString(), d.file, 1) } }
            .let(::normalizeLevels)
        zip.entry("OEBPS/nav.xhtml", nav(entries))
        zip.entry("OEBPS/toc.ncx", ncx(entries))
        zip.entry("OEBPS/content.opf", opf())
        zip.finish()
    }

    private fun nav(toc: List<ExportTocEntry>): String {
        val out = StringBuilder()
        out.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<!DOCTYPE html>\n")
            .append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" ")
            .append("xml:lang=\"$language\" lang=\"$language\">\n")
            .append("<head>\n<title>").append(esc(title)).append("</title>\n</head>\n<body>\n")
            .append("<nav epub:type=\"toc\" id=\"toc\">\n<h1>").append(if (language.startsWith("zh")) "目录" else "Contents").append("</h1>\n")
        var depth = 0
        for (entry in toc) {
            if (entry.level > depth) {
                out.append("<ol>\n")
                depth = entry.level
            } else {
                out.append("</li>\n")
                while (depth > entry.level) {
                    out.append("</ol>\n</li>\n")
                    depth--
                }
            }
            out.append("<li><a href=\"text/").append(esc(entry.href)).append("\">").append(esc(entry.label)).append("</a>")
        }
        if (depth > 0) {
            out.append("</li>\n")
            while (depth > 1) {
                out.append("</ol>\n</li>\n")
                depth--
            }
            out.append("</ol>\n")
        }
        out.append("</nav>\n</body>\n</html>\n")
        return out.toString()
    }

    private fun ncx(toc: List<ExportTocEntry>): String {
        val out = StringBuilder()
        out.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            .append("<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\" xml:lang=\"$language\">\n")
            .append("<head>\n<meta name=\"dtb:uid\" content=\"").append(esc(identifier)).append("\"/>\n")
            .append("<meta name=\"dtb:depth\" content=\"").append(toc.maxOfOrNull { it.level } ?: 1).append("\"/>\n")
            .append("<meta name=\"dtb:totalPageCount\" content=\"0\"/>\n")
            .append("<meta name=\"dtb:maxPageNumber\" content=\"0\"/>\n</head>\n")
            .append("<docTitle><text>").append(esc(title)).append("</text></docTitle>\n<navMap>\n")
        var open = 0
        toc.forEachIndexed { i, entry ->
            while (open >= entry.level) {
                out.append("</navPoint>\n")
                open--
            }
            out.append("<navPoint id=\"nav").append(i + 1).append("\" playOrder=\"").append(i + 1).append("\">")
                .append("<navLabel><text>").append(esc(entry.label)).append("</text></navLabel>")
                .append("<content src=\"text/").append(esc(entry.href)).append("\"/>\n")
            open++
        }
        repeat(open) { out.append("</navPoint>\n") }
        out.append("</navMap>\n</ncx>\n")
        return out.toString()
    }

    private fun opf(): String {
        val cover = resources.firstOrNull { it.properties == "cover-image" }
        val out = StringBuilder()
        out.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            .append("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"book-id\" xml:lang=\"$language\">\n")
            .append("<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n")
            .append("<dc:identifier id=\"book-id\">").append(esc(identifier)).append("</dc:identifier>\n")
            .append("<dc:title>").append(esc(title)).append("</dc:title>\n")
        if (!author.isNullOrBlank()) out.append("<dc:creator>").append(esc(author)).append("</dc:creator>\n")
        out.append("<dc:language>").append(language).append("</dc:language>\n")
            .append("<meta property=\"dcterms:modified\">").append(EpubParts.MODIFIED).append("</meta>\n")
        if (cover != null) out.append("<meta name=\"cover\" content=\"").append(resId(resources.indexOf(cover))).append("\"/>\n")
        out.append("</metadata>\n<manifest>\n")
            .append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n")
            .append("<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n")
        docs.forEachIndexed { i, doc ->
            out.append("<item id=\"").append(docId(i)).append("\" href=\"text/").append(doc.file)
                .append("\" media-type=\"application/xhtml+xml\"")
            if (doc.svg) out.append(" properties=\"svg\"")
            out.append("/>\n")
        }
        resources.forEachIndexed { i, res ->
            out.append("<item id=\"").append(resId(i)).append("\" href=\"").append(esc(res.name))
                .append("\" media-type=\"").append(res.type).append("\"")
            res.properties?.let { out.append(" properties=\"").append(it).append("\"") }
            out.append("/>\n")
        }
        out.append("</manifest>\n<spine toc=\"ncx\">\n")
        docs.forEachIndexed { i, doc ->
            out.append("<itemref idref=\"").append(docId(i)).append("\"")
            if (!doc.linear) out.append(" linear=\"no\"")
            out.append("/>\n")
        }
        out.append("</spine>\n</package>\n")
        return out.toString()
    }

    companion object {
        private val SVG = Regex("<(svg:)?svg[\\s>]")

        /** The document of spine [index] (0-based), relative to `OEBPS/text/`. */
        fun fileOf(index: Int): String = (index + 1).toString().padStart(5, '0') + ".xhtml"

        /** [xhtml] without a leading XML declaration or doctype; this writes its own. */
        private fun withoutProlog(xhtml: String): String {
            var s = xhtml.trimStart()
            if (s.startsWith("<?xml")) s = s.substringAfter("?>").trimStart()
            if (s.startsWith("<!DOCTYPE", ignoreCase = true)) s = s.substringAfter('>').trimStart()
            return s
        }

        private fun docId(i: Int) = "d" + (i + 1)
        private fun resId(i: Int) = "r" + (i + 1)
        private fun esc(text: String) = EpubParts.escapeXml(text)

        /** No entry deeper than one level below the one before it, and none above level 1. */
        internal fun normalizeLevels(toc: List<ExportTocEntry>): List<ExportTocEntry> {
            var previous = 0
            return toc.map { entry ->
                val level = entry.level.coerceIn(1, previous + 1)
                previous = level
                if (level == entry.level) entry else entry.copy(level = level)
            }
        }
    }
}
