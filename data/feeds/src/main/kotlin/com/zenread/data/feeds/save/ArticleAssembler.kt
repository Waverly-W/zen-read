package com.zenread.data.feeds.save

import com.zenread.data.feeds.article.ArticleContent
import com.zenread.data.feeds.article.UrlNormalizer
import com.zenread.data.feeds.extract.ExtractedArticle
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

/** `<meta>` facts of a page that Readability does not return. */
internal data class PageMeta(
    val title: String? = null,
    val siteName: String? = null,
    val imageUrl: String? = null,
    val publishedTime: String? = null,
) {
    companion object {
        fun parse(html: String, url: String): PageMeta {
            val doc = Jsoup.parse(html, url)
            fun meta(vararg keys: String): String? {
                for (key in keys) {
                    val element = doc.selectFirst("meta[property=$key], meta[name=$key]") ?: continue
                    element.attr("content").trim().takeIf { it.isNotEmpty() }?.let { return it }
                }
                return null
            }
            return PageMeta(
                title = meta("og:title", "twitter:title"),
                siteName = meta("og:site_name", "application-name"),
                imageUrl = (doc.selectFirst("meta[property=og:image], meta[name=twitter:image]"))
                    ?.absUrl("content")?.takeIf { it.isNotEmpty() },
                publishedTime = meta("article:published_time", "og:published_time", "datePublished", "publishdate"),
            )
        }
    }
}

/** A downloaded and extracted page; [extracted] is null when Readability found no article. */
internal data class LoadedPage(val url: String, val extracted: ExtractedArticle?, val meta: PageMeta)

/**
 * Builds the [ArticleContent] to save from the extracted page and the feed's own content
 * (docs/feeds.md §7, last row of the table: try both, keep the longer one).
 */
internal object ArticleAssembler {
    /**
     * The feed's HTML is used only when it is clearly longer than what Readability extracted
     * (by more than this factor); otherwise Readability's cleaner result is kept.
     */
    const val FALLBACK_LONGER_FACTOR = 1.1

    enum class Body { EXTRACTED, FALLBACK }

    /** Which body to use; null when there is none. Lengths are visible text, in chars. */
    fun chooseBody(extractedLength: Int?, fallbackLength: Int?): Body? = when {
        extractedLength == null && fallbackLength == null -> null
        extractedLength == null -> if (fallbackLength!! > 0) Body.FALLBACK else null
        fallbackLength == null -> Body.EXTRACTED
        fallbackLength > extractedLength * FALLBACK_LONGER_FACTOR -> Body.FALLBACK
        else -> Body.EXTRACTED
    }

    fun textLength(html: String): Int = Jsoup.parseBodyFragment(html).text().trim().length

    /**
     * @param requestedUrl the address the reader shared or the feed linked to.
     * @param page the downloaded page, or null when fetching or extracting failed.
     * @return null when neither [page] nor [fallback] has a body.
     */
    fun assemble(requestedUrl: String, page: LoadedPage?, fallback: FallbackContent?): ArticleContent? {
        val extracted = page?.extracted
        val extractedLength = extracted?.let { if (it.length > 0) it.length else textLength(it.contentHtml) }
        val fallbackLength = fallback?.html?.takeIf { it.isNotBlank() }?.let(::textLength)
        val body = chooseBody(extractedLength?.takeIf { it > 0 }, fallbackLength) ?: return null
        val html = if (body == Body.EXTRACTED) extracted!!.contentHtml else fallback!!.html

        val url = page?.url ?: requestedUrl.trim()
        val host = url.toHttpUrlOrNull()?.host
        val meta = page?.meta ?: PageMeta()
        val siteName = firstText(extracted?.siteName, meta.siteName, fallback?.siteName)
        val rawTitle = firstText(fallback?.title, extracted?.title, meta.title) ?: siteName ?: host ?: url
        val title = ArticleTitles.stripSiteSuffix(rawTitle, listOf(extracted?.siteName, meta.siteName, fallback?.siteName), host)
        return ArticleContent(
            url = url,
            normalizedUrl = UrlNormalizer.normalize(url),
            title = title,
            author = firstText(extracted?.byline, fallback?.author),
            siteName = siteName,
            publishedAt = fallback?.publishedAt
                ?: parseTime(extracted?.publishedTime)
                ?: parseTime(meta.publishedTime),
            html = html,
            coverUrl = firstText(meta.imageUrl, fallback?.coverUrl),
        )
    }

    /** Builds content from the feed alone (preview before extraction), no network. */
    fun fromFallback(url: String, fallback: FallbackContent): ArticleContent {
        val host = url.trim().toHttpUrlOrNull()?.host
        val rawTitle = firstText(fallback.title) ?: fallback.siteName ?: host ?: url
        return ArticleContent(
            url = url.trim(),
            normalizedUrl = UrlNormalizer.normalize(url),
            title = ArticleTitles.stripSiteSuffix(rawTitle, listOf(fallback.siteName), host),
            author = firstText(fallback.author),
            siteName = firstText(fallback.siteName),
            publishedAt = fallback.publishedAt,
            html = fallback.html,
            coverUrl = firstText(fallback.coverUrl),
        )
    }

    private fun firstText(vararg values: String?): String? =
        values.firstNotNullOfOrNull { it?.trim()?.takeIf(String::isNotEmpty) }

    /** ISO 8601 date-time or date, as Readability and `article:published_time` give it. */
    fun parseTime(value: String?): Long? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { ZonedDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDate.parse(text.take(10)).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }
}
