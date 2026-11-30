package com.zenread.core.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Per-book comic reader settings (`comic_book_settings`, schema v7). */
@Dao
interface ComicBookSettingsDao {
    /** The book's row, or null while it has no settings of its own. */
    @Query("SELECT * FROM comic_book_settings WHERE book_id = :bookId")
    fun observe(bookId: Long): Flow<ComicBookSettingsEntity?>

    @Query("SELECT * FROM comic_book_settings WHERE book_id = :bookId")
    suspend fun get(bookId: Long): ComicBookSettingsEntity?

    @Upsert
    suspend fun upsert(settings: ComicBookSettingsEntity)

    @Query("DELETE FROM comic_book_settings WHERE book_id = :bookId")
    suspend fun delete(bookId: Long)

    /**
     * Reads the book's row and writes what [transform] returns, in one transaction; nothing
     * is written when it returns null.
     */
    @Transaction
    suspend fun update(bookId: Long, transform: (ComicBookSettingsEntity?) -> ComicBookSettingsEntity?) {
        transform(get(bookId))?.let { upsert(it) }
    }
}
