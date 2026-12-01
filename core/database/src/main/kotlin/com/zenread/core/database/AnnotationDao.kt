package com.zenread.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface AnnotationDao {
    @Query("SELECT * FROM annotations WHERE book_id = :bookId ORDER BY position, created_at")
    fun observeForBook(bookId: Long): Flow<List<AnnotationEntity>>

    @Query("SELECT * FROM annotations ORDER BY book_id, position, created_at")
    fun observeAll(): Flow<List<AnnotationEntity>>

    /**
     * Every mark except bookmarks on a public book, with the book title, in [observeAll] order.
     * For the daily-quote widget, which used to load both whole tables and join them in Kotlin.
     */
    @Query(
        "SELECT a.id, a.book_id, b.title AS book_title, a.cfi, a.text, a.note FROM annotations a " +
            "JOIN books b ON b.id = a.book_id WHERE b.hidden = 0 AND a.type != 'BOOKMARK' " +
            "ORDER BY a.book_id, a.position, a.created_at",
    )
    suspend fun quotes(): List<AnnotationQuoteRow>

    /** Every book's title and privacy, for searching annotations by book (schema v8 work). */
    @Query("SELECT id, title, hidden FROM books")
    fun observeBookTitles(): Flow<List<BookTitleRow>>

    @Query("SELECT * FROM annotations WHERE id = :id")
    suspend fun get(id: Long): AnnotationEntity?

    @Query("SELECT * FROM annotations WHERE book_id = :bookId AND type = :type AND cfi = :cfi")
    suspend fun find(bookId: Long, type: String, cfi: String): AnnotationEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(annotation: AnnotationEntity): Long

    @Query("UPDATE annotations SET color = :color, type = :type, updated_at = :now WHERE id = :id")
    suspend fun updateStyle(id: Long, type: String, color: String, now: Long)

    @Query("UPDATE annotations SET note = :note, updated_at = :now WHERE id = :id")
    suspend fun updateNote(id: Long, note: String?, now: Long)

    /** Deletes the annotation and records a tombstone so the deletion syncs. */
    @Transaction
    suspend fun delete(id: Long) {
        val existing = get(id) ?: return
        insertTombstone(existing.tombstone())
        deleteRow(existing.id)
        pruneUnusedTags()
    }

    /** Deletes the mark on that exact range and records a tombstone so the deletion syncs. */
    @Transaction
    suspend fun delete(bookId: Long, type: String, cfi: String) {
        val existing = find(bookId, type, cfi) ?: return
        insertTombstone(existing.tombstone())
        deleteRow(existing.id)
        pruneUnusedTags()
    }

    @Query("DELETE FROM annotations WHERE id = :id")
    suspend fun deleteRow(id: Long)

    /** Same as [TagDao.pruneUnused]: a tag disappears with the last annotation carrying it. */
    @Query("DELETE FROM tags WHERE name NOT IN (SELECT tag FROM annotation_tags)")
    suspend fun pruneUnusedTags()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTombstone(tombstone: SyncTombstoneEntity)
}

private fun AnnotationEntity.tombstone() =
    SyncTombstoneEntity(SyncTombstoneEntity.KIND_ANNOTATION, uuid, System.currentTimeMillis())
