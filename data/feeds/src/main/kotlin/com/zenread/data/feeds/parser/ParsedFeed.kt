package com.zenread.data.feeds.parser

/** Syndication format a document was recognised as (docs/feeds.md §4.1 step 1). */
enum class FeedFormat { RSS, ATOM, RDF, JSON_FEED }

/**
 * A parsed feed. All URLs are absolute (resolved against the feed URL when the feed gives
 * relative ones); text fields are plain text unless named `…Html`.
 */
data class ParsedFeed(
    val format: FeedFormat,
    val title: String,
    /** The website the feed belongs to (RSS `<link>`, Atom `rel=alternate`, JSON `home_page_url`). */
    val siteUrl: String?,
    /** The feed's own address as it states it (`atom:link rel=self`, JSON `feed_url`). */
    val selfUrl: String?,
    val description: String?,
    /** Channel image, Atom icon/logo, iTunes image or JSON icon/favicon, in that order. */
    val iconUrl: String?,
    val items: List<ParsedItem>,
)

data class ParsedItem(
    /**
     * Stable id within the feed (docs/feeds.md §5.2): `guid` / Atom `id` / JSON `id`; else the
     * normalised link; else `sha256:` + hash of title and the raw date text.
     */
    val id: String,
    val url: String?,
    val title: String,
    val author: String?,
    /** Full content as HTML (`content:encoded`, Atom `content`, `content_html`), else the description. */
    val contentHtml: String?,
    /** Plain-text summary from the description (or the content when there is none), at most 500 chars. */
    val summary: String?,
    val imageUrl: String?,
    /**
     * Epoch millis. The feed's date when it parses and is not more than a day in the future;
     * otherwise the fetch time passed to the parser ([publishedAtFromFeed] is then false).
     */
    val publishedAt: Long,
    val publishedAtFromFeed: Boolean,
    val categories: List<String>,
    val enclosures: List<ParsedEnclosure>,
)

/** A media attachment: RSS `<enclosure>`, Media RSS `media:content`, Atom `rel=enclosure`, JSON attachment. */
data class ParsedEnclosure(
    val url: String,
    val type: String?,
    val lengthBytes: Long?,
    /** From `itunes:duration`, `media:content@duration` or JSON `duration_in_seconds`. */
    val durationSeconds: Long?,
)

class FeedParseException(message: String, cause: Throwable? = null) : Exception(message, cause)
