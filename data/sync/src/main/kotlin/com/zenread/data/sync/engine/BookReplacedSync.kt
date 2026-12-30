package com.zenread.data.sync.engine

import com.zenread.core.database.AnnotationEntity
import com.zenread.core.database.BookReplacementEntity
import com.zenread.core.database.SyncTombstoneEntity
import com.zenread.core.database.ZenReadDatabase
import com.zenread.data.library.chapters.BookMoves
import com.zenread.data.library.chapters.BookReplacements
import com.zenread.data.library.chapters.LocationMapper
import java.io.File

/**
 * The part of applying a sync that is about books whose chapters were redone on another device
 * (docs/txt-chapters.md §5). For one [RoomSyncLocalStore.apply], inside its transaction:
 *
 * 1. [follow] moves the local book to the new file, with everything on it, and rewrites records
 *    that still speak of the old file (from devices that did not know, or an older version).
 * 2. After the records are applied, [toPublish] gives what the cloud does not have yet: marks and
 *    positions made here on the old file.
 */
internal class BookReplacedSync(
    private val db: ZenReadDatabase,
    private val moves: BookMoves,
    private val device: String,
) {
    private val dao get() = db.syncDao()

    /** Files to sort out once the transaction is over. */
    val notes = mutableListOf<BookMoves.Note>()
    var changed = 0
        private set
    private val movedBooks = mutableListOf<Long>()
    private val publish = mutableListOf<SyncRecord>()
    private val mappers = HashMap<BookReplacementEntity, LocationMapper?>()

    suspend fun follow(incoming: List<SyncRecord>): List<SyncRecord> {
        val stored = db.bookReplacementDao().all()
        val arrived = incoming.filter { it.kind == RecordKind.BOOK_REPLACED }
            .mapNotNull { record -> decode(record)?.let { it to record } }
        if (stored.isEmpty() && arrived.isEmpty()) return incoming

        val rows = stored.associateByTo(LinkedHashMap()) { it.oldHash }
        val changedRows = LinkedHashMap<String, BookReplacementEntity>()
        for ((row, record) in arrived) {
            val local = rows[row.oldHash]
            if (local != null && SyncMerge.compare(local.record(device), record) >= 0) continue
            bridge(row, rows)?.let { changedRows[it.oldHash] = it }
            changedRows[row.oldHash] = row
        }
        rows += changedRows
        var replacements = BookReplacements(rows.values)

        // Books in the reader or being read aloud keep their file: whatever is about them waits
        // for the next sync, which finds the same records again.
        val waiting = HashSet<String>()
        for (book in dao.books()) {
            val path = replacements.path(book.fileHash)
            if (path.isNotEmpty() && moves.inUse(File(book.filePath))) {
                waiting += book.fileHash
                path.forEach { waiting += it.newHash }
            }
        }
        if (waiting.isNotEmpty()) {
            changedRows.values.removeAll { it.oldHash in waiting || it.newHash in waiting }
            replacements = BookReplacements(stored + changedRows.values)
        }
        val records = incoming.filter { it.kind != RecordKind.BOOK_REPLACED && it.bookHash() !in waiting }
        for (row in changedRows.values) {
            db.bookReplacementDao().upsert(row)
            changed++
            if (arrived.none { it.first == row }) publish += row.record(device)
        }

        val live = records.filter { it.kind == RecordKind.BOOK && !it.deleted }.mapTo(HashSet()) { it.id }
        for (book in dao.books()) if (book.fileHash !in waiting) moveBook(book.fileHash, book.createdAt, replacements, live)
        dao.books().mapTo(live) { it.fileHash }
        return records.flatMap { rewrite(it, replacements, live) }
    }

    /**
     * Two devices redid the same book differently and [winner] came later. The book here already
     * has the file of the loser, so that one is replaced by the winner's in turn.
     */
    private suspend fun bridge(winner: BookReplacementEntity, rows: Map<String, BookReplacementEntity>): BookReplacementEntity? {
        val path = BookReplacements(rows.values).path(winner.oldHash)
        val here = path.lastOrNull() ?: return null
        if (here.newHash == winner.newHash || dao.bookByHash(here.newHash) == null) return null
        return BookReplacementEntity(
            oldHash = here.newHash,
            newHash = winner.newHash,
            updatedAt = maxOf(winner.updatedAt, here.updatedAt) + 1,
            oldLayout = here.newLayout,
            newLayout = winner.newLayout,
        )
    }

    private suspend fun moveBook(hash: String, createdAt: Long, replacements: BookReplacements, live: Set<String>) {
        val path = replacements.path(hash)
        val last = path.lastOrNull() ?: return
        // Imported again after it was replaced: a book of its own. And if the new file is not a
        // book any more, the old one goes by its own records.
        if (last.newHash == hash || createdAt > path.first().updatedAt) return
        if (last.newHash !in live && dao.bookByHash(last.newHash) == null) return
        val note = BookMoves.Note(hash, last.newHash, path.first().oldLayout, last.newLayout)
        if (LocationMapper.of(note.oldLayout, note.newLayout) == null) return
        moves.begin(note)
        notes += note
        for (step in path) {
            // The row keeps its clock: the new book's record, if it is later, is applied after this.
            val updatedAt = dao.bookByHash(step.oldHash)?.updatedAt ?: return
            val id = moves.mover.move(step, updatedAt) ?: return
            if (step === last) movedBooks += id
        }
        changed++
    }

    /** [record] as it reads for the new file, if it is about a replaced one. */
    private suspend fun rewrite(record: SyncRecord, replacements: BookReplacements, live: Set<String>): List<SyncRecord> {
        val hash = record.bookHash() ?: return listOf(record)
        val path = replacements.path(hash)
        val target = path.lastOrNull()?.newHash ?: return listOf(record)
        if (target == hash || target !in live || dao.bookByHash(hash) != null) return listOf(record)
        return when (record.kind) {
            RecordKind.BOOK -> {
                val data = record.data?.decodeOrNull(BookData.serializer())
                if (record.deleted || data == null || data.createdAt > path.first().updatedAt) return listOf(record)
                // Edited on a device that did not know: that must not bring the old file back.
                val gone = SyncTombstoneEntity(SyncTombstoneEntity.KIND_BOOK, hash, maxOf(record.updatedAt, path.first().updatedAt) + 1)
                dao.upsertTombstone(gone)
                publish += gone.record(device)
                emptyList()
            }
            RecordKind.PROGRESS -> {
                val data = record.data?.decodeOrNull(ProgressData.serializer()) ?: return emptyList()
                val location = path.fold(data.location) { at, step -> mapper(step)?.point(at) ?: at }
                listOf(record.copy(id = target, data = data.copy(location = location).toJsonObject(ProgressData.serializer())))
            }
            RecordKind.ANNOTATION -> {
                val data = record.data?.decodeOrNull(AnnotationData.serializer()) ?: return emptyList()
                val rewritten = path.fold(listOf(data.toEntity(record))) { marks, step ->
                    val mapper = mapper(step) ?: return emptyList()
                    // The same clocks as when the book itself moved.
                    marks.flatMap { mark -> mapper.annotation(mark).map { it.copy(updatedAt = mark.updatedAt + 1) } }
                }.map { it.record(target, device) }
                publish += rewritten
                rewritten
            }
            else -> listOf(record.copy(id = target))
        }
    }

    /** What the moved books have that [applied] (the cloud's records about them) did not bring. */
    suspend fun toPublish(applied: List<SyncRecord>): List<SyncRecord> {
        if (movedBooks.isEmpty()) return publish
        val remote = SyncMerge.merge(applied)
        fun offer(record: SyncRecord?) {
            val known = record?.let { remote[it.key] }
            if (record != null && (known == null || SyncMerge.compare(record, known) > 0)) publish += record
        }
        for (id in movedBooks) {
            val book = dao.bookById(id) ?: continue
            offer(book.record(device))
            offer(book.progressRecord(device))
            offer(book.groupRecord(device))
            offer(book.hiddenRecord(device))
            db.bookReplacementDao().annotations(id).forEach { mark ->
                offer(mark.record(book.fileHash, device))
                offer(mark.tagsRecord(db.tagDao().rawTags(mark.id), device))
            }
        }
        val moved = notes.mapTo(HashSet()) { it.oldHash }
        dao.tombstones().filter { it.kind == SyncTombstoneEntity.KIND_BOOK && it.syncId in moved }.forEach { offer(it.record(device)) }
        return publish
    }

    /** Kept: a book can have thousands of marks and its layouts are long. */
    private fun mapper(step: BookReplacementEntity) = mappers.getOrPut(step) { LocationMapper.of(step) }

    private fun decode(record: SyncRecord): BookReplacementEntity? {
        if (record.deleted || !RemoteLayout.isSha256(record.id)) return null
        val data = record.data?.decodeOrNull(BookReplacedData.serializer()) ?: return null
        if (!RemoteLayout.isSha256(data.by) || data.by == record.id || LocationMapper.of(data.from, data.to) == null) return null
        return BookReplacementEntity(record.id, data.by, record.updatedAt, data.from, data.to)
    }

    /** The book file a record is about; null for groups, tags and deleted marks. */
    private fun SyncRecord.bookHash(): String? = when (kind) {
        RecordKind.BOOK, RecordKind.PROGRESS, RecordKind.BOOK_GROUP, RecordKind.BOOK_HIDDEN -> id
        RecordKind.ANNOTATION -> data?.decodeOrNull(AnnotationData.serializer())?.book
        else -> null
    }

    private fun AnnotationData.toEntity(record: SyncRecord) = AnnotationEntity(
        bookId = 0, type = type, cfi = cfi, text = text, chapter = chapter, color = color, note = note,
        position = position, createdAt = createdAt, updatedAt = record.updatedAt, uuid = record.id,
    )
}
