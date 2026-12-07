package com.zenread.feature.feeds.list

import com.zenread.core.model.ArticlePreview
import com.zenread.data.feeds.db.FeedEntity
import com.zenread.data.feeds.db.FeedItemEntity
import com.zenread.data.feeds.save.FallbackContent
import com.zenread.feature.feeds.data.FeedsGateway
import java.io.File

/** Where tapping a feed item leads. */
sealed interface OpenTarget {
    /** The item was saved to the shelf: open that book. */
    data class Book(val bookId: Long) : OpenTarget

    /** Not saved: open a preview (docs/feeds.md §8). */
    data class Preview(val preview: ArticlePreview) : OpenTarget

    /** The item is gone, or has no web address to build an article from. */
    data object Unavailable : OpenTarget
}

/**
 * Opening a feed item (docs/feeds.md §8): mark it read, then open the saved book if there is one,
 * otherwise a preview EPUB built from the feed's own content (no network, so it opens at once;
 * the full text is fetched only when the article is saved).
 *
 * Previews are reused while their file exists and the item's content is unchanged; the system may
 * clear `cacheDir` at any time, and a missing file is simply built again.
 */
class ArticleOpener(
    private val gateway: FeedsGateway,
    private val fileExists: (String) -> Boolean = { File(it).isFile },
) {
    private data class Built(val signature: Int, val preview: ArticlePreview)

    private val built = HashMap<Long, Built>()

    suspend fun open(itemId: Long): OpenTarget {
        val item = gateway.item(itemId) ?: return OpenTarget.Unavailable
        if (item.seenAt == null) gateway.markSeen(listOf(itemId))
        item.savedBookId?.let { bookId ->
            if (gateway.bookExists(bookId)) return OpenTarget.Book(bookId)
            // Deleted from the shelf since: forget it and preview again.
            gateway.setSavedBook(itemId, null)
        }
        val url = item.url?.takeIf { it.isNotBlank() } ?: return OpenTarget.Unavailable
        val feed = gateway.feed(item.feedId)
        val fallback = fallbackContent(item, feed)
        val signature = fallback.hashCode()
        built[itemId]?.let { cached ->
            if (cached.signature == signature && fileExists(cached.preview.filePath)) return OpenTarget.Preview(cached.preview)
        }
        val preview = gateway.buildPreview(url, fallback, itemId)
        built[itemId] = Built(signature, preview)
        return OpenTarget.Preview(preview)
    }

    companion object {
        /** The feed's content for an item, for previews and as the fallback when saving. */
        fun fallbackContent(item: FeedItemEntity, feed: FeedEntity?): FallbackContent = FallbackContent(
            html = item.contentHtml?.takeIf { it.isNotBlank() }
                ?: item.summary?.takeIf { it.isNotBlank() }?.let { "<p>${escapeHtml(it)}</p>" }
                ?: "",
            title = item.title,
            author = item.author,
            siteName = feed?.title,
            publishedAt = item.publishedAt,
            coverUrl = item.imageUrl,
            feedUrl = feed?.url,
        )

        internal fun escapeHtml(text: String): String = buildString(text.length) {
            for (c in text) {
                when (c) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    else -> append(c)
                }
            }
        }
    }
}
