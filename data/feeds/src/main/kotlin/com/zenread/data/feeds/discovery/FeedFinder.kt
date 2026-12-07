// Feed discovery ported from Capy Reader (https://github.com/jocmp/capyreader, GPL-3.0) at
// 7639ad30: feedfinder/src/main/java/com/jocmp/feedfinder/{DefaultFeedFinder,StringProtocolExt}.kt
// and sources/{XML,MetaLinks,Guess}.kt. Changes: the four steps of docs/feeds.md §4.1 only (no
// <a href> scanning); link types exclude bare application/json (WordPress REST links); more guessed
// paths; known-site rules are tried even when the page itself cannot be fetched; candidates carry the
// latest item's title and are de-duplicated by final URL; returns a result instead of throwing.
package com.zenread.data.feeds.discovery

import com.zenread.data.feeds.fetch.FeedFetcher
import com.zenread.data.feeds.fetch.FetchResult
import com.zenread.data.feeds.parser.FeedParser
import com.zenread.data.feeds.parser.ParsedFeed
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

data class FeedCandidate(
    /** The feed address to subscribe to (after redirects). */
    val url: String,
    val title: String,
    val siteUrl: String?,
    val iconUrl: String?,
    /** Shown under the title so the reader can tell candidates apart (docs/feeds.md §4.1). */
    val latestItemTitle: String?,
    val source: DiscoverySource,
    /** The parsed feed, so subscribing need not download it again. */
    val feed: ParsedFeed,
)

/** Which step of docs/feeds.md §4.1 found the candidate. */
enum class DiscoverySource { DIRECT, LINK_ALTERNATE, KNOWN_SITE, GUESS }

sealed interface DiscoveryResult {
    data class Found(val candidates: List<FeedCandidate>) : DiscoveryResult

    /** The address was reachable but none of the steps produced a feed. */
    data object NotFound : DiscoveryResult

    /** The address itself could not be fetched and no known-site rule applied. */
    data class Failed(val failure: FetchResult.Failed) : DiscoveryResult
}

class FeedFinder internal constructor(
    private val fetcher: FeedFetcher,
    private val clock: () -> Long,
) {
    @Inject
    constructor(client: OkHttpClient) : this(FeedFetcher(client), System::currentTimeMillis)

    /**
     * Finds feeds for what the reader typed: a feed URL, a site URL or a bare host
     * (`example.com` becomes `https://example.com`). Stops at the first step that finds any.
     */
    suspend fun find(input: String): DiscoveryResult {
        val url = withProtocol(input) ?: return DiscoveryResult.Failed(
            FetchResult.Failed(FetchResult.Reason.INVALID_URL, message = "Not an http(s) URL"),
        )
        val page = fetcher.fetch(url)
        if (page !is FetchResult.Fetched) {
            // Step 3 needs only the address for most rules, e.g. when youtube.com is unreachable.
            val known = validate(KnownSites.fromUrl(url), DiscoverySource.KNOWN_SITE)
            if (known.isNotEmpty()) return DiscoveryResult.Found(known)
            return DiscoveryResult.Failed(page as? FetchResult.Failed ?: FetchResult.Failed(FetchResult.Reason.HTTP))
        }

        // 1. The address is itself a feed.
        FeedParser.parseOrNull(page.bytes, page.charset, page.finalUrl, clock())?.let { feed ->
            return DiscoveryResult.Found(listOf(candidate(page.finalUrl, feed, DiscoverySource.DIRECT, null)))
        }

        val html = runCatching { String(page.bytes, page.charset ?: Charsets.UTF_8) }.getOrNull()
        val document = runCatching {
            Jsoup.parse(page.bytes.inputStream(), page.charset?.name(), page.finalUrl)
        }.getOrNull()

        // 2. <link rel="alternate" type="application/rss+xml" …> in the page.
        if (document != null) {
            val linked = alternateLinks(document)
            val found = validate(linked.map { it.first }, DiscoverySource.LINK_ALTERNATE, linked.toMap())
            if (found.isNotEmpty()) return DiscoveryResult.Found(found)
        }

        // 3. Known sites.
        val known = (KnownSites.fromUrl(url) + KnownSites.fromUrl(page.finalUrl) +
            KnownSites.fromPage(page.finalUrl, document, html, page.headers)).distinct()
        validate(known, DiscoverySource.KNOWN_SITE).takeIf { it.isNotEmpty() }?.let { return DiscoveryResult.Found(it) }

        // 4. Common paths on the site root.
        val root = page.finalUrl.toHttpUrlOrNull()
        if (root != null) {
            val guesses = GUESSED_PATHS.map { root.resolve(it).toString() }
            validate(guesses, DiscoverySource.GUESS).takeIf { it.isNotEmpty() }?.let { return DiscoveryResult.Found(it) }
        }
        return DiscoveryResult.NotFound
    }

    private fun alternateLinks(document: Document): List<Pair<String, String?>> =
        document.select("link[rel~=(?i)alternate][href]")
            .filter { it.attr("type").lowercase().substringBefore(';').trim() in FEED_TYPES }
            .mapNotNull { link -> link.absUrl("href").takeIf { it.isNotBlank() }?.let { it to link.attr("title").ifBlank { null } } }
            .distinctBy { it.first }
            .take(MAX_LINKS)

    /** Fetches [urls] in parallel and keeps those that parse as feeds, in order, without duplicates. */
    private suspend fun validate(
        urls: List<String>,
        source: DiscoverySource,
        titles: Map<String, String?> = emptyMap(),
    ): List<FeedCandidate> {
        if (urls.isEmpty()) return emptyList()
        val results = coroutineScope {
            urls.distinct().map { url ->
                async {
                    val result = fetcher.fetch(url) as? FetchResult.Fetched ?: return@async null
                    val feed = FeedParser.parseOrNull(result.bytes, result.charset, result.finalUrl, clock())
                        ?: return@async null
                    candidate(result.finalUrl, feed, source, titles[url])
                }
            }.awaitAll()
        }
        return results.filterNotNull().distinctBy { it.url }
    }

    private fun candidate(url: String, feed: ParsedFeed, source: DiscoverySource, linkTitle: String?) = FeedCandidate(
        url = url,
        title = feed.title.ifBlank { linkTitle ?: url },
        siteUrl = feed.siteUrl,
        iconUrl = feed.iconUrl,
        latestItemTitle = feed.items.maxByOrNull { it.publishedAt }?.title?.ifBlank { null },
        source = source,
        feed = feed,
    )

    companion object {
        private const val MAX_LINKS = 8

        private val FEED_TYPES = setOf(
            "application/rss+xml",
            "application/atom+xml",
            "application/feed+json",
            "application/rdf+xml",
            "application/x.atom+xml",
            "application/x-atom+xml",
        )

        internal val GUESSED_PATHS = listOf("/feed", "/rss", "/rss.xml", "/atom.xml", "/index.xml", "/feed.xml")

        /** Adds `https://` to bare hosts and maps `feed://` to `https://`; null when not usable as http(s). */
        internal fun withProtocol(input: String): String? {
            var text = input.trim()
            if (text.isEmpty()) return null
            text = when {
                text.startsWith("feed://", ignoreCase = true) -> "https://" + text.substring(7)
                text.startsWith("feed:", ignoreCase = true) -> text.substring(5)
                else -> text
            }
            if (!text.contains("://")) text = "https://$text"
            return text.toHttpUrlOrNull()?.toString()
        }
    }
}
