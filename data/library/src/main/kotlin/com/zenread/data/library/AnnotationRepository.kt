package com.zenread.data.library

import android.database.sqlite.SQLiteConstraintException
import com.zenread.core.database.AnnotationQuoteRow
import com.zenread.core.common.IoDispatcher
import com.zenread.core.database.AnnotationDao
import com.zenread.core.database.AnnotationEntity
import com.zenread.core.database.AnnotationTagRow
import com.zenread.core.database.TagDao
import com.zenread.core.database.asModel
import com.zenread.core.model.Annotation
import com.zenread.core.model.AnnotationFilter
import com.zenread.core.model.AnnotationTags
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.TagUsage
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Singleton
class AnnotationRepository @Inject constructor(
    private val dao: AnnotationDao,
    private val tagDao: TagDao,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    fun observeForBook(bookId: Long): Flow<List<Annotation>> =
        combine(dao.observeForBook(bookId), tagDao.observeLinksForBook(bookId), ::withTags)

    /** Every annotation (bookmarks included) with its tags, ordered by book and position. */
    fun observeAll(): Flow<List<Annotation>> =
        combine(dao.observeAll(), tagDao.observeLinks(), ::withTags).distinctUntilChanged()

    // --- Library queries (tags, colors, books) -------------------------------------------------

    /** Every tag in use with its annotation count, most used first. */
    fun observeTags(): Flow<List<TagUsage>> =
        tagDao.observeUsage().map { rows -> rows.map { TagUsage(it.name, it.count) } }.distinctUntilChanged()

    /** Names of every tag in use, most used first (for suggestions). */
    fun observeTagNames(): Flow<List<String>> = observeTags().map { list -> list.map { it.name } }

    /**
     * Annotations matching [filter], in [observeAll] order. Annotations of private books are
     * left out unless [includeHiddenBooks]. The text query also matches the book title.
     */
    fun observeMatching(filter: AnnotationFilter, includeHiddenBooks: Boolean = false): Flow<List<Annotation>> =
        combine(observeAll(), dao.observeBookTitles()) { all, books ->
            val byId = books.associateBy { it.id }
            all.filter { annotation ->
                val book = byId[annotation.bookId]
                (includeHiddenBooks || book?.hidden != true) && filter.matches(annotation, book?.title)
            }
        }

    /** One-shot [observeMatching], e.g. for a review of one tag or color. */
    suspend fun find(filter: AnnotationFilter, includeHiddenBooks: Boolean = false): List<Annotation> =
        observeMatching(filter, includeHiddenBooks).first()

    /** Highlights and underlines carrying [tag] (ignoring case). */
    fun observeByTag(tag: String): Flow<List<Annotation>> = observeMatching(AnnotationFilter(tags = setOf(tag)))

    /** Highlights and underlines in [color] (RRGGBB). */
    fun observeByColor(color: String): Flow<List<Annotation>> = observeMatching(AnnotationFilter(colors = setOf(color)))

    /** Highlights and underlines of one book (bookmarks left out; see [observeForBook] for all). */
    fun observeByBook(bookId: Long): Flow<List<Annotation>> =
        observeMatching(AnnotationFilter(bookIds = setOf(bookId)), includeHiddenBooks = true)

    /** Highlights and underlines (no bookmarks) of public books, with their book titles. */
    suspend fun quotes(): List<AnnotationQuoteRow> = withContext(io) { dao.quotes() }

    /**
     * Creates the mark, or restyles the existing one on the same range, and returns it.
     * A note passed here replaces the stored note; null keeps it.
     */
    suspend fun upsert(
        bookId: Long,
        type: AnnotationType,
        cfi: String,
        text: String,
        chapter: String,
        color: String,
        position: Float,
        note: String? = null,
    ): Annotation = withContext(io) {
        val now = System.currentTimeMillis()
        val existing = dao.find(bookId, type.name, cfi)
        val id = if (existing != null) {
            dao.updateStyle(existing.id, type.name, color, now)
            if (note != null) dao.updateNote(existing.id, note.ifBlank { null }, now)
            existing.id
        } else {
            dao.insert(
                AnnotationEntity(
                    bookId = bookId,
                    type = type.name,
                    cfi = cfi,
                    text = text,
                    chapter = chapter,
                    color = color,
                    note = note?.ifBlank { null },
                    position = position,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }
        load(id)!!
    }

    suspend fun restyle(id: Long, type: AnnotationType, color: String): Annotation? = withContext(io) {
        dao.updateStyle(id, type.name, color, System.currentTimeMillis())
        load(id)
    }

    suspend fun setNote(id: Long, note: String?): Annotation? = withContext(io) {
        dao.updateNote(id, note?.trim()?.ifBlank { null }, System.currentTimeMillis())
        load(id)
    }

    /**
     * Replaces the annotation's tags. Names are normalized ([AnnotationTags.normalizeAll]);
     * a name that differs from an existing tag only in case takes the existing spelling.
     * Unchanged sets are not written, so they do not sync again.
     */
    suspend fun setTags(id: Long, tags: List<String>): Annotation? = withContext(io) {
        val normalized = AnnotationTags.normalizeAll(tags, known = tagDao.names())
        val current = AnnotationTags.normalizeAll(tagDao.rawTags(id))
        if (normalized != current) tagDao.replaceTags(id, normalized, System.currentTimeMillis())
        load(id)
    }

    /** [setNote] and [setTags] together, from the note editor. Only what changed is written. */
    suspend fun setNoteAndTags(id: Long, note: String?, tags: List<String>): Annotation? = withContext(io) {
        val existing = dao.get(id) ?: return@withContext null
        val cleaned = note?.trim()?.ifBlank { null }
        val writeNote = cleaned != existing.note
        val noteAt = System.currentTimeMillis()
        val normalized = AnnotationTags.normalizeAll(tags, known = tagDao.names())
        val current = AnnotationTags.normalizeAll(tagDao.rawTags(id))
        val tagsAt = System.currentTimeMillis()
        // One transaction, so observers see (and reload for) one change, not two or three.
        if (writeNote || normalized != current) {
            tagDao.updateNoteAndTags(id, writeNote, cleaned, noteAt, normalized.takeIf { it != current }, tagsAt)
        }
        load(id)
    }

    suspend fun delete(id: Long) = withContext(io) { dao.delete(id) }

    /**
     * Brings back an annotation that [delete] removed (undo) and returns it as stored now.
     *
     * It gets a new row and a new sync identity: the old one has a tombstone, which wins over any
     * live record in a merge, so reusing it would delete the annotation again on the next sync.
     * Its daily-review schedule is kept by that identity and starts over.
     *
     * Returns the mark now on that range if it was marked again meanwhile, null if the book is gone.
     */
    suspend fun restore(annotation: Annotation): Annotation? = withContext(io) {
        dao.find(annotation.bookId, annotation.type.name, annotation.cfi)?.let { return@withContext load(it.id) }
        val now = System.currentTimeMillis()
        val id = try {
            dao.insert(
                AnnotationEntity(
                    bookId = annotation.bookId,
                    type = annotation.type.name,
                    cfi = annotation.cfi,
                    text = annotation.text,
                    chapter = annotation.chapter,
                    color = annotation.color,
                    note = annotation.note,
                    position = annotation.position,
                    createdAt = annotation.createdAt,
                    updatedAt = now,
                ),
            )
        } catch (_: SQLiteConstraintException) {
            return@withContext null
        }
        if (annotation.tags.isNotEmpty()) tagDao.replaceTags(id, annotation.tags, now)
        load(id)
    }

    suspend fun deleteBookmark(bookId: Long, cfi: String) = withContext(io) {
        dao.delete(bookId, AnnotationType.BOOKMARK.name, cfi)
    }

    private suspend fun load(id: Long): Annotation? {
        val entity = dao.get(id) ?: return null
        return entity.asModel(tagDao.rawTags(id).let { raw -> AnnotationTags.normalizeAll(raw, known = tagDao.names()) })
    }

    private fun withTags(entities: List<AnnotationEntity>, links: List<AnnotationTagRow>): List<Annotation> {
        val tagsById = links.groupBy({ it.annotationId }, { it.name })
        return entities.map { entity -> entity.asModel(tagsById[entity.id]?.sortedWith(AnnotationTags.ORDER).orEmpty()) }
    }
}
