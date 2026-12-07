package com.zenread.data.feeds.parser

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * URL helpers for parsed feeds. [normalize] follows docs/feeds.md §6.3 and is used for item
 * ids, so that a feed adding or dropping `utm_source=rss` does not turn old items into new ones.
 * OkHttp's [HttpUrl] is lenient (spaces, non-ASCII) and only accepts http(s), as Capy's
 * `ParsedItem.encodedURL` relies on too.
 */
internal object LinkNormalizer {
    private val TRACKING_KEYS = setOf("spm", "from", "isappinstalled", "scene", "share_token", "fbclid", "gclid")
    private val WECHAT_KEYS = setOf("__biz", "mid", "idx", "sn")

    /** [link] made absolute against [base]; null unless the result is an http(s) URL. */
    fun resolve(link: String?, base: String?): String? {
        val text = link?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val url = text.toHttpUrlOrNull()
            ?: (if (text.startsWith("//")) "https:$text".toHttpUrlOrNull() else null)
            ?: base?.trim()?.toHttpUrlOrNull()?.resolve(text)
        return url?.toString()
    }

    fun normalize(url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return url
        val isWeChat = parsed.host == "mp.weixin.qq.com" && parsed.encodedPath.startsWith("/s")
        val builder = parsed.newBuilder().fragment(null).query(null)
        parsed.queryParameterNames
            .filter { key ->
                val lower = key.lowercase()
                if (isWeChat) lower in WECHAT_KEYS else !lower.startsWith("utm_") && lower !in TRACKING_KEYS
            }
            .sorted()
            .forEach { key -> parsed.queryParameterValues(key).forEach { builder.addQueryParameter(key, it) } }
        return builder.build().toString()
    }
}
