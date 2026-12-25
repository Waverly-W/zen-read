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
 * Tags (schema v8, docs/annotation-library.md) come from a second query over `annotation_tags`.
 */
@Singleton
class ReviewSource @Inject constructor(
    private val database: ZenReadDatabase,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    /** Highlights and underlines of public books that have text or a note. */
    suspend fun candidates(): List<ReviewCandidate> = withContext(io) {
        val db = database.openHelper.readableDatabase
        // One read transaction, so the tags and the annotations come from the same snapshot.
        db.beginTransactionReadOnly()
        try {
            val tags = HashMap<Long, MutableSet<String>>()
            db.query(TAG_QUERY).use { cursor ->
                while (cursor.moveToNext()) tags.getOrPut(cursor.getLong(0)) { LinkedHashSet() }.add(cursor.getString(1))
            }
            val rows = db.query(QUERY).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.candidate(tags))
                }
            }
            db.setTransactionSuccessful()
            rows
        } finally {
            db.endTransaction()
        }.filter { it.isUsable }
    }

    /** Which of [uuids] (a day's queue) are among [candidates]. */
    suspend fun live(uuids: Collection<String>): Set<String> = withContext(io) {
        val ids = uuids.mapNotNull { it.removePrefix(LOCAL_PREFIX).takeIf { id -> id != it }?.toLongOrNull() }
        val sql = "$UUID_QUERY AND (a.uuid IN (${uuids.joinToString { "?" }}) OR a.id IN (${ids.joinToString()}))"
        database.openHelper.readableDatabase.query(sql, uuids.toTypedArray()).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(1)
                    val usable = !(cursor.isNull(2) || cursor.getString(2).isBlank()) ||
                        !(cursor.isNull(3) || cursor.getString(3).isBlank())
                    if (usable) add(cursor.getString(0)?.takeIf { it.isNotBlank() } ?: "$LOCAL_PREFIX$id")
                }
            }
        }
    }

    /** Emits (without querying) whenever annotations or books change; not for the current state. */
    fun changes(): Flow<Unit> =
        database.invalidationTracker.createFlow(*TABLES, emitInitialState = false).map { }

    private fun Cursor.candidate(tags: Map<Long, Set<String>>): ReviewCandidate {
        val id = getLong(1)
        return ReviewCandidate(
            // Rows from before schema v3 got uuids in the migration; guard anyway.
            uuid = getString(0)?.takeIf { it.isNotBlank() } ?: "$LOCAL_PREFIX$id",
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
            tags = tags[id].orEmpty(),
        )
    }

    internal companion object {
        /** Stands in for the uuid of a row without one. */
        const val LOCAL_PREFIX = "local-"

        val TABLES = arrayOf("annotations", "books", "annotation_tags")

        const val TAG_QUERY = "SELECT annotation_id, tag FROM annotation_tags ORDER BY annotation_id, tag COLLATE NOCASE"

        const val QUERY =
            "SELECT a.uuid, a.id, a.book_id, b.title, b.author, a.chapter, a.cfi, a.text, a.note, a.color, a.created_at " +
                "FROM annotations a JOIN books b ON b.id = a.book_id " +
                "WHERE b.hidden = 0 AND a.type != 'BOOKMARK' " +
                "ORDER BY a.book_id, a.position, a.created_at"

        /** Same rows as [QUERY]; text and note only to apply [ReviewCandidate.isUsable]. */
        const val UUID_QUERY =
            "SELECT a.uuid, a.id, a.text, a.note " +
                "FROM annotations a JOIN books b ON b.id = a.book_id " +
                "WHERE b.hidden = 0 AND a.type != 'BOOKMARK'"
    }
}
