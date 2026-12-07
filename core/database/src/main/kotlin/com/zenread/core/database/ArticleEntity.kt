package com.zenread.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A web article saved to the library (docs/feeds.md §6.2). The article itself is an ordinary
 * EPUB book in `books`; this row only marks it as an article and keeps where it came from.
 * Deleted with the book. Added in schema v11.
 */
@Entity(
    tableName = "articles",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["book_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["url"], unique = true)],
)
data class ArticleEntity(
    @PrimaryKey @ColumnInfo(name = "book_id") val bookId: Long,
    /** The normalized URL (docs/feeds.md §6.3); one article per URL. */
    val url: String,
    @ColumnInfo(name = "site_name") val siteName: String,
    /** The feed the article came from; null when saved from a shared link. */
    @ColumnInfo(name = "feed_url") val feedUrl: String? = null,
    /** When the site published it, if known. */
    @ColumnInfo(name = "published_at") val publishedAt: Long? = null,
    @ColumnInfo(name = "saved_at") val savedAt: Long,
    /** The row's clock (for the future `article` sync record). */
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
