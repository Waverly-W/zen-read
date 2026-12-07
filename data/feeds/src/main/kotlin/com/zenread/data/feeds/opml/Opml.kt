// OPML reading adapted from Capy Reader (https://github.com/jocmp/capyreader, GPL-3.0) at
// 7639ad30: capy/src/main/java/com/jocmp/capy/opml/{OPMLHandler,Outline,Folder}.kt.
// Changes: immutable outline tree; charset from the XML declaration (FeedCharsets); xmlUrl is
// matched case-insensitively; empty folders are dropped; adds a writer that escapes attribute
// values (Readwise 2026-11 shipped an export bug with unescaped "&", docs/feeds.md §9).
package com.zenread.data.feeds.opml

import com.zenread.data.feeds.parser.FeedCharsets
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

data class OpmlDocument(val title: String?, val outlines: List<OpmlOutline>) {
    /** Every feed with the titles of the folders it sits in, outermost first. */
    fun feeds(): List<OpmlFeedEntry> {
        val result = mutableListOf<OpmlFeedEntry>()
        fun walk(outlines: List<OpmlOutline>, path: List<String>) {
            outlines.forEach { outline ->
                when (outline) {
                    is OpmlOutline.Feed -> result += OpmlFeedEntry(outline, path)
                    is OpmlOutline.Folder -> walk(outline.children, path + outline.name)
                }
            }
        }
        walk(outlines, emptyList())
        return result
    }
}

data class OpmlFeedEntry(val feed: OpmlOutline.Feed, val folderPath: List<String>)

sealed interface OpmlOutline {
    /** The `title` attribute as written; OPML 2.0 only requires `text`. */
    val title: String?
    val text: String?

    /** What to show: `title`, else `text`. */
    val name: String get() = title?.takeIf { it.isNotBlank() } ?: text?.takeIf { it.isNotBlank() } ?: ""

    data class Feed(
        override val title: String?,
        override val text: String?,
        val xmlUrl: String,
        val htmlUrl: String? = null,
        val type: String? = "rss",
    ) : OpmlOutline

    data class Folder(
        override val title: String?,
        override val text: String?,
        val children: List<OpmlOutline>,
    ) : OpmlOutline
}

class OpmlParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

object Opml {
    /** @throws OpmlParseException when the file has no `<opml>` root. */
    fun parse(bytes: ByteArray): OpmlDocument {
        val text = FeedCharsets.decode(bytes, null)
        val document = try {
            Jsoup.parse(text.trimStart('\uFEFF', ' ', '\t', '\r', '\n'), "", Parser.xmlParser())
        } catch (e: Exception) {
            throw OpmlParseException("Unreadable OPML", e)
        }
        val root = document.children().firstOrNull { it.tagName().equals("opml", ignoreCase = true) }
            ?: throw OpmlParseException("Not an OPML file")
        val head = root.children().firstOrNull { it.tagName().equals("head", ignoreCase = true) }
        val body = root.children().firstOrNull { it.tagName().equals("body", ignoreCase = true) }
        val title = head?.children()?.firstOrNull { it.tagName().equals("title", ignoreCase = true) }?.text()?.trim()
        return OpmlDocument(
            title = title?.ifEmpty { null },
            outlines = body?.let(::outlines).orEmpty(),
        )
    }

    private fun outlines(parent: Element): List<OpmlOutline> =
        parent.children().filter { it.tagName().equals("outline", ignoreCase = true) }.mapNotNull(::outline)

    private fun outline(element: Element): OpmlOutline? {
        val title = element.attrIgnoreCase("title")
        val text = element.attrIgnoreCase("text")
        val xmlUrl = element.attrIgnoreCase("xmlUrl")?.trim()
        if (!xmlUrl.isNullOrEmpty()) {
            return OpmlOutline.Feed(
                title = title,
                text = text,
                xmlUrl = xmlUrl,
                htmlUrl = element.attrIgnoreCase("htmlUrl")?.trim()?.ifEmpty { null },
                type = element.attrIgnoreCase("type"),
            )
        }
        val children = outlines(element)
        if (children.isEmpty()) return null
        return OpmlOutline.Folder(title = title, text = text, children = children)
    }

    private fun Element.attrIgnoreCase(name: String): String? =
        attributes().firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    /** OPML 2.0, UTF-8, two-space indentation. Folders are written as outlines without `xmlUrl`. */
    fun write(document: OpmlDocument): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<opml version=\"2.0\">\n")
        append("  <head>\n")
        document.title?.let { append("    <title>").append(escapeText(it)).append("</title>\n") }
        append("  </head>\n")
        append("  <body>\n")
        document.outlines.forEach { writeOutline(it, 2) }
        append("  </body>\n")
        append("</opml>\n")
    }

    private fun StringBuilder.writeOutline(outline: OpmlOutline, depth: Int) {
        append("  ".repeat(depth)).append("<outline")
        // Readers differ in which attribute they show, so always write both.
        attribute("text", outline.text?.takeIf { it.isNotBlank() } ?: outline.name)
        attribute("title", outline.title?.takeIf { it.isNotBlank() } ?: outline.name)
        when (outline) {
            is OpmlOutline.Feed -> {
                attribute("type", outline.type?.takeIf { it.isNotBlank() } ?: "rss")
                attribute("xmlUrl", outline.xmlUrl)
                outline.htmlUrl?.let { attribute("htmlUrl", it) }
                append("/>\n")
            }
            is OpmlOutline.Folder -> {
                append(">\n")
                outline.children.forEach { writeOutline(it, depth + 1) }
                append("  ".repeat(depth)).append("</outline>\n")
            }
        }
    }

    private fun StringBuilder.attribute(name: String, value: String) {
        append(' ').append(name).append("=\"").append(escapeAttribute(value)).append('"')
    }

    internal fun escapeText(value: String): String = buildString {
        value.forEach { c ->
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                else -> if (isXmlChar(c)) append(c)
            }
        }
    }

    internal fun escapeAttribute(value: String): String = buildString {
        value.forEach { c ->
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                '\n' -> append("&#10;")
                '\r' -> append("&#13;")
                '\t' -> append("&#9;")
                else -> if (isXmlChar(c)) append(c)
            }
        }
    }

    /** Control characters other than tab/CR/LF are not allowed in XML 1.0 at all. */
    private fun isXmlChar(c: Char): Boolean =
        (c >= ' ' || c == '\t' || c == '\n' || c == '\r') && c != '\uFFFE' && c != '\uFFFF'
}
