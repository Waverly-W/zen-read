package com.zenread.core.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Saved web articles (`articles`, schema v11). Deleting a row here writes no tombstone: an
 * article goes away with its book, and [BookDao.delete] records the book's tombstone.
 */
@Dao
interface ArticleDao {
    /** Inserts the row, or replaces the one with the same book id. */
    @Upsert
    suspend fun upsert(article: ArticleEntity)

    /** [url] must already be normalized. */
    @Query("SELECT * FROM articles WHERE url = :url LIMIT 1")
    suspend fun findByUrl(url: String): ArticleEntity?

    @Query("SELECT * FROM articles WHERE book_id = :bookId")
    suspend fun get(bookId: Long): ArticleEntity?

    /** Newest saved first. */
    @Query("SELECT * FROM articles ORDER BY saved_at DESC")
    fun observeAll(): Flow<List<ArticleEntity>>

    @Query("DELETE FROM articles WHERE book_id = :bookId")
    suspend fun delete(bookId: Long)
}
