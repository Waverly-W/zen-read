package com.zenread.data.review

import android.database.Cursor
import com.zenread.core.common.IoDispatcher
import com.zenread.core.database.ZenReadDatabase
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Reads review candidates from the main database. Read-only, and on purpose without a new DAO
 * in `core:database`: `AnnotationDao` and the `Annotation` model do not expose the sync uuid,
 * and the main database is owned by other work (ARCHITECTURE.md §7.1). The query only uses
 * columns that exist since schema v6 and is not affected by added columns or tables.
 *
 * When annotation tags land, fill [ReviewCandidate.tags] here (one more query over the tag
 * table, grouped by annotation) and add the tag table to [TABLES].
 */
@Singleton
class ReviewSource @Inject constructor(
    private val database: ZenReadDatabase,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    /** Highlights and underlines of public books that have text or a note. */
    suspend fun candidates(): List<ReviewCandidate> = withContext(io) {
        database.openHelper.readableDatabase.query(QUERY).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.candidate())
            }
        }.filter { it.isUsable }
    }

    /** Emits (without querying) whenever annotations or books change; not for the current state. */
    fun changes(): Flow<Unit> =
        database.invalidationTracker.createFlow(*TABLES, emitInitialState = false).map { }

    private fun Cursor.candidate(): ReviewCandidate {
        val id = getLong(1)
        return ReviewCandidate(
            // Rows from before schema v3 got uuids in the migration; guard anyway.
            uuid = getString(0)?.takeIf { it.isNotBlank() } ?: "local-$id",
            annotationId = id,
            bookId = getLong(2),
            bookTitle = getString(3).orEmpty(),
            author = getString(4).orEmpty(),
            chapter = getString(5).orEmpty(),
            cfi = getString(6).orEmpty(),
            text = getString(7).orEmpty(),
            note = if (isNull(8)) null else getString(8),
            color = getString(9).orEmpty(),
            createdAt = getLong(10),
        )
    }

    internal companion object {
        val TABLES = arrayOf("annotations", "books")

        const val QUERY =
            "SELECT a.uuid, a.id, a.book_id, b.title, b.author, a.chapter, a.cfi, a.text, a.note, a.color, a.created_at " +
                "FROM annotations a JOIN books b ON b.id = a.book_id " +
                "WHERE b.hidden = 0 AND a.type != 'BOOKMARK' " +
                "ORDER BY a.book_id, a.position, a.created_at"
    }
}
