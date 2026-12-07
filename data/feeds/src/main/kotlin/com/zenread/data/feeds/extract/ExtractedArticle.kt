package com.zenread.data.feeds.extract

import java.io.IOException

/**
 * What Mozilla Readability's `parse()` returns for a web page (docs/feeds.md §7).
 * [contentHtml] is the cleaned article HTML with absolute URLs; [length] is the length of
 * [textContent] in UTF-16 chars as counted by JavaScript.
 */
data class ExtractedArticle(
    val title: String?,
    val byline: String?,
    val contentHtml: String,
    val textContent: String,
    val excerpt: String?,
    val siteName: String?,
    val publishedTime: String?,
    val lang: String?,
    val length: Int,
)

/** A downloaded page: [url] is the final URL after redirects. */
data class FetchedPage(val url: String, val html: String)

/** The page could not be downloaded. [code] is the HTTP status, if a response arrived. */
class ArticleFetchException(message: String, val code: Int? = null, cause: Throwable? = null) :
    IOException(message, cause)

/** Readability could not run: no usable WebView, timeout, renderer crash or a script error. */
class ArticleExtractionException(message: String, cause: Throwable? = null) : Exception(message, cause)
