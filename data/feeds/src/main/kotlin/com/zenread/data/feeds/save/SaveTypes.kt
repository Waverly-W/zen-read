package com.zenread.data.feeds.save

import com.zenread.data.feeds.article.ArticleContent

/**
 * What a feed already knows about an article (docs/feeds.md §7): its own HTML (full text or a
 * summary) and metadata. [ArticleSaver] still extracts the page and keeps the longer of the two.
 */
data class FallbackContent(
    /** Article HTML from the feed; may be just a summary. */
    val html: String,
    val title: String? = null,
    val author: String? = null,
    /** Usually the feed's title. */
    val siteName: String? = null,
    /** Epoch milliseconds. */
    val publishedAt: Long? = null,
    /** Thumbnail / enclosure image from the feed. */
    val coverUrl: String? = null,
    /** The feed the article came from; written to `articles.feed_url`. */
    val feedUrl: String? = null,
)

/** Why an article could not be saved; the UI picks its message from this. */
enum class SaveFailure {
    /** Not an http(s) address. */
    INVALID_URL,

    /** No connection, timeout, DNS failure. */
    NETWORK,

    /** The server answered with an error status ([SaveResult.Failed.httpCode]). */
    HTTP_ERROR,

    /** Not a web page (a PDF, an image) or too large. */
    UNSUPPORTED_PAGE,

    /** Readability could not run (no usable WebView, timeout, crash). */
    EXTRACTION_FAILED,

    /** The page has no recognisable article and no fallback was given. */
    NO_ARTICLE,

    /** Writing the EPUB or adding it to the library failed. */
    IMPORT_FAILED,
}

sealed interface SaveResult {
    /** [alreadyExisted]: the article (same normalized URL or same file) was already on the shelf. */
    data class Saved(val bookId: Long, val alreadyExisted: Boolean) : SaveResult

    data class Failed(val reason: SaveFailure, val detail: String? = null, val httpCode: Int? = null) : SaveResult
}

/** Result of [ArticleSaver.fetchContent]. */
sealed interface ContentResult {
    data class Loaded(val content: ArticleContent) : ContentResult

    data class Failed(val failure: SaveResult.Failed) : ContentResult
}
