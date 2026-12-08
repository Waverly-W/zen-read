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

/**
 * Moves between the articles of the 「订阅」 list the reader was opened from (docs/feeds.md §8.1):
 * the list as it was when the article was tapped, so reading an unread article does not drop it
 * from 「上一篇」. Implemented in `feature:feeds`; the reader shows no 「上一篇 / 下一篇」 without it.
 */
interface FeedArticleNavigator {
    /** The items before and after [feedItemId] in that list, or null when it is not in the list. */
    fun neighbours(feedItemId: Long): FeedNeighbours?

    /** What tapping [feedItemId] in the list opens (and it is marked read); null when it cannot open. */
    suspend fun open(feedItemId: Long): FeedArticle?
}

/** A feed item's neighbours in the 「订阅」 list; null at either end. */
data class FeedNeighbours(val previous: Long?, val next: Long?)

/** A feed item opened from the reader: its saved book, or a preview. */
sealed interface FeedArticle {
    val feedItemId: Long

    data class Book(override val feedItemId: Long, val bookId: Long) : FeedArticle

    data class Preview(override val feedItemId: Long, val preview: ArticlePreview) : FeedArticle
}
