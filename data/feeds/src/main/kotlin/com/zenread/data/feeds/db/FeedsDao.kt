package com.zenread.data.feeds.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomRawQuery
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** A list row: an item without its HTML, with its feed's title and icon. */
data class FeedItemRow(
    val id: Long,
    @ColumnInfo(name = "feed_id") val feedId: Long,
    @ColumnInfo(name = "feed_title") val feedTitle: String,
    @ColumnInfo(name = "feed_icon_url") val feedIconUrl: String?,
    val url: String?,
    val title: String,
    val author: String?,
    val summary: String?,
    @ColumnInfo(name = "image_url") val imageUrl: String?,
    @ColumnInfo(name = "published_at") val publishedAt: Long,
    @ColumnInfo(name = "seen_at") val seenAt: Long?,
    @ColumnInfo(name = "saved_book_id") val savedBookId: Long?,
    @ColumnInfo(name = "full_text_status") val fullTextStatus: Int,
    @ColumnInfo(name = "ai_summary") val aiSummary: String?,
)

data class FeedCount(
    @ColumnInfo(name = "feed_id") val feedId: Long,
    val count: Int,
)

/** What a refresh needs to merge an item with the stored one. */
data class StoredItem(
    val id: Long,
    val guid: String,
    val url: String?,
    val title: String,
    val author: String?,
    val summary: String?,
    @ColumnInfo(name = "content_html") val contentHtml: String?,
    @ColumnInfo(name = "image_url") val imageUrl: String?,
    @ColumnInfo(name = "published_at") val publishedAt: Long,
    @ColumnInfo(name = "published_at_from_feed") val publishedAtFromFeed: Boolean,
    @ColumnInfo(name = "full_text_status") val fullTextStatus: Int,
    @ColumnInfo(name = "text_length") val textLength: Int,
)

data class PendingFullText(
    val id: Long,
    val url: String,
    @ColumnInfo(name = "text_length") val textLength: Int,
)

private const val ROW_COLUMNS =
    "i.id, i.feed_id, f.title AS feed_title, f.icon_url AS feed_icon_url, i.url, i.title, i.author, i.summary, " +
        "i.image_url, i.published_at, i.seen_at, i.saved_book_id, i.full_text_status, i.ai_summary"

private const val IN_FOLDER =
    "(:folderId IS NULL OR i.feed_id IN (SELECT l.feed_id FROM feed_folder_links l WHERE l.folder_id = :folderId))"

/** Feed / folder scope of the bulk "mark read" queries. */
private const val SCOPE = "(:feedId IS NULL OR i.feed_id = :feedId) AND $IN_FOLDER"

/** The page after an item, newest first. */
private const val PAGE =
    "(:beforePublishedAt IS NULL OR i.published_at < :beforePublishedAt " +
        "OR (i.published_at = :beforePublishedAt AND i.id < :beforeId)) " +
        "ORDER BY i.published_at DESC, i.id DESC LIMIT :limit"

@Dao
interface FeedsDao {
    // ---- feeds ----

    @Query("SELECT * FROM feeds ORDER BY title COLLATE NOCASE, id")
    fun observeFeeds(): Flow<List<FeedEntity>>

    @Query("SELECT * FROM feeds ORDER BY id")
    suspend fun feeds(): List<FeedEntity>

    @Query("SELECT * FROM feeds WHERE id = :id")
    suspend fun feed(id: Long): FeedEntity?

    @Query("SELECT * FROM feeds WHERE id = :id")
    fun observeFeed(id: Long): Flow<FeedEntity?>

    @Query("SELECT * FROM feeds WHERE url = :url")
    suspend fun feedByUrl(url: String): FeedEntity?

    @Query("SELECT COUNT(*) FROM feeds")
    fun observeFeedCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertFeed(feed: FeedEntity): Long

    @Update
    suspend fun updateFeed(feed: FeedEntity)

    @Query("DELETE FROM feeds WHERE id = :id")
    suspend fun deleteFeed(id: Long)

    @Query("UPDATE feeds SET title = :title, updated_at = :now WHERE id = :id")
    suspend fun renameFeed(id: Long, title: String, now: Long)

    @Query("UPDATE feeds SET full_text = :enabled, updated_at = :now WHERE id = :id")
    suspend fun setFullText(id: Long, enabled: Boolean, now: Long)

    @Query("UPDATE feeds SET ai_summary = :enabled WHERE id = :id")
    suspend fun setAiSummary(id: Long, enabled: Boolean)

    @Query("UPDATE feeds SET updated_at = :now WHERE id = :id")
    suspend fun touchFeed(id: Long, now: Long)

    @Query("UPDATE feeds SET suggest_full_text = :suggest WHERE id = :id")
    suspend fun setSuggestFullText(id: Long, suggest: Boolean)

    /** A 304. Targeted updates so a refresh never overwrites a rename made meanwhile. */
    @Query(
        "UPDATE feeds SET etag = :etag, last_modified = :lastModified, last_fetched_at = :now, next_fetch_at = 0, " +
            "error_count = 0, error_since = NULL, last_error = NULL WHERE id = :id",
    )
    suspend fun recordNotModified(id: Long, etag: String?, lastModified: String?, now: Long)

    /** A parsed 200: validators, and site / icon / title only where the feed had none. */
    @Query(
        "UPDATE feeds SET etag = :etag, last_modified = :lastModified, last_fetched_at = :now, last_parsed_at = :now, " +
            "next_fetch_at = 0, error_count = 0, error_since = NULL, last_error = NULL, " +
            "site_url = COALESCE(site_url, :siteUrl), icon_url = COALESCE(icon_url, :iconUrl), " +
            "title = CASE WHEN TRIM(title) = '' AND :title IS NOT NULL THEN :title ELSE title END WHERE id = :id",
    )
    suspend fun recordParsed(id: Long, etag: String?, lastModified: String?, now: Long, siteUrl: String?, iconUrl: String?, title: String?)

    @Query(
        "UPDATE feeds SET last_error = :error, error_count = error_count + 1, error_since = COALESCE(error_since, :now), " +
            "last_fetched_at = :now, next_fetch_at = :nextFetchAt WHERE id = :id",
    )
    suspend fun recordFailure(id: Long, error: String, now: Long, nextFetchAt: Long)

    // ---- folders ----

    @Query("SELECT * FROM feed_folders ORDER BY sort_order, name COLLATE NOCASE, id")
    fun observeFolders(): Flow<List<FeedFolderEntity>>

    @Query("SELECT * FROM feed_folders ORDER BY sort_order, name COLLATE NOCASE, id")
    suspend fun folders(): List<FeedFolderEntity>

    @Query("SELECT * FROM feed_folders WHERE id = :id")
    suspend fun folder(id: Long): FeedFolderEntity?

    @Query("SELECT * FROM feed_folders WHERE uuid = :uuid")
    suspend fun folderByUuid(uuid: String): FeedFolderEntity?

    @Query("SELECT * FROM feed_folders WHERE name = :name ORDER BY id LIMIT 1")
    suspend fun folderByName(name: String): FeedFolderEntity?

    @Query("SELECT COALESCE(MAX(sort_order), -1) + 1 FROM feed_folders")
    suspend fun nextFolderOrder(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertFolder(folder: FeedFolderEntity): Long

    @Update
    suspend fun updateFolder(folder: FeedFolderEntity)

    @Query("DELETE FROM feed_folders WHERE id = :id")
    suspend fun deleteFolder(id: Long)

    @Query("SELECT * FROM feed_folder_links")
    fun observeLinks(): Flow<List<FeedFolderLinkEntity>>

    @Query("SELECT * FROM feed_folder_links")
    suspend fun links(): List<FeedFolderLinkEntity>

    @Query("SELECT folder_id FROM feed_folder_links WHERE feed_id = :feedId")
    suspend fun folderIdsOf(feedId: Long): List<Long>

    @Query("SELECT feed_id FROM feed_folder_links WHERE folder_id = :folderId")
    suspend fun feedIdsIn(folderId: Long): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLinks(links: List<FeedFolderLinkEntity>)

    @Query("DELETE FROM feed_folder_links WHERE feed_id = :feedId")
    suspend fun clearLinks(feedId: Long)

    @Query("DELETE FROM feed_folder_links WHERE feed_id = :feedId AND folder_id = :folderId")
    suspend fun deleteLink(feedId: Long, folderId: Long)

    // ---- items: lists ----

    /**
     * Newest first. Keyset paging: pass the last row's `publishedAt` / `id` as [beforePublishedAt] /
     * [beforeId] for the next page, or grow [limit] (the Flow re-runs on every change either way).
     *
     * One query per list rather than one with optional filters: SQLite picks its index from the text
     * of a query, so `:unseen AND seen_at IS NULL OR …` read and sorted every item for each page.
     */
    @Query("SELECT $ROW_COLUMNS FROM feed_items i JOIN feeds f ON f.id = i.feed_id WHERE i.seen_at IS NULL AND $IN_FOLDER AND $PAGE")
    fun observeUnseen(folderId: Long?, beforePublishedAt: Long?, beforeId: Long, limit: Int): Flow<List<FeedItemRow>>

    /** The read items, as [observeUnseen]. */
    @Query("SELECT $ROW_COLUMNS FROM feed_items i JOIN feeds f ON f.id = i.feed_id WHERE i.seen_at IS NOT NULL AND $IN_FOLDER AND $PAGE")
    fun observeSeen(folderId: Long?, beforePublishedAt: Long?, beforeId: Long, limit: Int): Flow<List<FeedItemRow>>

    /** One feed's unread ([unseen]) or read items, as [observeUnseen]. */
    @Query(
        "SELECT $ROW_COLUMNS FROM feed_items i JOIN feeds f ON f.id = i.feed_id " +
            "WHERE i.feed_id = :feedId AND (i.seen_at IS NULL) = :unseen AND $IN_FOLDER AND $PAGE",
    )
    fun observeItemsOf(
        feedId: Long,
        unseen: Boolean,
        folderId: Long?,
        beforePublishedAt: Long?,
        beforeId: Long,
        limit: Int,
    ): Flow<List<FeedItemRow>>

    @Query("SELECT * FROM feed_items WHERE id = :id")
    suspend fun item(id: Long): FeedItemEntity?

    @Query("SELECT * FROM feed_items WHERE id = :id")
    fun observeItem(id: Long): Flow<FeedItemEntity?>

    @Query("SELECT feed_id, COUNT(*) AS count FROM feed_items WHERE seen_at IS NULL GROUP BY feed_id")
    fun observeUnreadCounts(): Flow<List<FeedCount>>

    /** Whether an unread item was stored after [since] (its first fetch; `fetched_at` is never updated). */
    @Query("SELECT EXISTS(SELECT 1 FROM feed_items WHERE seen_at IS NULL AND fetched_at > :since)")
    fun observeHasUnreadSince(since: Long): Flow<Boolean>

    @Query("SELECT $ROW_COLUMNS FROM feed_items i JOIN feeds f ON f.id = i.feed_id WHERE i.id IN (:ids)")
    suspend fun rows(ids: List<Long>): List<FeedItemRow>

    /** Fallback search when FTS5 is unavailable: substring match on title and summary. */
    @Query(
        "SELECT $ROW_COLUMNS FROM feed_items i JOIN feeds f ON f.id = i.feed_id " +
            "WHERE i.title LIKE '%' || :text || '%' OR i.summary LIKE '%' || :text || '%' " +
            "ORDER BY i.published_at DESC, i.id DESC LIMIT :limit",
    )
    suspend fun searchLike(text: String, limit: Int): List<FeedItemRow>

    @RawQuery
    suspend fun ftsIds(query: RoomRawQuery): List<Long>

    // ---- items: read state ----

    @Query("UPDATE feed_items SET seen_at = :now WHERE id IN (:ids) AND seen_at IS NULL")
    suspend fun markSeen(ids: List<Long>, now: Long): Int

    @Query("UPDATE feed_items SET seen_at = NULL WHERE id IN (:ids)")
    suspend fun markUnseen(ids: List<Long>): Int

    @Query(
        "UPDATE feed_items SET seen_at = :now WHERE id IN (SELECT i.id FROM feed_items i WHERE i.seen_at IS NULL AND $SCOPE " +
            "AND (i.published_at > :publishedAt OR (i.published_at = :publishedAt AND i.id > :itemId)))",
    )
    suspend fun markAboveSeen(itemId: Long, publishedAt: Long, feedId: Long?, folderId: Long?, now: Long): Int

    @Query("UPDATE feed_items SET seen_at = :now WHERE id IN (SELECT i.id FROM feed_items i WHERE i.seen_at IS NULL AND $SCOPE)")
    suspend fun markAllSeen(feedId: Long?, folderId: Long?, now: Long): Int

    @Query("UPDATE feed_items SET saved_book_id = :bookId WHERE id = :itemId")
    suspend fun setSavedBook(itemId: Long, bookId: Long?)

    // ---- items: refresh ----

    @Query(
        "SELECT id, guid, url, title, author, summary, content_html, image_url, published_at, published_at_from_feed, full_text_status, text_length " +
            "FROM feed_items WHERE feed_id = :feedId AND guid IN (:guids)",
    )
    suspend fun storedItems(feedId: Long, guids: List<String>): List<StoredItem>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertItem(item: FeedItemEntity): Long

    @Query(
        "UPDATE feed_items SET url = :url, title = :title, author = :author, summary = :summary, content_html = :contentHtml, " +
            "image_url = :imageUrl, published_at = :publishedAt, published_at_from_feed = :publishedAtFromFeed, text_length = :textLength " +
            "WHERE id = :id",
    )
    suspend fun updateItemContent(
        id: Long,
        url: String?,
        title: String,
        author: String?,
        summary: String?,
        contentHtml: String?,
        imageUrl: String?,
        publishedAt: Long,
        publishedAtFromFeed: Boolean,
        textLength: Int,
    )

    @Query("UPDATE feed_items SET last_present_at = :at WHERE feed_id = :feedId AND guid IN (:guids)")
    suspend fun markPresent(feedId: Long, guids: List<String>, at: Long)

    /** Text lengths of the newest [limit] items, for the summary-only check. */
    @Query("SELECT text_length FROM feed_items WHERE feed_id = :feedId ORDER BY published_at DESC, id DESC LIMIT :limit")
    suspend fun latestTextLengths(feedId: Long, limit: Int): List<Int>

    @Query("UPDATE feed_items SET full_text_status = :status WHERE id IN (:ids)")
    suspend fun setFullTextStatus(ids: List<Long>, status: Int)

    @Query(
        "UPDATE feed_items SET full_text_status = ${FullTextStatus.PENDING} WHERE feed_id = :feedId AND seen_at IS NULL " +
            "AND url IS NOT NULL AND full_text_status = ${FullTextStatus.NONE}",
    )
    suspend fun queueUnreadForFullText(feedId: Long): Int

    @Query(
        "SELECT i.id, i.url, i.text_length FROM feed_items i JOIN feeds f ON f.id = i.feed_id " +
            "WHERE i.full_text_status = ${FullTextStatus.PENDING} AND f.full_text AND i.url IS NOT NULL " +
            "ORDER BY i.published_at DESC LIMIT :limit",
    )
    suspend fun pendingFullText(limit: Int): List<PendingFullText>

    @Query(
        "UPDATE feed_items SET content_html = :html, text_length = :textLength, full_text_status = ${FullTextStatus.DONE} WHERE id = :id",
    )
    suspend fun saveFullText(id: Long, html: String, textLength: Int)

    // ---- cleanup (docs/feeds.md §5.4) ----

    /**
     * Items that may go: not on the shelf, and not listed by the feed's latest parse (otherwise the
     * next refresh would bring them back as unread).
     */
    @Query(
        "SELECT i.id FROM feed_items i JOIN feeds f ON f.id = i.feed_id WHERE i.saved_book_id IS NULL " +
            "AND (f.last_parsed_at IS NULL OR i.last_present_at < f.last_parsed_at) " +
            "AND ((i.seen_at IS NOT NULL AND i.seen_at < :seenBefore) OR (i.seen_at IS NULL AND i.published_at < :unseenBefore))",
    )
    suspend fun expiredItems(seenBefore: Long, unseenBefore: Long): List<Long>

    /** Per feed, the deletable items beyond the newest [keep]. */
    @Query(
        "SELECT id FROM (SELECT i.id, i.saved_book_id, i.last_present_at, f.last_parsed_at, " +
            "ROW_NUMBER() OVER (PARTITION BY i.feed_id ORDER BY i.published_at DESC, i.id DESC) AS n " +
            "FROM feed_items i JOIN feeds f ON f.id = i.feed_id) " +
            "WHERE n > :keep AND saved_book_id IS NULL AND (last_parsed_at IS NULL OR last_present_at < last_parsed_at)",
    )
    suspend fun overflowItems(keep: Int): List<Long>

    @Query("DELETE FROM feed_items WHERE id IN (:ids)")
    suspend fun deleteItems(ids: List<Long>): Int

    // ---- sync ----

    @Query("SELECT * FROM feed_tombstones")
    suspend fun tombstones(): List<FeedTombstoneEntity>

    @Query("SELECT * FROM feed_tombstones WHERE kind = :kind AND sync_id = :syncId")
    suspend fun tombstone(kind: String, syncId: String): FeedTombstoneEntity?

    @Upsert
    suspend fun upsertTombstone(tombstone: FeedTombstoneEntity)

    @Query("DELETE FROM feed_tombstones WHERE kind = :kind AND sync_id = :syncId")
    suspend fun deleteTombstone(kind: String, syncId: String)

    /** Changes whenever a synced value changes (refreshes do not touch these columns). */
    @Query(
        "SELECT (SELECT COUNT(*) || ':' || COALESCE(MAX(updated_at), 0) || ':' || COALESCE(SUM(updated_at), 0) FROM feeds) || '|' || " +
            "(SELECT COUNT(*) || ':' || COALESCE(SUM(updated_at), 0) FROM feed_folders) || '|' || " +
            "(SELECT COUNT(*) || ':' || COALESCE(SUM(deleted_at), 0) FROM feed_tombstones)",
    )
    suspend fun syncFingerprint(): String
}
