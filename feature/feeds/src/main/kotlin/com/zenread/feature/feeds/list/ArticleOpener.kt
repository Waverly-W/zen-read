package com.zenread.feature.feeds.list

import com.zenread.core.model.ArticlePreview
import com.zenread.data.feeds.db.FeedEntity
import com.zenread.data.feeds.db.FeedItemEntity
import com.zenread.data.feeds.db.FeedStore
import com.zenread.data.feeds.db.FullTextStatus
import com.zenread.data.feeds.save.FallbackContent
import com.zenread.feature.feeds.data.FeedsGateway
import java.io.File
import kotlinx.coroutines.withTimeoutOrNull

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
 * Opening a feed item (docs/feeds.md §7, §8): open the saved book if there is one, otherwise a
 * preview EPUB built from the item's content, and mark the item read. An item whose content looks like a
 * summary (under [FeedStore.SUMMARY_ONLY_CHARS] characters, not yet extracted) first has its
 * article extracted from the page, for at most [FULL_TEXT_TIMEOUT_MILLIS]; the article is written
 * back to the item, so the next open, search and saving all use it. When extraction fails or takes
 * too long, the preview shows the feed's content.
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

    /**
     * [onFetchingFullText] is called before the page is fetched, so the list can show progress.
     * The item is marked read only once its target is ready: marked earlier, it would leave the
     * unread list (and its progress indicator) while its page is still loading.
     */
    suspend fun open(itemId: Long, onFetchingFullText: () -> Unit = {}): OpenTarget {
        val item = gateway.item(itemId) ?: return OpenTarget.Unavailable
        val target = resolve(item, onFetchingFullText)
        if (item.seenAt == null) gateway.markSeen(listOf(itemId))
        return target
    }

    private suspend fun resolve(found: FeedItemEntity, onFetchingFullText: () -> Unit): OpenTarget {
        var item = found
        val itemId = item.id
        item.savedBookId?.let { bookId ->
            if (gateway.bookExists(bookId)) return OpenTarget.Book(bookId)
            // Deleted from the shelf since: forget it and preview again.
            gateway.setSavedBook(itemId, null)
        }
        val url = item.url?.takeIf { it.isNotBlank() } ?: return OpenTarget.Unavailable
        if (needsFullText(item)) {
            onFetchingFullText()
            val extracted = withTimeoutOrNull(FULL_TEXT_TIMEOUT_MILLIS) { gateway.extractFullText(itemId) } == true
            if (extracted) item = gateway.item(itemId) ?: return OpenTarget.Unavailable
        }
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
        const val FULL_TEXT_TIMEOUT_MILLIS = 15_000L

        /** Short content that was never extracted: most likely the feed only carries a summary. */
        fun needsFullText(item: FeedItemEntity): Boolean =
            item.fullTextStatus != FullTextStatus.DONE && item.textLength < FeedStore.SUMMARY_ONLY_CHARS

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
