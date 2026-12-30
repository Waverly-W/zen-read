package com.zenread.core.database

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

/** Moving a book to a new file (`BookMover` in `data:library`). Call the writes inside a transaction. */
@Dao
interface BookReplacementDao {
    @Query("SELECT * FROM book_replacements")
    suspend fun all(): List<BookReplacementEntity>

    @Upsert
    suspend fun upsert(replacement: BookReplacementEntity)

    @Query("SELECT * FROM annotations WHERE book_id = :bookId")
    suspend fun annotations(bookId: Long): List<AnnotationEntity>

    /** Out of the way of the final values: a book's marks are unique by range. */
    @Query("UPDATE annotations SET book_id = :to, cfi = 'moving:' || uuid WHERE book_id = :from")
    suspend fun parkAnnotations(from: Long, to: Long)

    @Query("UPDATE reading_sessions SET book_id = :to WHERE book_id = :from")
    suspend fun moveSessions(from: Long, to: Long)

    /** A book is finished once; the target's own finish stays. */
    @Query("UPDATE OR IGNORE book_finishes SET book_id = :to WHERE book_id = :from")
    suspend fun moveFinish(from: Long, to: Long)
}
