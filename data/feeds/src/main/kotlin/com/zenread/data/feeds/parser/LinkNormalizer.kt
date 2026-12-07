package com.zenread.data.feeds.parser

import com.zenread.data.feeds.article.UrlNormalizer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * URL helpers for parsed feeds. [normalize] follows docs/feeds.md §6.3 and is used for item
 * ids, so that a feed adding or dropping `utm_source=rss` does not turn old items into new ones.
 * OkHttp's [HttpUrl] is lenient (spaces, non-ASCII) and only accepts http(s), as Capy's
 * `ParsedItem.encodedURL` relies on too.
 */
internal object LinkNormalizer {
    /** [link] made absolute against [base]; null unless the result is an http(s) URL. */
    fun resolve(link: String?, base: String?): String? {
        val text = link?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val url = text.toHttpUrlOrNull()
            ?: (if (text.startsWith("//")) "https:$text".toHttpUrlOrNull() else null)
            ?: base?.trim()?.toHttpUrlOrNull()?.resolve(text)
        return url?.toString()
    }

    /** The single §6.3 normalizer, shared with saved articles so item ids and `articles.url` agree. */
    fun normalize(url: String): String = UrlNormalizer.normalize(url)
}
