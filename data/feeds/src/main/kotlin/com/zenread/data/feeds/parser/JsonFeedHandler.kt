// JSON Feed 1.0 / 1.1 handler, adapted from Capy Reader (https://github.com/jocmp/capyreader,
// GPL-3.0) at 7639ad30: rssparser/src/main/kotlin/com/jocmp/rssparser/internal/json/JsonFeedHandler.kt
// and json/models/*.kt. Changes: reads kotlinx.serialization JsonElements instead of Moshi models,
// so a missing or mistyped field degrades to null instead of failing the feed; adds 1.1 `authors`,
// `attachments`, `banner_image`, `tags` and `external_url`, and the 1.0 `author` object.
package com.zenread.data.feeds.parser

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal class JsonFeedHandler(private val root: JsonObject) {
    fun build(): RawFeed {
        val feed = RawFeed()
        feed.title = root.string("title")
        feed.siteUrl = root.string("home_page_url")
        feed.selfUrl = root.string("feed_url")
        feed.description = root.string("description")
        feed.imageUrl = root.string("icon") ?: root.string("favicon")
        feed.author = author(root)
        (root["items"] as? JsonArray)?.forEach { element ->
            (element as? JsonObject)?.let { feed.items += item(it, feed.author) }
        }
        return feed
    }

    private fun item(item: JsonObject, feedAuthor: String?): RawItem {
        val raw = RawItem()
        raw.guid = item.string("id")
        raw.link = item.string("url") ?: item.string("external_url")
        raw.title = item.string("title")
        raw.content = item.string("content_html") ?: item.string("content_text")?.let(::escapeAsHtml)
        raw.description = item.string("summary")?.let(::escapeAsHtml)
        raw.published = item.string("date_published")
        raw.updated = item.string("date_modified")
        raw.offerImage(item.string("image"))
        raw.offerImage(item.string("banner_image"))
        raw.author = author(item) ?: feedAuthor
        (item["tags"] as? JsonArray)?.forEach { raw.addCategory((it as? JsonPrimitive)?.contentOrNull) }
        (item["attachments"] as? JsonArray)?.forEach { element ->
            val attachment = element as? JsonObject ?: return@forEach
            raw.addEnclosure(
                url = attachment.string("url"),
                type = attachment.string("mime_type"),
                length = attachment.string("size_in_bytes"),
                duration = attachment.string("duration_in_seconds"),
            )
        }
        return raw
    }

    private fun author(obj: JsonObject): String? {
        val authors = (obj["authors"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.string("name") }
        return authors?.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: (obj["author"] as? JsonObject)?.string("name")
    }
}

/** A string or number field; anything else is treated as absent. */
private fun JsonObject.string(key: String): String? {
    val element: JsonElement = this[key] ?: return null
    return (element as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
}
