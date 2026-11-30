package com.zenread.reader.comic

import android.util.Xml
import java.io.ByteArrayInputStream
import org.xmlpull.v1.XmlPullParser

/**
 * ComicRack's ComicInfo.xml (also written by Komga, Kavita, Mihon, ComicTagger), with the
 * same rules as `parseComicInfo` in comic-book.js plus `<Pages><Page …/>` (§4.4).
 */
object ComicInfoParser {
    /** Larger ComicInfo.xml files are not read (same limit as comic-book.js). */
    const val MAX_SIZE: Long = 1024 * 1024

    /**
     * The document's fields, or null when it is not a ComicInfo document, is malformed or
     * declares a DTD. Never throws.
     */
    fun parse(bytes: ByteArray): ComicInfo? {
        // Android's XML parsers ignore the features that disable DTDs, and KXmlParser reads
        // internal-subset entity declarations, so refuse any DTD before parsing (as SafeXml
        // in data:sync does). ComicInfo.xml never needs one.
        if (containsDoctype(bytes)) return null
        return try {
            read(bytes)
        } catch (e: Exception) {
            null
        }
    }

    fun parse(text: String): ComicInfo? = parse(text.toByteArray(Charsets.UTF_8))

    private fun read(bytes: ByteArray): ComicInfo? {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(ByteArrayInputStream(bytes), null)
        val fields = HashMap<String, String>()
        val pages = mutableListOf<ComicInfoPage>()
        var rootClosed = false
        // Depth 2 children of the root: their text (including nested text) is the value.
        var field: String? = null
        val text = StringBuilder()
        var inPages = false
        while (true) {
            when (parser.nextToken()) {
                // Second line of defence for encodings the byte scan cannot see (UTF-16).
                XmlPullParser.DOCDECL -> return null
                XmlPullParser.START_TAG -> {
                    val depth = parser.depth
                    if (depth == 1) {
                        if (parser.name != "ComicInfo") return null
                    } else if (depth == 2) {
                        field = parser.name.lowercase()
                        text.setLength(0)
                        inPages = parser.name == "Pages"
                    } else if (depth == 3 && inPages && parser.name == "Page") {
                        page(parser)?.let { pages += it }
                    }
                }
                // nextToken() reports an undefined entity with null text instead of failing;
                // a browser's DOMParser rejects the document, so do the same.
                XmlPullParser.ENTITY_REF -> text.append(parser.text ?: return null)
                XmlPullParser.TEXT, XmlPullParser.CDSECT,
                XmlPullParser.IGNORABLE_WHITESPACE -> if (field != null) text.append(parser.text.orEmpty())
                XmlPullParser.END_TAG -> if (parser.depth == 2) {
                    val value = text.toString().trim()
                    val key = field
                    if (key != null && value.isNotEmpty() && key !in fields) fields[key] = value
                    field = null
                    inPages = false
                } else if (parser.depth == 1) {
                    rootClosed = true
                }
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        // KXmlParser reaches the end of a truncated document without an error.
        if (!rootClosed) return null
        val series = fields["series"]
        return ComicInfo(
            title = fields["title"],
            series = series,
            number = fields["number"],
            writers = splitList(fields["writer"]),
            pencillers = splitList(fields["penciller"]),
            language = fields["languageiso"],
            publisher = fields["publisher"],
            summary = fields["summary"],
            genres = splitList(fields["genre"]),
            // `YesAndRightToLeft` is the schema's only right-to-left value; plain `Yes`
            // marks a manga that has been flipped to read left to right.
            rightToLeft = fields["manga"] == "YesAndRightToLeft",
            pages = pages,
        )
    }

    private fun page(parser: XmlPullParser): ComicInfoPage? {
        var image: Int? = null
        var type: String? = null
        var doublePage = false
        for (i in 0 until parser.attributeCount) {
            val value = parser.getAttributeValue(i).trim()
            when (parser.getAttributeName(i)) {
                "Image" -> image = value.toIntOrNull()
                "Type" -> type = value.ifEmpty { null }
                "DoublePage" -> doublePage = value.equals("true", ignoreCase = true) || value == "1"
            }
        }
        return image?.takeIf { it >= 0 }?.let { ComicInfoPage(it, type, doublePage) }
    }

    private fun splitList(value: String?): List<String> =
        value?.split(',', ';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    /** True when the document has a `<!DOCTYPE` (ASCII, any case) anywhere. */
    internal fun containsDoctype(bytes: ByteArray): Boolean {
        val needle = "<!doctype"
        outer@ for (i in 0..bytes.size - needle.length) {
            for (j in needle.indices) {
                if (bytes[i + j].toInt().toChar().lowercaseChar() != needle[j]) continue@outer
            }
            return true
        }
        return false
    }
}

/**
 * The title comic-book.js shows: `Series Number - Title`, or whichever of them exist.
 */
val ComicInfo.displayTitle: String?
    get() {
        val seriesLabel = listOfNotNull(series, number).joinToString(" ")
        return when {
            title != null && seriesLabel.isNotEmpty() && title != series -> "$seriesLabel - $title"
            else -> title ?: seriesLabel.ifEmpty { null }
        }
    }

/** Writers, or pencillers when no writer is given (comic-book.js `author`). */
val ComicInfo.authors: List<String> get() = writers.ifEmpty { pencillers }

/** The `FrontCover` page index, if ComicInfo names one. */
val ComicInfo.coverPage: Int?
    get() = pages.firstOrNull { page -> page.type?.split(' ')?.any { it == "FrontCover" } == true }?.image

/** Pages ComicInfo marks `DoublePage="True"` (wide spreads, §6). */
val ComicInfo.doublePages: Set<Int> get() = pages.filter { it.doublePage }.mapTo(HashSet()) { it.image }
