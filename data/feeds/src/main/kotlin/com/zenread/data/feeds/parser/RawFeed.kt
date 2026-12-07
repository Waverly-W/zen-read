// Mutable accumulators the format handlers fill in, adapted from Capy Reader
// (https://github.com/jocmp/capyreader, GPL-3.0) at 7639ad30:
// rssparser/src/main/kotlin/com/jocmp/rssparser/internal/{ChannelFactory,ImagePolicy,HtmlEntities}.kt
// and model/{RssItem,RssChannel}.kt. RssItem.kt carries "Copyright 2016 Marco Gomiero,
// Apache-2.0" from prof18/RSS-Parser, which Capy's parser derives from.
// Changes: one flat class per level instead of builders; image candidates are ranked
// (media thumbnail > explicit image > iTunes image > first <img> in the HTML) rather than
// first-wins; every <enclosure> is kept, not only the first audio/video.
package com.zenread.data.feeds.parser

internal class RawFeed {
    var title: String? = null
        set(value) {
            field = value?.let(::decodeNumericEntities)
        }
    var siteUrl: String? = null
    var selfUrl: String? = null
    var description: String? = null
    var imageUrl: String? = null
    var itunesImageUrl: String? = null
    var author: String? = null
    val items = mutableListOf<RawItem>()
}

internal class RawItem {
    var guid: String? = null
    var title: String? = null
        set(value) {
            field = value?.let(::decodeNumericEntities)
        }
    var link: String? = null
    var author: String? = null
    var published: String? = null
    var updated: String? = null
    var content: String? = null
    var description: String? = null
    var thumbnailUrl: String? = null
    var imageUrl: String? = null
    var itunesImageUrl: String? = null
    var itunesDuration: String? = null
    var itunesSummary: String? = null
    var mediaDescription: String? = null
    val categories = mutableListOf<String>()
    val enclosures = mutableListOf<RawEnclosure>()

    fun offerThumbnail(url: String?) {
        if (thumbnailUrl == null && url != null && ImagePolicy.isValidArticleImage(url)) thumbnailUrl = url.trim()
    }

    fun offerImage(url: String?) {
        if (imageUrl == null && url != null && ImagePolicy.isValidArticleImage(url)) imageUrl = url.trim()
    }

    fun addCategory(value: String?) {
        value?.trim()?.takeIf { it.isNotEmpty() }?.let(categories::add)
    }

    fun addEnclosure(url: String?, type: String?, length: String? = null, duration: String? = null) {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return
        enclosures += RawEnclosure(
            url = trimmed,
            type = type?.trim()?.ifEmpty { null },
            length = length?.trim()?.toLongOrNull()?.takeIf { it > 0 },
            durationSeconds = duration?.let(::parseDuration),
        )
    }
}

internal data class RawEnclosure(val url: String, val type: String?, val length: Long?, val durationSeconds: Long?)

internal object ImagePolicy {
    fun isValidArticleImage(src: String): Boolean =
        src.isNotBlank() && !src.contains(EMOJI_DOMAIN) && !src.contains(GRAVATAR_DOMAIN)

    private const val EMOJI_DOMAIN = "s.w.org/images/core/emoji"
    private const val GRAVATAR_DOMAIN = "gravatar.com"
}

private val NUMERIC_ENTITY_REGEX = Regex("&#(x[0-9a-fA-F]+|[0-9]+);")

/**
 * Decodes only numeric HTML entities (e.g. `&#x27;` `&#39;`) while leaving named entities
 * (`&lt;` `&amp;`) intact: titles often double-escape apostrophes but mean `&lt;` literally.
 */
internal fun decodeNumericEntities(text: String): String = NUMERIC_ENTITY_REGEX.replace(text) { match ->
    val code = match.groupValues[1]
    val codePoint = if (code.startsWith("x", ignoreCase = true)) code.substring(1).toIntOrNull(16) else code.toIntOrNull()
    if (codePoint != null && Character.isValidCodePoint(codePoint)) {
        runCatching { String(Character.toChars(codePoint)) }.getOrDefault(match.value)
    } else {
        match.value
    }
}

/**
 * iTunes duration: seconds ("3122"), MM:SS ("52:02") or HH:MM:SS ("02:02:35").
 * From Capy's capy/.../accounts/local/ParsedItem.kt.
 */
internal fun parseDuration(text: String): Long? {
    val parts = text.trim().split(":")
    val numbers = parts.map { it.trim().substringBefore('.').toLongOrNull() ?: return null }
    return when (numbers.size) {
        1 -> numbers[0]
        2 -> numbers[0] * 60 + numbers[1]
        3 -> numbers[0] * 3600 + numbers[1] * 60 + numbers[2]
        else -> null
    }?.takeIf { it >= 0 }
}
