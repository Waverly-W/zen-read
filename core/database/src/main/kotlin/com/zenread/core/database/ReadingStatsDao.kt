package com.zenread.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Reading statistics (`data:stats`). These tables are not synced. */
@Dao
interface ReadingStatsDao {
    /** Inserts the stretch, or extends it when an earlier flush already wrote it. */
    @Upsert
    suspend fun upsertSession(session: ReadingSessionEntity)

    /** Records the first finish only; later ones are ignored. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFinish(finish: BookFinishEntity): Long

    @Query("SELECT EXISTS(SELECT 1 FROM book_finishes WHERE book_id = :bookId)")
    suspend fun isFinished(bookId: Long): Boolean

    @Query(
        "SELECT local_day AS day, mode, SUM(ended_at - started_at) AS durationMs, SUM(pages) AS pages " +
            "FROM reading_sessions GROUP BY local_day, mode ORDER BY local_day",
    )
    fun observeDayTotals(): Flow<List<DayModeTotalRow>>

    @Query(
        "SELECT s.book_id AS bookId, b.title AS title, b.author AS author, b.cover_path AS coverPath, " +
            "SUM(s.ended_at - s.started_at) AS totalMs, " +
            "SUM(CASE WHEN s.mode = 'LISTEN' THEN s.ended_at - s.started_at ELSE 0 END) AS listenMs, " +
            "MAX(s.ended_at) AS lastReadAt, " +
            "EXISTS(SELECT 1 FROM book_finishes f WHERE f.book_id = s.book_id) AS finished " +
            "FROM reading_sessions s INNER JOIN books b ON b.id = s.book_id WHERE b.hidden = 0 " +
            "GROUP BY s.book_id ORDER BY totalMs DESC",
    )
    fun observeBookTotals(): Flow<List<BookReadingRow>>

    /** Private books are left out of every book list and count; their time still counts. */
    @Query("SELECT COUNT(*) FROM book_finishes f INNER JOIN books b ON b.id = f.book_id WHERE b.hidden = 0")
    fun observeFinishedCount(): Flow<Int>

    @Query("SELECT COALESCE(SUM(ended_at - started_at), 0) FROM reading_sessions WHERE book_id = :bookId")
    fun observeBookTotal(bookId: Long): Flow<Long>

    @Query("SELECT * FROM reading_sessions ORDER BY started_at")
    suspend fun sessions(): List<ReadingSessionEntity>

    /** Stretches whose local day is in [fromDay]..[toDay] (epoch days), for the yearly report. */
    @Query("SELECT * FROM reading_sessions WHERE local_day BETWEEN :fromDay AND :toDay ORDER BY started_at")
    fun observeSessionsBetween(fromDay: Long, toDay: Long): Flow<List<ReadingSessionEntity>>

    /**
     * Read (not listened) stretches whose local day is in [fromDay]..[toDay], for the reading
     * pace: only the columns it needs.
     */
    @Query(
        "SELECT book_id AS bookId, pages, ended_at - started_at AS durationMs, ended_at AS endedAt " +
            "FROM reading_sessions WHERE local_day BETWEEN :fromDay AND :toDay AND mode = '" +
            ReadingSessionEntity.MODE_READ + "' AND book_id IS NOT NULL ORDER BY started_at",
    )
    fun observeReadStretchesBetween(fromDay: Long, toDay: Long): Flow<List<ReadStretchRow>>

    /** The book a saved article became, by its normalized URL; null while it is not saved. */
    @Query("SELECT book_id FROM articles WHERE url = :url LIMIT 1")
    suspend fun articleBookId(url: String): Long?

    /** Moves the preview stretches of the article at [url] to its book [bookId]. */
    @Query(
        "UPDATE reading_sessions SET book_id = :bookId, article_url = NULL " +
            "WHERE book_id IS NULL AND article_url = :url",
    )
    suspend fun attachArticleSessions(url: String, bookId: Long)

    /**
     * Moves the preview stretches of [bookId]'s article to it, for an article saved without
     * being read in the reader since (e.g. swiped to the shelf). Does nothing for other books.
     */
    @Query(
        "UPDATE reading_sessions SET book_id = :bookId, article_url = NULL WHERE book_id IS NULL " +
            "AND article_url = (SELECT url FROM articles WHERE book_id = :bookId)",
    )
    suspend fun attachArticleSessions(bookId: Long)

    /** Every finished book, in the order it was finished. */
    @Query(
        "SELECT f.book_id AS bookId, b.title AS title, b.author AS author, b.cover_path AS coverPath, " +
            "f.finished_at AS finishedAt, f.local_day AS day " +
            "FROM book_finishes f INNER JOIN books b ON b.id = f.book_id WHERE b.hidden = 0 ORDER BY f.finished_at",
    )
    fun observeFinishedBooks(): Flow<List<FinishedBookRow>>
}

/** A read stretch, for the reading pace ([ReadingStatsDao.observeReadStretchesBetween]). */
data class ReadStretchRow(
    val bookId: Long,
    val pages: Int,
    val durationMs: Long,
    val endedAt: Long,
)
