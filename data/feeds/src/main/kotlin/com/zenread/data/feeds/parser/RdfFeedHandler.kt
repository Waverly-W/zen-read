// RSS 1.0 (RDF) handler, ported from Capy Reader (https://github.com/jocmp/capyreader, GPL-3.0)
// at 7639ad30: rssparser/src/main/kotlin/com/jocmp/rssparser/internal/rdf/{RdfFeedHandler,RdfKeyword}.kt.
// Changes: fills RawFeed/RawItem; reads content:encoded and dc:subject; uses rdf:about as the
// item guid only when there is no link (it is usually the link anyway).
package com.zenread.data.feeds.parser

import org.jsoup.nodes.Element

internal class RdfFeedHandler(private val rdf: Element) {
    fun build(): RawFeed {
        val feed = RawFeed()
        rdf.children().forEach { node ->
            when (node.tagName()) {
                "channel" -> channel(feed, node)
                "image" -> if (feed.imageUrl.isNullOrBlank()) {
                    feed.imageUrl = node.children().firstOrNull { it.tagName() == "url" }?.text()
                        ?: node.attr("rdf:about").ifBlank { null }
                }
                "item" -> feed.items += item(node)
            }
        }
        return feed
    }

    private fun channel(feed: RawFeed, channel: Element) {
        channel.children().forEach { node ->
            when (node.tagName()) {
                "title" -> feed.title = node.wholeText().trim()
                "link" -> feed.siteUrl = node.text()
                "description" -> feed.description = node.text().trim()
                "image" -> node.attr("rdf:resource").ifBlank { null }?.let { feed.imageUrl = it }
            }
        }
    }

    private fun item(item: Element): RawItem {
        val raw = RawItem()
        item.children().forEach { node ->
            when (node.tagName()) {
                "title" -> raw.title = node.wholeText().trim()
                "link" -> raw.link = node.text()
                "dc:date" -> raw.published = node.text()
                "dc:creator" -> raw.author = node.text()
                "description" -> raw.description = node.htmlOrText()
                "content:encoded" -> raw.content = node.htmlOrText()
                "dc:subject", "slash:section" -> raw.addCategory(node.text())
            }
        }
        if (raw.link.isNullOrBlank()) raw.guid = item.attr("rdf:about").ifBlank { null }
        return raw
    }
}
