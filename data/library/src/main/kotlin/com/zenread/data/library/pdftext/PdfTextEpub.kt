package com.zenread.data.library.pdftext

import com.zenread.data.library.export.EpubAssembler
import com.zenread.data.library.export.ExportTocEntry
import com.zenread.data.library.txt.TxtText

/**
 * Writes the blocks of a PDF as an EPUB, one file at a time (docs/pdf-reflow.md §4). Every block is
 * one child of `<body>` with a single text node, which is what [PdfPageMap] counts on.
 */
internal class PdfTextEpub(
    private val epub: EpubAssembler,
    private val pdfHash: String,
    private val pageCount: Int,
    private val title: String,
    private val language: String,
) {
    /** [picture] draws a page as a JPEG, or returns null when nothing shows on it. */
    suspend fun write(blocks: List<PdfBlock>, plan: PdfTextPlan, picture: suspend (page: Int) -> ByteArray?): PdfPageMap {
        epub.addResource("res/style.css", "text/css", STYLE.encodeToByteArray())
        val places = arrayOfNulls<PdfTextPlace>(pageCount)
        val anchors = plan.toc.groupBy { it.block }
        val hrefs = HashMap<Int, String>()
        plan.documents.forEachIndexed { number, document ->
            val file = EpubAssembler.fileOf(number)
            val body = StringBuilder()
            var element = 0
            for (i in document.from until document.until) {
                val block = blocks[i]
                val jpeg = if (block.kind == BlockKind.PICTURE) picture(block.page) else null
                if (block.kind == BlockKind.PICTURE && jpeg == null) {
                    // Its table-of-contents entry, if any, still leads to this file.
                    if (i in anchors) hrefs[i] = file
                    continue
                }
                element++
                for (start in block.starts) {
                    if (places[start.page] == null) places[start.page] = PdfTextPlace(number + 1, element, start.offset)
                }
                val id = if (i in anchors) " id=\"b$i\"" else ""
                if (i in anchors) hrefs[i] = "$file#b$i"
                val page = " data-page=\"${block.page + 1}\""
                if (jpeg != null) {
                    val name = "res/page${block.page + 1}.jpg"
                    epub.addResource(name, "image/jpeg", jpeg)
                    body.append("<div class=\"page\"$id$page><img src=\"../$name\" alt=\"${block.page + 1}\"/></div>\n")
                    continue
                }
                val tag = if (block.kind == BlockKind.HEADING) "h${plan.levels[i] ?: 1}" else "p"
                val note = if (block.kind == BlockKind.NOTE) " class=\"note\"" else ""
                body.append("<$tag$note$id$page>")
                TxtText.appendXmlEscaped(body, block.text)
                body.append("</$tag>\n")
            }
            epub.addDocument(number, html(body))
        }
        val map = PdfPageMap(pdfHash, places.toList())
        epub.addMetaInf(PdfPageMap.ENTRY, map.toJson())
        epub.finish(plan.toc.mapNotNull { entry -> hrefs[entry.block]?.let { ExportTocEntry(entry.label, it, entry.level) } })
        return map
    }

    private fun html(body: CharSequence) =
        "<html xmlns=\"http://www.w3.org/1999/xhtml\" xml:lang=\"$language\" lang=\"$language\">\n<head>\n<title>" +
            TxtText.escapeXml(title) + "</title>\n<link rel=\"stylesheet\" type=\"text/css\" href=\"../res/style.css\"/>\n</head>\n<body>\n" +
            body + "</body>\n</html>\n"

    companion object {
        private const val STYLE = ".note { font-size: 0.85em; }\n.page { text-align: center; }\n.page img { max-width: 100%; }\n"

        /** The language of [blocks], for fonts and line breaks: the app cannot ask the PDF. */
        fun language(blocks: List<PdfBlock>): String {
            var han = 0
            var kana = 0
            var hangul = 0
            var other = 0
            for (block in blocks.asSequence().filter { it.kind == BlockKind.PARAGRAPH }.take(400)) for (c in block.text) when {
                c in '\u3040'..'\u30FF' -> kana++
                c in '\u4E00'..'\u9FFF' -> han++
                c in '\uAC00'..'\uD7AF' -> hangul++
                c.isLetter() -> other++
            }
            // A Chinese or Japanese character says about as much as three letters.
            val cjk = (han + kana + hangul) * 3
            return when {
                cjk <= other -> "en"
                kana * 10 > han + kana -> "ja"
                hangul > han -> "ko"
                else -> "zh"
            }
        }
    }
}
