// Known-site rules ported from Capy Reader (https://github.com/jocmp/capyreader, GPL-3.0) at
// 7639ad30: feedfinder/src/main/java/com/jocmp/feedfinder/sources/KnownPatterns.kt.
// Changes: rules are pure functions returning candidate URLs (the finder validates them);
// accepts youtube.com without www and m.youtube.com; YouTube @handle and /c/ pages are resolved
// from the page's channel id (meta itemprop=identifier / channelId / canonical link).
package com.zenread.data.feeds.discovery

import org.jsoup.nodes.Document

internal object KnownSites {
    private data class Template(val template: String, val regex: Regex)

    private const val YOUTUBE = "https?://(?:www\\.|m\\.)?youtube\\.com"

    private val TEMPLATES = listOf(
        Template("https://www.youtube.com/feeds/videos.xml?channel_id=%s", Regex("^$YOUTUBE/channel/([^/#?]+)")),
        Template("https://www.youtube.com/feeds/videos.xml?user=%s", Regex("^$YOUTUBE/user/([^/#?]+)")),
        Template("https://www.youtube.com/feeds/videos.xml?playlist_id=%s", Regex("^$YOUTUBE/playlist\\?(?:.*&)?list=([^&#]+)")),
        Template("https://www.reddit.com/r/%s.rss", Regex("^https?://(?:www\\.|old\\.)?reddit\\.com/r/([^/#?]+)")),
        Template("https://vimeo.com/%s/videos/rss", Regex("^https?://(?:www\\.)?vimeo\\.com/([^/#?]+)$")),
        Template("https://github.com/%s.atom", Regex("^https?://github\\.com/(orgs/[^/#?]+/discussions)")),
        Template("https://github.com/%s.atom", Regex("^https?://github\\.com/([^/#?]+/[^/#?]+/discussions)")),
    )

    private val YOUTUBE_PAGE = Regex("^$YOUTUBE/")
    private val CHANNEL_ID_IN_PAGE = Regex("\"(?:channelId|externalId)\"\\s*:\\s*\"(UC[A-Za-z0-9_-]{22})\"")
    private val CHANNEL_ID_IN_URL = Regex("/channel/(UC[A-Za-z0-9_-]{22})")

    /** Feed URLs derivable from the address alone. */
    fun fromUrl(url: String): List<String> = TEMPLATES.mapNotNull { rule ->
        rule.regex.find(url)?.groupValues?.getOrNull(1)?.let { rule.template.format(it) }
    }

    /**
     * Feed URLs that need the page: a YouTube @handle (or /c/name) page names its channel id
     * only in its markup; Mastodon profiles answer with a `Server: Mastodon`-style header and
     * publish `<profile>.rss`.
     */
    fun fromPage(url: String, document: Document?, html: String?, headers: Map<String, List<String>>): List<String> {
        val result = mutableListOf<String>()
        if (YOUTUBE_PAGE.containsMatchIn(url)) {
            val channelId = document?.selectFirst("meta[itemprop=identifier]")?.attr("content")?.takeIf { it.startsWith("UC") }
                ?: document?.selectFirst("link[rel=canonical]")?.attr("href")?.let { CHANNEL_ID_IN_URL.find(it)?.groupValues?.get(1) }
                ?: html?.let { CHANNEL_ID_IN_PAGE.find(it)?.groupValues?.get(1) }
            if (channelId != null) result += "https://www.youtube.com/feeds/videos.xml?channel_id=$channelId"
        }
        val isMastodon = headers.values.any { values -> values.any { it.contains("mastodon", ignoreCase = true) } }
        if (isMastodon && !url.endsWith(".rss")) result += url.trimEnd('/') + ".rss"
        return result
    }
}
