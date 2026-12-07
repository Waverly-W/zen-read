// Atom handler, ported from Capy Reader (https://github.com/jocmp/capyreader, GPL-3.0) at
// 7639ad30: rssparser/src/main/kotlin/com/jocmp/rssparser/internal/atom/{AtomFeedHandler,AtomKeyword}.kt.
// Changes: fills RawFeed/RawItem; prefers rel=alternate links over unlabelled ones instead of
// taking the last; rel=self becomes selfUrl and rel=enclosure an enclosure; reads <logo> and
// the feed-level <author> as fallbacks; tolerates a prefixed root (<atom:feed>).
package com.zenread.data.feeds.parser

import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

internal class AtomFeedHandler(private val atom: Element) {
    private val prefix = atom.tagName().substringBefore(':', "").let { if (it.isEmpty()) "" else "$it:" }

    private fun Element.isAtom(name: String) = tagName() == prefix + name

    fun build(): RawFeed {
        val feed = RawFeed()
        var alternate: String? = null
        var unlabelled: String? = null
        atom.children().forEach { node ->
            when {
                node.isAtom("title") -> feed.title = titleText(node)
                node.isAtom("subtitle") -> feed.description = node.text().trim()
                node.isAtom("icon") -> if (feed.imageUrl.isNullOrBlank()) feed.imageUrl = node.text()
                node.isAtom("logo") -> if (feed.imageUrl.isNullOrBlank()) feed.imageUrl = node.text()
                node.isAtom("author") -> feed.author = node.children().firstOrNull { it.isAtom("name") }?.text()?.trim()
                node.isAtom("link") -> when (node.attr("rel")) {
                    "alternate" -> if (alternate == null) alternate = node.attr("href")
                    "" -> if (unlabelled == null) unlabelled = node.attr("href")
                    "self" -> feed.selfUrl = node.attr("href")
                }
                node.isAtom("entry") -> feed.items += entry(node, feed.author)
            }
        }
        feed.siteUrl = alternate ?: unlabelled
        return feed
    }

    private fun entry(entry: Element, feedAuthor: String?): RawItem {
        val raw = RawItem()
        var alternate: String? = null
        var unlabelled: String? = null
        entry.children().forEach { node ->
            when {
                node.isAtom("link") -> when (node.attr("rel")) {
                    "alternate" -> if (alternate == null) alternate = node.attr("href")
                    "" -> if (unlabelled == null) unlabelled = node.attr("href")
                    "enclosure" -> {
                        raw.addEnclosure(url = node.attr("href"), type = node.attr("type"), length = node.attr("length"))
                        if (node.attr("type").startsWith("image")) raw.offerImage(node.attr("href"))
                    }
                }
                node.isAtom("id") -> raw.guid = node.text()
                node.isAtom("title") -> raw.title = titleText(node)
                node.isAtom("published") || node.isAtom("issued") -> raw.published = node.text()
                node.isAtom("updated") || node.isAtom("modified") -> raw.updated = node.text()
                node.isAtom("author") -> if (raw.author.isNullOrBlank()) {
                    raw.author = node.children().firstOrNull { it.isAtom("name") }?.text()?.trim()
                }
                node.isAtom("content") -> raw.content = content(node)
                node.isAtom("summary") -> raw.description = content(node)
                node.isAtom("category") -> raw.addCategory(node.attr("label").ifBlank { node.attr("term") })
                node.tagName() == "media:group" -> mediaGroup(raw, node)
                node.tagName() == "media:thumbnail" -> raw.offerThumbnail(node.attr("url"))
                node.tagName() == "media:content" && (node.attr("medium") == "image" || node.attr("type").startsWith("image")) ->
                    raw.offerImage(node.attr("url"))
            }
        }
        raw.link = alternate ?: unlabelled
        if (raw.author.isNullOrBlank()) raw.author = feedAuthor
        return raw
    }

    private fun mediaGroup(raw: RawItem, group: Element) {
        group.children().forEach { node ->
            when (node.tagName()) {
                "media:thumbnail" -> raw.offerThumbnail(node.attr("url"))
                "media:description" -> raw.mediaDescription = node.wholeText().trim()
                "media:content" -> if (node.attr("medium") == "image" || node.attr("type").startsWith("image")) {
                    raw.offerImage(node.attr("url"))
                }
            }
        }
    }

    private fun content(node: Element): String = when (node.attr("type")) {
        // Inline XHTML: the content is the markup inside the wrapping <div>.
        "xhtml" -> (node.children().singleOrNull()?.takeIf { it.tagName().endsWith("div") } ?: node).html().trim()
        "html", "text/html" -> node.wholeText().trim()
        // No type means text per RFC 4287, but feeds that omit it usually mean HTML.
        "" -> when {
            node.children().isNotEmpty() -> node.html().trim()
            HTML_TAG.containsMatchIn(node.wholeText()) -> node.wholeText().trim()
            else -> escapeAsHtml(node.wholeText().trim())
        }
        "text", "text/plain" -> escapeAsHtml(node.wholeText().trim())
        else -> node.wholeText().trim()
    }

    private fun titleText(node: Element): String {
        val text = node.wholeText().trim()
        return if (node.attr("type") == "html") Parser.unescapeEntities(text, false) else text
    }
}

private val HTML_TAG = Regex("</?[a-zA-Z][a-zA-Z0-9]*(\\s[^>]*)?/?>")

/** Plain text as a minimal HTML fragment: escaped, blank lines become paragraphs. */
internal fun escapeAsHtml(text: String): String {
    if (text.isBlank()) return ""
    val escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    return escaped.split(Regex("\\n\\s*\\n")).joinToString("") { "<p>" + it.trim().replace("\n", "<br>") + "</p>" }
}
