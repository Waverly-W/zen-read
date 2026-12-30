package com.zenread.data.library.chapters

import com.zenread.core.database.AnnotationEntity
import com.zenread.core.database.BookEntity
import com.zenread.core.database.BookReplacementEntity
import com.zenread.core.database.SyncTombstoneEntity
import com.zenread.core.database.ZenReadDatabase
import java.io.File

/**
 * Moves a book in the main database to a new file (docs/txt-chapters.md §4). The row keeps its id,
 * so everything keyed by it stays with the book: reading time, the finish, the folder, privacy.
 */
class BookMover(private val db: ZenReadDatabase, private val filesDir: File) {
    private val sync get() = db.syncDao()
    private val dao get() = db.bookReplacementDao()
    private val tags get() = db.tagDao()

    fun bookFile(hash: String) = File(filesDir, "books/$hash.epub")
    fun coverFile(hash: String) = File(filesDir, "covers/$hash")

    /**
     * Applies [step] to the book with its old file; call inside a transaction. When the library
     * also has the new file as a book of its own (a sync can bring it first), the two become one.
     *
     * @param updatedAt the book row's new sync clock.
     * @param chapters the heading of each new file, for the chapter name of marks; null keeps it.
     * @return the book's id, or null when nothing has the old file.
     */
    suspend fun move(step: BookReplacementEntity, updatedAt: Long, chapters: List<String>? = null): Long? {
        val mapper = LocationMapper.of(step) ?: return null
        val old = sync.bookByHash(step.oldHash) ?: return null
        val twin = sync.bookByHash(step.newHash)
        val location = old.lastLocation?.let { mapper.point(it) ?: it }
        val moved = old.copy(
            fileHash = step.newHash,
            filePath = bookFile(step.newHash).absolutePath,
            coverPath = old.coverPath?.let { coverFile(step.newHash).absolutePath },
            lastLocation = location,
            updatedAt = updatedAt,
        )

        val marks = dao.annotations(old.id).flatMap { row ->
            val pieces = mapper.annotation(row).map { it.inChapter(chapters) }
            // Later than the version with the old CFI, but not later than any edit made since. The
            // device that redid the chapters knows their names, so its version beats the others'.
            pieces.map { it.copy(updatedAt = row.updatedAt + if (chapters != null) 2 else 1) }.map { Mark(it, source = row) }
        } + twin?.let { dao.annotations(it.id) }.orEmpty().map { Mark(it, source = it) }

        val keep = if (twin != null && twin.id < old.id) twin else old
        dao.parkAnnotations(old.id, keep.id)
        if (twin != null) {
            val gone = if (keep.id == old.id) twin else old
            dao.parkAnnotations(twin.id, keep.id)
            dao.moveSessions(gone.id, keep.id)
            dao.moveFinish(gone.id, keep.id)
            sync.deleteBook(gone.id)
        }
        sync.updateBook((if (twin == null) moved else merge(moved, twin)).copy(id = keep.id))
        placeMarks(marks.map { Mark(it.row.copy(bookId = keep.id), it.source) }, now = updatedAt)

        sync.upsertTombstone(SyncTombstoneEntity(SyncTombstoneEntity.KIND_BOOK, step.oldHash, maxOf(step.updatedAt, old.updatedAt + 1)))
        sync.deleteTombstone(SyncTombstoneEntity.KIND_BOOK, step.newHash)
        return keep.id
    }

    /** Each value from the row that changed it last, as a sync would have it. */
    private fun merge(a: BookEntity, b: BookEntity): BookEntity {
        val base = if (b.updatedAt > a.updatedAt) b else a
        val read = if ((b.lastReadAt ?: 0) > (a.lastReadAt ?: 0)) b else a
        val group = if (b.groupUpdatedAt > a.groupUpdatedAt) b else a
        val hidden = if (b.hiddenUpdatedAt > a.hiddenUpdatedAt) b else a
        return base.copy(
            coverPath = a.coverPath ?: b.coverPath,
            lastLocation = read.lastLocation,
            progress = read.progress,
            lastReadAt = read.lastReadAt,
            groupUuid = group.groupUuid,
            groupUpdatedAt = group.groupUpdatedAt,
            hidden = hidden.hidden,
            hiddenUpdatedAt = hidden.hiddenUpdatedAt,
        )
    }

    /** [row] as it should be; [source] is the row it came from, for the tags of a new piece. */
    private class Mark(val row: AnnotationEntity, val source: AnnotationEntity)

    /**
     * Writes the final rows over the parked ones. Of two marks on one range (or two versions of
     * one mark) the later stays, with both notes; the other is deleted here and on other devices.
     */
    private suspend fun placeMarks(marks: List<Mark>, now: Long) {
        val byUuid = LinkedHashMap<String, Mark>()
        for (mark in marks) {
            val known = byUuid[mark.row.uuid]
            if (known == null) {
                byUuid[mark.row.uuid] = mark
            } else {
                // The version that has a row of its own must be the one that is written.
                val row = if (mark.row.updatedAt > known.row.updatedAt) mark.row else known.row
                val id = if (known.row.id != 0L) known.row.id else mark.row.id
                byUuid[mark.row.uuid] = Mark(row.copy(id = id), known.source)
            }
        }
        val deletedPieces = sync.tombstones().filter { it.kind == SyncTombstoneEntity.KIND_ANNOTATION }.mapTo(HashSet()) { it.syncId }
        val byRange = LinkedHashMap<Pair<String, String>, Mark>()
        for (mark in byUuid.values) {
            if (mark.row.id == 0L && mark.row.uuid in deletedPieces) continue
            val key = mark.row.type to mark.row.cfi
            val other = byRange[key]
            if (other == null) {
                byRange[key] = mark
                continue
            }
            val (winner, loser) = if (LATER.compare(mark.row, other.row) > 0) mark to other else other to mark
            val notes = listOfNotNull(winner.row.note, loser.row.note).filter { it.isNotBlank() }.distinct()
            val row = winner.row.copy(
                note = notes.joinToString("\n\n").ifEmpty { null },
                updatedAt = if (notes.size > 1 || winner.row.note.isNullOrBlank() && notes.isNotEmpty()) winner.row.updatedAt + 1 else winner.row.updatedAt,
            )
            byRange[key] = Mark(row, winner.source)
            if (loser.row.id != 0L) sync.deleteAnnotation(loser.row.uuid)
            sync.upsertTombstone(SyncTombstoneEntity(SyncTombstoneEntity.KIND_ANNOTATION, loser.row.uuid, now))
        }
        for (mark in byRange.values) {
            if (mark.row.id != 0L) {
                sync.updateAnnotation(mark.row)
            } else {
                val id = sync.insertAnnotation(mark.row.copy(tagsUpdatedAt = 0))
                copyTags(mark.source, id)
            }
        }
    }

    private suspend fun copyTags(from: AnnotationEntity, to: Long) {
        if (from.tagsUpdatedAt > 0) tags.replaceTagsKeepingUnused(to, tags.rawTags(from.id), from.tagsUpdatedAt)
    }

    private fun AnnotationEntity.inChapter(chapters: List<String>?): AnnotationEntity {
        val title = LocationMapper.documentOf(cfi)?.let { chapters?.getOrNull(it) } ?: return this
        return copy(chapter = title)
    }

    private companion object {
        val LATER = compareBy<AnnotationEntity>({ it.updatedAt }, { it.uuid })
    }
}
