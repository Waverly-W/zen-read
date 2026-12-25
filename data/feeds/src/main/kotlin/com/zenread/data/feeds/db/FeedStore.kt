// Item merge rules follow Capy Reader's `articles.sq` `create` upsert and `ArticleRecords`
// (https://github.com/jocmp/capyreader, GPL-3.0, 7639ad30): an item is keyed by feed + id, its
// content is replaced by newer copies while read state survives. Rewritten for Room.
package com.zenread.data.feeds.db

import androidx.room.PooledConnection
import androidx.room.TransactionScope
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.zenread.data.feeds.db.FeedsDatabase.Companion.FTS_TABLE
import com.zenread.data.feeds.parser.ParsedItem
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Outcome of merging one parse into `feed_items`. */
data class ItemMerge(val inserted: List<Long>, val updated: Int)

/**
 * Writes Room's DAO cannot express alone: transactions on the bundled driver, the FTS5 index,
 * and merging parsed items into stored ones.
 */
@Singleton
class FeedStore @Inject constructor(val db: FeedsDatabase) {
    val dao: FeedsDao get() = db.feeds()

    suspend fun <T> transaction(block: suspend TransactionScope<T>.() -> T): T =
        db.useWriterConnection { it.immediateTransaction(block) }

    /**
     * Merges [items] (one parse of feed [feedId]) into the database:
     * - new guids are inserted unread (queued for extraction when [queueFullText]);
     * - known guids get the new content, but keep their read state, saved book, AI summary and an
     *   extracted article; their date is kept when the new one is only the fetch time
     *   ([ParsedItem.publishedAtFromFeed] false), so undated items do not jump to the top;
     * - every listed item is stamped [now] in `last_present_at`, which protects it from cleanup.
     */
    suspend fun mergeItems(feedId: Long, items: List<ParsedItem>, now: Long, queueFullText: Boolean): ItemMerge {
        if (items.isEmpty()) return ItemMerge(emptyList(), 0)
        val fts = db.hasFts()
        return transaction {
            val stored = HashMap<String, StoredItem>()
            items.map { it.id }.chunked(CHUNK).forEach { guids -> dao.storedItems(feedId, guids).forEach { stored[it.guid] = it } }
            val inserted = mutableListOf<Long>()
            var updated = 0
            for (item in items) {
                val old = stored[item.id]
                // Parses the article's HTML; most items of a refresh are stored already and unchanged.
                val text by lazy(LazyThreadSafetyMode.NONE) { FeedSearchText.plainText(item.contentHtml ?: item.summary) }
                if (old == null) {
                    val id = dao.insertItem(
                        FeedItemEntity(
                            feedId = feedId,
                            guid = item.id,
                            url = item.url,
                            title = item.title,
                            author = item.author,
                            summary = item.summary,
                            contentHtml = item.contentHtml,
                            imageUrl = item.imageUrl,
                            publishedAt = item.publishedAt,
                            publishedAtFromFeed = item.publishedAtFromFeed,
                            fetchedAt = now,
                            lastPresentAt = now,
                            textLength = text.length,
                            fullTextStatus = if (queueFullText && item.url != null) FullTextStatus.PENDING else FullTextStatus.NONE,
                        ),
                    )
                    inserted += id
                    if (fts) index(id, item.title, text, replace = false)
                    continue
                }
                val keepExtracted = old.fullTextStatus == FullTextStatus.DONE
                val contentHtml = if (keepExtracted) old.contentHtml else item.contentHtml
                val publishedAt = if (item.publishedAtFromFeed) item.publishedAt else old.publishedAt
                val fromFeed = item.publishedAtFromFeed || old.publishedAtFromFeed
                val changed = old.url != item.url || old.title != item.title || old.author != item.author ||
                    old.summary != item.summary || old.contentHtml != contentHtml || old.imageUrl != item.imageUrl ||
                    old.publishedAt != publishedAt || old.publishedAtFromFeed != fromFeed
                if (!changed) continue
                dao.updateItemContent(
                    id = old.id,
                    url = item.url,
                    title = item.title,
                    author = item.author,
                    summary = item.summary,
                    contentHtml = contentHtml,
                    imageUrl = item.imageUrl,
                    publishedAt = publishedAt,
                    publishedAtFromFeed = fromFeed,
                    textLength = if (keepExtracted) old.textLength else text.length,
                )
                updated++
                if (fts && (old.title != item.title || old.contentHtml != contentHtml)) {
                    index(old.id, item.title, if (keepExtracted) FeedSearchText.plainText(contentHtml) else text, replace = true)
                }
            }
            items.map { it.id }.chunked(CHUNK).forEach { dao.markPresent(feedId, it, now) }
            ItemMerge(inserted, updated)
        }
    }

    /**
     * Sets [FeedEntity.suggestFullText] (docs/feeds.md §5.3): the median plain-text length of the
     * newest [SUMMARY_SAMPLE] items is under [SUMMARY_ONLY_CHARS]. Off while full text is on.
     */
    suspend fun updateFullTextSuggestion(feedId: Long) {
        val feed = dao.feed(feedId) ?: return
        val suggest = !feed.fullText && isSummaryOnly(dao.latestTextLengths(feedId, SUMMARY_SAMPLE))
        if (suggest != feed.suggestFullText) dao.setSuggestFullText(feedId, suggest)
    }

    /** Replaces an item's content with an extracted article (docs/feeds.md §7) and re-indexes it. */
    suspend fun saveFullText(itemId: Long, html: String) {
        val fts = db.hasFts()
        val text = withContext(Dispatchers.Default) { FeedSearchText.plainText(html) }
        transaction {
            val item = dao.item(itemId) ?: return@transaction
            dao.saveFullText(itemId, html, text.length)
            if (fts) index(itemId, item.title, text, replace = true)
        }
    }

    /**
     * Ids of items matching [query] (every term, docs/feeds.md §7), best match first, or null when
     * FTS5 is unavailable or the query has no searchable terms.
     */
    suspend fun ftsSearch(query: String, limit: Int): List<Long>? {
        if (!db.hasFts()) return null
        val match = FeedSearchText.ftsQuery(query) ?: return emptyList()
        return dao.ftsIds(
            androidx.room.RoomRawQuery(
                "SELECT rowid FROM $FTS_TABLE WHERE $FTS_TABLE MATCH ? ORDER BY bm25($FTS_TABLE) LIMIT ?",
            ) { statement ->
                statement.bindText(1, match)
                statement.bindLong(2, limit.toLong())
            },
        )
    }

    private suspend fun PooledConnection.index(id: Long, title: String, text: String, replace: Boolean) {
        if (replace) usePrepared("DELETE FROM $FTS_TABLE WHERE rowid = ?") { it.bindLong(1, id); it.step() }
        usePrepared("INSERT INTO $FTS_TABLE (rowid, terms) VALUES (?, ?)") {
            it.bindLong(1, id)
            it.bindText(2, FeedSearchText.indexTerms(title + "\n" + text))
            it.step()
        }
    }

    companion object {
        private const val CHUNK = 500
        const val SUMMARY_SAMPLE = 10
        const val SUMMARY_ONLY_CHARS = 500

        /** Median of [lengths] below [SUMMARY_ONLY_CHARS]; false with no items. */
        fun isSummaryOnly(lengths: List<Int>): Boolean {
            if (lengths.isEmpty()) return false
            val sorted = lengths.sorted()
            val mid = sorted.size / 2
            val median = if (sorted.size % 2 == 1) sorted[mid].toDouble() else (sorted[mid - 1] + sorted[mid]) / 2.0
            return median < SUMMARY_ONLY_CHARS
        }
    }
}
