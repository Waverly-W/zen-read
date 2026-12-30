package com.zenread.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface BookDao {
    /** Recently read first, then newest imports. */
    @Query("SELECT * FROM books ORDER BY COALESCE(last_read_at, created_at) DESC")
    fun observeAll(): Flow<List<BookEntity>>

    /** [observeAll] in the same order, each book marked when it is a saved web article. */
    @Query(
        "SELECT b.*, a.book_id IS NOT NULL AS is_article, a.site_name AS article_site_name " +
            "FROM books b LEFT JOIN articles a ON a.book_id = b.id " +
            "ORDER BY COALESCE(b.last_read_at, b.created_at) DESC",
    )
    fun observeLibrary(): Flow<List<LibraryBookRow>>

    /** One book with its article mark, as [observeLibrary] has it. */
    @Query(
        "SELECT b.*, a.book_id IS NOT NULL AS is_article, a.site_name AS article_site_name " +
            "FROM books b LEFT JOIN articles a ON a.book_id = b.id WHERE b.id = :id",
    )
    suspend fun getLibraryRow(id: Long): LibraryBookRow?

    @Query("SELECT * FROM books WHERE id = :id")
    suspend fun get(id: Long): BookEntity?

    /** The most recently read public book, or null when none was opened yet. */
    @Query("SELECT * FROM books WHERE last_read_at IS NOT NULL AND hidden = 0 ORDER BY last_read_at DESC LIMIT 1")
    suspend fun lastReadPublic(): BookEntity?

    @Query("SELECT * FROM books WHERE id = :id")
    fun observe(id: Long): Flow<BookEntity?>

    /** At most [MAX_BOUND_IDS] ids. */
    @Query("SELECT * FROM books WHERE id IN (:ids)")
    suspend fun getAll(ids: List<Long>): List<BookEntity>

    @Query("SELECT * FROM books WHERE file_hash = :hash LIMIT 1")
    suspend fun findByHash(hash: String): BookEntity?

    @Query("SELECT * FROM books WHERE file_hash = :hash LIMIT 1")
    fun observeByHash(hash: String): Flow<BookEntity?>

    @Query("SELECT * FROM books WHERE format = :format")
    suspend fun byFormat(format: String): List<BookEntity>

    /**
     * Inserts [book], made from the book [sourceId], with that book's author, folder and private
     * mark as they are at this moment, so a private book never gets a public copy. Returns the id
     * (of the row already there if the same file was), or null when the source is gone.
     */
    @Transaction
    suspend fun insertDerived(book: BookEntity, sourceId: Long): Long? {
        val source = get(sourceId) ?: return null
        val now = System.currentTimeMillis()
        findByHash(book.fileHash)?.let { existing ->
            if (source.hidden && !existing.hidden) setHidden(listOf(existing.id), true, now)
            return existing.id
        }
        return insert(
            book.copy(
                author = source.author,
                groupUuid = source.groupUuid,
                groupUpdatedAt = if (source.groupUuid != null) now else 0,
                hidden = source.hidden,
                hiddenUpdatedAt = if (source.hidden) now else 0,
            ),
        )
    }

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(book: BookEntity): Long

    @Query(
        "SELECT COALESCE(SUM(CASE WHEN mode = 'LISTEN' THEN 0 ELSE ended_at - started_at END), 0) AS readMs, " +
            "COALESCE(SUM(CASE WHEN mode = 'LISTEN' THEN ended_at - started_at ELSE 0 END), 0) AS listenMs, " +
            "MIN(started_at) AS firstReadAt, " +
            "(SELECT finished_at FROM book_finishes WHERE book_id = :id) AS finishedAt " +
            "FROM reading_sessions WHERE book_id = :id",
    )
    fun observeReadingSummary(id: Long): Flow<BookReadingSummaryRow>

    /** Makes books private or public again; at most [MAX_BOUND_IDS], [setHiddenAll] takes any number. */
    @Query("UPDATE books SET hidden = :hidden, hidden_updated_at = :now WHERE id IN (:ids)")
    suspend fun setHidden(ids: List<Long>, hidden: Boolean, now: Long): Int

    /** [setHidden] for any number of books in one transaction. Returns how many there were. */
    @Transaction
    suspend fun setHiddenAll(ids: List<Long>, hidden: Boolean, now: Long): Int =
        ids.chunked(MAX_BOUND_IDS).sumOf { setHidden(it, hidden, now) }

    /** Edits the title and author; bumps the row's sync clock. */
    @Query("UPDATE books SET title = :title, author = :author, updated_at = :now WHERE id = :id")
    suspend fun updateMetadata(id: Long, title: String, author: String, now: Long)

    @Query(
        "UPDATE books SET last_location = :location, progress = :progress, last_read_at = :readAt " +
            "WHERE id = :id",
    )
    suspend fun updateProgress(id: Long, location: String, progress: Float, readAt: Long)

    /**
     * Deletes the book (its annotations cascade) and records a tombstone keyed by the file
     * hash so the deletion syncs. Annotations get no tombstones: they stay in the cloud and
     * come back if the same file is imported again.
     */
    @Transaction
    suspend fun delete(id: Long) {
        val existing = get(id) ?: return
        insertTombstone(
            SyncTombstoneEntity(SyncTombstoneEntity.KIND_BOOK, existing.fileHash, System.currentTimeMillis()),
        )
        deleteRow(id)
    }

    /**
     * [delete] for any number of books in one transaction: the same tombstones, one update for
     * whoever observes the books. Returns the deleted rows, whose files are left to the caller.
     */
    @Transaction
    suspend fun deleteAll(ids: List<Long>, now: Long): List<BookEntity> {
        val books = ids.chunked(MAX_BOUND_IDS).flatMap { getAll(it) }
        insertTombstones(books.map { SyncTombstoneEntity(SyncTombstoneEntity.KIND_BOOK, it.fileHash, now) })
        books.chunked(MAX_BOUND_IDS).forEach { some -> deleteRows(some.map { it.id }) }
        return books
    }

    @Query("DELETE FROM books WHERE id = :id")
    suspend fun deleteRow(id: Long)

    @Query("DELETE FROM books WHERE id IN (:ids)")
    suspend fun deleteRows(ids: List<Long>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTombstone(tombstone: SyncTombstoneEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTombstones(tombstones: List<SyncTombstoneEntity>)
}

/** Ids one statement may take: SQLite before Android 12 allows 999 bound values in all. */
internal const val MAX_BOUND_IDS = 900
