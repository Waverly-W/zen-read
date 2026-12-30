package com.zenread.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * The file [oldHash] of a book was replaced by [newHash]: the chapters of a TXT were redone
 * (docs/txt-chapters.md §5). The text is the same, so with the two layouts any position in the old
 * file can be turned into one in the new file, also one that arrives later from another device.
 * Synced; [updatedAt] is its clock. Kept for good, like a tombstone. Added in schema v13.
 */
@Entity(tableName = "book_replacements")
data class BookReplacementEntity(
    @PrimaryKey @ColumnInfo(name = "old_hash") val oldHash: String,
    @ColumnInfo(name = "new_hash") val newHash: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    /** How the lines of the text are spread over the files of the old and the new EPUB. */
    @ColumnInfo(name = "old_layout") val oldLayout: String,
    @ColumnInfo(name = "new_layout") val newLayout: String,
)
