// Format detection adapted from Capy Reader (https://github.com/jocmp/capyreader, GPL-3.0) at
// 7639ad30: rssparser/src/main/kotlin/com/jocmp/rssparser/internal/DefaultParser.kt; item
// finishing (id, URL resolution, summary, image fallback) from capy/src/main/java/com/jocmp/capy/
// accounts/local/ParsedItem.kt. Changes: explicit charset choice (FeedCharsets) instead of jsoup's;
// JSON is only tried when the body starts with "{" and must carry a jsonfeed.org version; item ids
// fall back to the normalised link and then a hash (docs/feeds.md §5.2); dates are clamped here.
package com.zenread.data.feeds.parser

import java.nio.charset.Charset
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/**
 * Parses RSS 2.0 / 0.9x, Atom, RSS 1.0 (RDF) and JSON Feed. Pure JVM: jsoup's XML parser
 * neither reads DTDs nor loads external entities, so `<!DOCTYPE rss …>` feeds are safe
 * (ARCHITECTURE §4 on why Android's DOM parser is not used).
 */
object FeedParser {
    private const val SUMMARY_MAX_CHARS = 500

    /**
     * @param httpCharset charset from the response's Content-Type, if any.
     * @param feedUrl the address the feed was fetched from; relative links resolve against it.
     * @param fetchedAt epoch millis used for missing, unparseable or future dates.
     * @throws FeedParseException when the body is not a feed.
     */
    fun parse(
        bytes: ByteArray,
        httpCharset: Charset? = null,
        feedUrl: String? = null,
        fetchedAt: Long = System.currentTimeMillis(),
    ): ParsedFeed = parse(FeedCharsets.decode(bytes, httpCharset), feedUrl, fetchedAt)

    fun parse(text: String, feedUrl: String? = null, fetchedAt: Long = System.currentTimeMillis()): ParsedFeed {
        val (format, raw) = read(text) ?: throw FeedParseException("Not an RSS, Atom, RDF or JSON feed")
        return finish(format, raw, feedUrl, fetchedAt)
    }

    /** [parse] that returns null instead of throwing. */
    fun parseOrNull(
        bytes: ByteArray,
        httpCharset: Charset? = null,
        feedUrl: String? = null,
        fetchedAt: Long = System.currentTimeMillis(),
    ): ParsedFeed? = try {
        parse(bytes, httpCharset, feedUrl, fetchedAt)
    } catch (_: FeedParseException) {
        null
    }

    private fun read(text: String): Pair<FeedFormat, RawFeed>? {
        val trimmed = text.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (trimmed.startsWith("{")) return readJson(trimmed)
        val document = try {
            Jsoup.parse(trimmed, "", Parser.xmlParser())
        } catch (e: Exception) {
            throw FeedParseException("Unreadable XML", e)
        }
        val root = document.rootElement() ?: return null
        val name = root.tagName()
        return when {
            name.equals("rss", ignoreCase = true) -> FeedFormat.RSS to RssFeedHandler(root).build()
            name == "feed" || name.endsWith(":feed") -> FeedFormat.ATOM to AtomFeedHandler(root).build()
            name.equals("rdf:RDF", ignoreCase = true) || name.endsWith(":RDF") || name == "RDF" ->
                FeedFormat.RDF to RdfFeedHandler(root).build()
            else -> null
        }
    }

    private fun Document.rootElement(): Element? = children().firstOrNull()

    private fun readJson(text: String): Pair<FeedFormat, RawFeed>? {
        val root = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
        val version = (root["version"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (!version.startsWith("https://jsonfeed.org/version/") && !version.startsWith("http://jsonfeed.org/version/")) {
            return null
        }
        return FeedFormat.JSON_FEED to JsonFeedHandler(root).build()
    }

    private fun finish(format: FeedFormat, raw: RawFeed, feedUrl: String?, fetchedAt: Long): ParsedFeed {
        val selfUrl = LinkNormalizer.resolve(raw.selfUrl, feedUrl)
        val base = feedUrl ?: selfUrl
        val siteUrl = LinkNormalizer.resolve(raw.siteUrl, base)
        val itemBase = siteUrl ?: base
        val seen = HashSet<String>()
        val items = raw.items.mapNotNull { item ->
            finishItem(item, itemBase, fetchedAt)?.takeIf { seen.add(it.id) }
        }
        return ParsedFeed(
            format = format,
            title = plainTitle(raw.title).ifEmpty { siteUrl?.let(::hostOf).orEmpty() },
            siteUrl = siteUrl,
            selfUrl = selfUrl,
            description = raw.description?.let(::plainText)?.ifEmpty { null },
            iconUrl = LinkNormalizer.resolve(raw.imageUrl, base) ?: LinkNormalizer.resolve(raw.itunesImageUrl, base),
            items = items,
        )
    }

    private fun finishItem(raw: RawItem, base: String?, fetchedAt: Long): ParsedItem? {
        val url = LinkNormalizer.resolve(raw.link, base)
            // RSS 0.9x items without <link> often carry a permalink guid.
            ?: raw.guid?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.let { LinkNormalizer.resolve(it, null) }
        val content = raw.content?.takeIf { it.isNotBlank() }
        val description = raw.description?.takeIf { it.isNotBlank() }
            ?: raw.mediaDescription?.takeIf { it.isNotBlank() }?.let(::escapeAsHtml)
            ?: raw.itunesSummary?.takeIf { it.isNotBlank() }?.let(::escapeAsHtml)
        val contentHtml = content ?: description
        val title = plainTitle(raw.title)
        if (url == null && title.isEmpty() && contentHtml == null) return null

        val rawDate = raw.published?.takeIf { it.isNotBlank() } ?: raw.updated?.takeIf { it.isNotBlank() }
        val (publishedAt, fromFeed) = FeedDates.published(rawDate, fetchedAt)
        val id = raw.guid?.trim()?.takeIf { it.isNotEmpty() }
            ?: url?.let(LinkNormalizer::normalize)
            ?: ("sha256:" + sha256(title + "\n" + rawDate?.trim().orEmpty()))

        val imageUrl = listOf(raw.thumbnailUrl, raw.imageUrl, raw.itunesImageUrl)
            .firstNotNullOfOrNull { LinkNormalizer.resolve(it, url ?: base) }
            ?: contentHtml?.let { firstImage(it, url ?: base) }

        val enclosures = raw.enclosures.mapNotNull { enclosure ->
            val absolute = LinkNormalizer.resolve(enclosure.url, url ?: base) ?: return@mapNotNull null
            val isAudio = enclosure.type?.startsWith("audio") == true
            ParsedEnclosure(
                url = absolute,
                type = enclosure.type,
                lengthBytes = enclosure.length,
                durationSeconds = enclosure.durationSeconds ?: if (isAudio) raw.itunesDuration?.let(::parseDuration) else null,
            )
        }.distinctBy { it.url }

        return ParsedItem(
            id = id,
            url = url,
            title = title,
            author = raw.author?.trim()?.ifEmpty { null },
            contentHtml = contentHtml,
            summary = (description ?: content)?.let(::plainText)?.take(SUMMARY_MAX_CHARS)?.ifEmpty { null },
            imageUrl = imageUrl,
            publishedAt = publishedAt,
            publishedAtFromFeed = fromFeed,
            categories = raw.categories.distinct(),
            enclosures = enclosures,
        )
    }

    private fun plainTitle(title: String?): String {
        val text = title?.trim().orEmpty()
        if (text.isEmpty()) return ""
        // Titles sometimes carry markup (<b>, CDATA'd HTML) or entities that jsoup leaves escaped.
        return if (text.contains('<') || text.contains('&')) Jsoup.parse(text).text().trim() else text.replace(Regex("\\s+"), " ")
    }

    private fun plainText(html: String): String = Jsoup.parse(html).text().trim()

    private fun firstImage(html: String, base: String?): String? {
        if (!html.contains("<img", ignoreCase = true)) return null
        val document = Jsoup.parseBodyFragment(html)
        return document.select("img[src]").asSequence()
            .map { it.attr("src") }
            .filter(ImagePolicy::isValidArticleImage)
            .firstNotNullOfOrNull { LinkNormalizer.resolve(it, base) }
    }

    private fun hostOf(url: String): String = url.substringAfter("://").substringBefore('/')

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
