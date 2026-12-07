// Table layout informed by Capy Reader (https://github.com/jocmp/capyreader, GPL-3.0) at 7639ad30:
// capy/src/main/sqldelight/com/jocmp/capy/db/{feeds,articles,taggings}.sq (feeds keyed by URL,
// per-feed conditional-GET validators, folders as a many-to-many "tagging"), and Twine
// (https://github.com/msasikanth/twine, GPL-3.0): Post / FeedGroupFeed / PostSearchFTS. Rewritten for
// Room; no SQL was copied.
package com.zenread.data.feeds.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A subscription (docs/feeds.md §4, §5.3). [url] is the full feed address (RSSHub routes are
 * stored resolved, §4.2). [updatedAt] is the sync clock of the `feed` record (docs/feeds.md §11):
 * it changes on subscribe, rename, the full-text switch and folder membership, never on refresh.
 */
@Entity(tableName = "feeds", indices = [Index(value = ["url"], unique = true)])
data class FeedEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Reserved for remote accounts (docs/feeds.md §12, phase 4); always [LOCAL_ACCOUNT] for now. */
    @ColumnInfo(name = "account_id", defaultValue = LOCAL_ACCOUNT) val accountId: String = LOCAL_ACCOUNT,
    val url: String,
    val title: String,
    @ColumnInfo(name = "site_url") val siteUrl: String? = null,
    @ColumnInfo(name = "icon_url") val iconUrl: String? = null,
    val etag: String? = null,
    @ColumnInfo(name = "last_modified") val lastModified: String? = null,
    /** 「抓取全文」: new items are queued for [com.zenread.data.feeds.extract.ArticleExtractor] on Wi-Fi. */
    @ColumnInfo(name = "full_text", defaultValue = "0") val fullText: Boolean = false,
    /** One-line AI summaries for this feed (docs/feeds.md §10). Stored only; nothing generates them yet. */
    @ColumnInfo(name = "ai_summary", defaultValue = "0") val aiSummary: Boolean = false,
    /** The feed looks summary-only (median text of the latest 10 items < 500 chars, docs/feeds.md §5.3). */
    @ColumnInfo(name = "suggest_full_text", defaultValue = "0") val suggestFullText: Boolean = false,
    @ColumnInfo(name = "last_error") val lastError: String? = null,
    /** Consecutive failed refreshes; 0 after a success. */
    @ColumnInfo(name = "error_count", defaultValue = "0") val errorCount: Int = 0,
    /** When the current run of failures began; null while the feed works. */
    @ColumnInfo(name = "error_since") val errorSince: Long? = null,
    /** Last refresh attempt that reached the server (200, 304 or an HTTP error). */
    @ColumnInfo(name = "last_fetched_at") val lastFetchedAt: Long? = null,
    /** Last time the feed body was parsed (a 200); items absent from it may be cleaned up. */
    @ColumnInfo(name = "last_parsed_at") val lastParsedAt: Long? = null,
    /** Not before this time (Retry-After / backoff); 0 = whenever the schedule says. */
    @ColumnInfo(name = "next_fetch_at", defaultValue = "0") val nextFetchAt: Long = 0,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
) {
    companion object {
        const val LOCAL_ACCOUNT = "local"
    }
}

/** A folder (docs/feeds.md §4.3). [uuid] is the `feedfolder` sync id; [updatedAt] its clock. */
@Entity(tableName = "feed_folders", indices = [Index(value = ["uuid"], unique = true)])
data class FeedFolderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uuid: String,
    val name: String,
    @ColumnInfo(name = "sort_order", defaultValue = "0") val sortOrder: Int = 0,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** A feed can sit in several folders (docs/feeds.md §4.3). */
@Entity(
    tableName = "feed_folder_links",
    primaryKeys = ["feed_id", "folder_id"],
    foreignKeys = [
        ForeignKey(entity = FeedEntity::class, parentColumns = ["id"], childColumns = ["feed_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = FeedFolderEntity::class, parentColumns = ["id"], childColumns = ["folder_id"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("folder_id")],
)
data class FeedFolderLinkEntity(
    @ColumnInfo(name = "feed_id") val feedId: Long,
    @ColumnInfo(name = "folder_id") val folderId: Long,
)

/**
 * One article of a feed. [guid] is [com.zenread.data.feeds.parser.ParsedItem.id], unique per feed.
 * Read state, the saved book and AI summaries are local and never synced (docs/feeds.md §11).
 */
@Entity(
    tableName = "feed_items",
    foreignKeys = [
        ForeignKey(entity = FeedEntity::class, parentColumns = ["id"], childColumns = ["feed_id"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [
        Index(value = ["feed_id", "guid"], unique = true),
        Index(value = ["feed_id", "published_at"]),
        Index(value = ["seen_at", "published_at"]),
        Index(value = ["saved_book_id"]),
    ],
)
data class FeedItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "feed_id") val feedId: Long,
    val guid: String,
    val url: String?,
    val title: String,
    val author: String?,
    /** Plain text, at most 500 chars. */
    val summary: String?,
    /** The feed's HTML, or the extracted article once [fullTextStatus] is [FullTextStatus.DONE]. */
    @ColumnInfo(name = "content_html") val contentHtml: String?,
    @ColumnInfo(name = "image_url") val imageUrl: String?,
    @ColumnInfo(name = "published_at") val publishedAt: Long,
    /** False when [publishedAt] is the fetch time (no usable date in the feed). */
    @ColumnInfo(name = "published_at_from_feed") val publishedAtFromFeed: Boolean,
    @ColumnInfo(name = "fetched_at") val fetchedAt: Long,
    /** The last parse that still listed this item ([FeedEntity.lastParsedAt] of that refresh). */
    @ColumnInfo(name = "last_present_at", defaultValue = "0") val lastPresentAt: Long = 0,
    /** Length of the plain text of [contentHtml] (or [summary]); used for the summary-only check. */
    @ColumnInfo(name = "text_length", defaultValue = "0") val textLength: Int = 0,
    /** When it was marked read; null = unread. */
    @ColumnInfo(name = "seen_at") val seenAt: Long? = null,
    /** The book in the main database once saved to the shelf; such items are never cleaned up. */
    @ColumnInfo(name = "saved_book_id") val savedBookId: Long? = null,
    @ColumnInfo(name = "full_text_status", defaultValue = "0") val fullTextStatus: Int = FullTextStatus.NONE,
    @ColumnInfo(name = "ai_summary") val aiSummary: String? = null,
)

/** Values of [FeedItemEntity.fullTextStatus]. */
object FullTextStatus {
    const val NONE = 0
    /** Waiting for extraction on Wi-Fi. */
    const val PENDING = 1
    const val DONE = 2
    /** Extraction failed; the feed's own content is kept. */
    const val FAILED = 3
}

/** Local deletions to sync (docs/feeds.md §11), like `sync_tombstones` in the main database. */
@Entity(tableName = "feed_tombstones", primaryKeys = ["kind", "sync_id"])
data class FeedTombstoneEntity(
    val kind: String,
    @ColumnInfo(name = "sync_id") val syncId: String,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long,
)
