// RSS 2.0 / 0.9x handler, ported from Capy Reader (https://github.com/jocmp/capyreader, GPL-3.0)
// at 7639ad30: rssparser/src/main/kotlin/com/jocmp/rssparser/internal/rss/{RssFeedHandler,RssKeyword}.kt.
// Changes: fills RawFeed/RawItem; drops iTunes fields Zen Read has no use for (owner, keywords,
// season, episode, explicit); keeps every <enclosure> and media:content with its length and
// duration; descends into media:group; reads atom:link rel=self; description markup that is
// not escaped (child elements) is kept as HTML instead of flattened to text.
package com.zenread.data.feeds.parser

import org.jsoup.nodes.Element

internal class RssFeedHandler(private val rss: Element) {
    fun build(): RawFeed {
        val feed = RawFeed()
        // Some feeds put <item> next to <channel> instead of inside it.
        val channel = rss.children().firstOrNull { it.tagName() == "channel" }
        channel?.children()?.forEach { channelChild(feed, it) }
        rss.children().filter { it.tagName() == "item" }.forEach { feed.items += item(it) }
        return feed
    }

    private fun channelChild(feed: RawFeed, node: Element) {
        when (node.tagName()) {
            "title" -> feed.title = node.text()
            "link" -> if (feed.siteUrl.isNullOrBlank()) feed.siteUrl = node.text()
            "atom:link", "atom10:link" -> {
                if (node.attr("rel") == "self") feed.selfUrl = node.attr("href")
                else if (feed.siteUrl.isNullOrBlank() && node.attr("rel").let { it.isEmpty() || it == "alternate" }) {
                    feed.siteUrl = node.attr("href")
                }
            }
            "description" -> feed.description = node.text()
            "image" -> node.children().firstOrNull { it.tagName() == "url" }?.let { feed.imageUrl = it.text() }
            "itunes:image" -> feed.itunesImageUrl = node.attr("href").ifBlank { node.text() }
            "itunes:author" -> feed.author = node.text()
            "itunes:summary" -> if (feed.description.isNullOrBlank()) feed.description = node.wholeText().trim()
            "item" -> feed.items += item(node)
        }
    }

    private fun item(item: Element): RawItem {
        val raw = RawItem()
        item.children().forEach { node -> itemChild(raw, node) }
        return raw
    }

    private fun itemChild(raw: RawItem, node: Element) {
        when (node.tagName()) {
            "title" -> raw.title = node.wholeText().trim()
            "link" -> if (raw.link.isNullOrBlank()) raw.link = node.text()
            "atom:link" -> if (raw.link.isNullOrBlank() && node.attr("rel").let { it.isEmpty() || it == "alternate" }) {
                raw.link = node.attr("href")
            }
            "guid" -> raw.guid = node.text()
            "author", "dc:creator" -> if (raw.author.isNullOrBlank()) raw.author = node.text()
            "itunes:author" -> if (raw.author.isNullOrBlank()) raw.author = node.text()
            "category", "dc:subject" -> raw.addCategory(node.text())
            "pubDate", "dc:date", "time", "a10:updated", "atom:updated" -> if (raw.published.isNullOrBlank()) raw.published = node.text()
            "content:encoded" -> raw.content = node.htmlOrText()
            "description" -> raw.description = node.htmlOrText()
            "itunes:summary" -> raw.itunesSummary = node.wholeText().trim()
            "itunes:image" -> raw.itunesImageUrl = node.attr("href").ifBlank { node.text() }
            "itunes:duration" -> raw.itunesDuration = node.text()
            "media:thumbnail" -> raw.offerThumbnail(node.attr("url"))
            "media:content" -> mediaContent(raw, node)
            "media:group" -> node.children().forEach { itemChild(raw, it) }
            "media:description" -> raw.mediaDescription = node.wholeText().trim()
            "News:Image", "image", "thumb" -> raw.offerImage(node.text())
            "enclosure" -> {
                val url = node.attr("url").ifBlank { node.text() }
                val type = node.attr("type")
                if (type.startsWith("image") || (type.isBlank() && looksLikeImage(url))) raw.offerImage(url)
                raw.addEnclosure(url = url, type = type, length = node.attr("length"))
            }
        }
    }

    private fun mediaContent(raw: RawItem, node: Element) {
        val url = node.attr("url")
        val type = node.attr("type")
        val medium = node.attr("medium")
        if (medium == "image" || type.startsWith("image") || (medium.isBlank() && type.isBlank() && looksLikeImage(url))) {
            raw.offerImage(url)
        }
        node.children().firstOrNull { it.tagName() == "media:thumbnail" }?.let { raw.offerThumbnail(it.attr("url")) }
        raw.addEnclosure(url = url, type = type.ifBlank { medium.takeIf { it.isNotBlank() }?.let { "$it/*" } }, length = node.attr("fileSize"), duration = node.attr("duration").ifBlank { null })
    }
}

/** Markup that arrived escaped or as CDATA is the element's text; raw child elements are HTML. */
internal fun Element.htmlOrText(): String =
    if (children().isEmpty()) wholeText().trim() else html().trim()

private val IMAGE_EXTENSION = Regex("""\.(jpe?g|png|gif|webp|avif)(\?.*)?$""", RegexOption.IGNORE_CASE)

internal fun looksLikeImage(url: String): Boolean = IMAGE_EXTENSION.containsMatchIn(url)
