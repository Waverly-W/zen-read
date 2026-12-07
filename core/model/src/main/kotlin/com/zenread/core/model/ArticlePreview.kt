package com.zenread.core.model

/**
 * A web article opened in the reader before it is a book (docs/feeds.md §8): an EPUB in the
 * cache, rebuilt from the same content when it is saved, so CFIs carry over unchanged.
 *
 * [url] is the article's normalized URL (docs/feeds.md §6.3) and identifies it to
 * [ArticlePreviewPromoter]; [feedItemId] is set when it comes from a subscription.
 */
data class ArticlePreview(
    val url: String,
    val filePath: String,
    val title: String,
    val feedItemId: Long? = null,
)

/**
 * Turns a previewed article into a book on the shelf. Implemented in `data:feeds`; the reader
 * calls it on "Save to library" and before the first highlight, note or bookmark.
 */
interface ArticlePreviewPromoter {
    /** The book id of the saved article (an existing one if already saved), or null on failure. */
    suspend fun promote(preview: ArticlePreview): Long?
}
