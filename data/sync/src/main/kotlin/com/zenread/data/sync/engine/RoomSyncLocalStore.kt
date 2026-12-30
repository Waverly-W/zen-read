package com.zenread.data.sync.engine

import android.content.Context
import androidx.room.withTransaction
import com.zenread.core.database.AnnotationEntity
import com.zenread.core.database.AnnotationTagRow
import com.zenread.core.database.BookEntity
import com.zenread.core.database.BookGroupEntity
import com.zenread.core.database.BookReplacementEntity
import com.zenread.core.database.SyncTombstoneEntity
import com.zenread.core.database.ZenReadDatabase
import com.zenread.core.model.AnnotationTags
import com.zenread.core.model.AnnotationType
import com.zenread.core.model.BookFormat
import com.zenread.data.library.chapters.BookMoves
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [SyncLocalStore] over the main Room database. Books live at `files/books/<sha256>.<ext>`
 * and covers at `files/covers/<sha256>`, as written by `BookImporter`.
 */
@Singleton
class RoomSyncLocalStore internal constructor(
    private val db: ZenReadDatabase,
    private val filesDir: File,
    private val moves: BookMoves = BookMoves(db, filesDir),
    private val clock: () -> Long,
) : SyncLocalStore {

    @Inject
    constructor(db: ZenReadDatabase, @ApplicationContext context: Context, moves: BookMoves) :
        this(db, context.filesDir, moves, System::currentTimeMillis)

    private val dao get() = db.syncDao()
    private val tagDao get() = db.tagDao()

    override fun bookFile(hash: String, extension: String) = File(filesDir, "books/$hash.$extension")

    override fun coverFile(hash: String) = File(filesDir, "covers/$hash")

    override suspend fun snapshot(device: String): LocalSnapshot {
        // Only the reads: a transaction keeps out every write of the app, and encoding thousands of
        // annotations and looking up the cover files takes much longer than reading the rows.
        val rows = db.withTransaction {
            Rows(
                dao.books(), dao.annotations(), dao.groups(), tagDao.rawLinks(), dao.tombstones(),
                db.bookReplacementDao().all(),
            )
        }
        return withContext(Dispatchers.Default) { rows.toSnapshot(device) }
    }

    /** What a snapshot is made of, read in one transaction. */
    private class Rows(
        val books: List<BookEntity>,
        val annotations: List<AnnotationEntity>,
        val groups: List<BookGroupEntity>,
        val tagLinks: List<AnnotationTagRow>,
        val tombstones: List<SyncTombstoneEntity>,
        val replacements: List<BookReplacementEntity>,
    )

    private suspend fun Rows.toSnapshot(device: String): LocalSnapshot {
        val records = mutableListOf<SyncRecord>()
        val hashById = books.associate { it.id to it.fileHash }
        books.forEach { book ->
            records += book.record(device)
            book.progressRecord(device)?.let(records::add)
            book.groupRecord(device)?.let(records::add)
            book.hiddenRecord(device)?.let(records::add)
        }
        groups.forEach { group ->
            records += group.record(device)
            group.parentRecord(device)?.let(records::add)
        }
        replacements.forEach { records += it.record(device) }
        val tagsById = tagLinks.groupBy({ it.annotationId }, { it.name })
        annotations.forEach { annotation ->
            hashById[annotation.bookId]?.let { records += annotation.record(it, device) }
            if (annotation.bookId in hashById) {
                annotation.tagsRecord(tagsById[annotation.id].orEmpty(), device)?.let(records::add)
            }
        }
        val live = records.mapTo(HashSet()) { it.kind to it.id }
        tombstones.forEach { tombstone ->
            if ((tombstone.kind to tombstone.syncId) in live) {
                // Re-imported after deletion: the live row is the newer state.
                dao.deleteTombstone(tombstone.kind, tombstone.syncId, tombstone.deletedAt)
            } else {
                records += SyncRecord(tombstone.kind, tombstone.syncId, tombstone.deletedAt, device, deleted = true)
            }
        }
        return LocalSnapshot(records = records, books = localBooks(books))
    }

    override suspend fun books(device: String): List<LocalBook> = localBooks(dao.books())

    private fun localBooks(books: List<BookEntity>): List<LocalBook> = books.mapNotNull { book ->
        val format = BookFormat.entries.firstOrNull { it.name == book.format } ?: return@mapNotNull null
        LocalBook(
            hash = book.fileHash,
            extension = format.primaryExtension,
            file = File(book.filePath),
            cover = book.coverPath?.let(::File)?.takeIf { it.isFile },
        )
    }

    override suspend fun apply(records: List<SyncRecord>, device: String): ApplyResult = moves.lock.withLock {
        val obsoleteFiles = mutableListOf<File>()
        val replaced = BookReplacedSync(db, moves, device)
        try {
            val result = db.withTransaction { applyAll(records, device, obsoleteFiles, replaced) }
            obsoleteFiles.forEach { it.delete() }
            result
        } finally {
            // Also after a failure: the notes tell which files to keep.
            withContext(NonCancellable) { replaced.notes.forEach { moves.finish(it) } }
        }
    }

    private suspend fun applyAll(
        incoming: List<SyncRecord>,
        device: String,
        obsoleteFiles: MutableList<File>,
        replaced: BookReplacedSync,
    ): ApplyResult {
        val extra = mutableListOf<SyncRecord>()
        // Books whose chapters were redone elsewhere follow first; everything after that is about the new files.
        val records = replaced.follow(incoming)
        val tombstones = dao.tombstones().associateBy { it.kind to it.syncId }
        var applied = replaced.changed
        for (record in records.sortedBy(::phase)) {
            val changed = when (record.kind) {
                RecordKind.BOOK ->
                    if (record.deleted) deleteBook(record, device, obsoleteFiles) else upsertBook(record, device, tombstones)
                RecordKind.PROGRESS -> applyProgress(record, device)
                RecordKind.ANNOTATION ->
                    if (record.deleted) deleteAnnotation(record) else upsertAnnotation(record, device, tombstones, extra)
                RecordKind.GROUP ->
                    if (record.deleted) deleteGroup(record, device) else upsertGroup(record, device, tombstones)
                RecordKind.BOOK_GROUP -> applyBookGroup(record, device)
                RecordKind.GROUP_PARENT -> applyGroupParent(record, device)
                RecordKind.BOOK_HIDDEN -> applyBookHidden(record, device)
                RecordKind.ANNOTATION_TAGS -> applyAnnotationTags(record, device)
                else -> false
            }
            if (changed) applied++
        }
        extra += replaced.toPublish(records)
        // Deleted annotations and books take their tag links with them (cascade).
        if (applied > 0) tagDao.pruneUnused()
        return ApplyResult(applied, extra)
    }

    override suspend fun setCover(hash: String, cover: File) {
        val book = dao.bookByHash(hash) ?: return
        dao.updateCoverPath(book.id, cover.absolutePath)
    }

    // --- Apply -------------------------------------------------------------------------------

    /** Parents before children (tags after their annotations), deletions of books last (they cascade). */
    private fun phase(record: SyncRecord): Int = when (record.kind) {
        RecordKind.BOOK, RecordKind.GROUP -> if (record.deleted) 5 else 0
        RecordKind.PROGRESS, RecordKind.BOOK_GROUP, RecordKind.BOOK_HIDDEN, RecordKind.GROUP_PARENT -> 1
        RecordKind.ANNOTATION -> if (record.deleted) 2 else 3
        RecordKind.ANNOTATION_TAGS -> 4
        else -> 6
    }

    private suspend fun upsertBook(
        record: SyncRecord,
        device: String,
        tombstones: Map<Pair<String, String>, SyncTombstoneEntity>,
    ): Boolean {
        val data = record.data?.decodeOrNull(BookData.serializer()) ?: return false
        val format = BookFormat.entries.firstOrNull { it.name == data.format } ?: return false
        if (!RemoteLayout.isSha256(record.id)) return false
        val existing = dao.bookByHash(record.id)
        if (existing == null) {
            val tombstone = tombstones[SyncTombstoneEntity.KIND_BOOK to record.id]
            if (tombstone != null && SyncMerge.compare(tombstone.record(device), record) >= 0) return false
            val cover = coverFile(record.id).takeIf { it.isFile }
            dao.insertBook(
                BookEntity(
                    title = data.title,
                    author = data.author,
                    format = format.name,
                    filePath = bookFile(record.id, format.primaryExtension).absolutePath,
                    coverPath = cover?.absolutePath,
                    fileHash = record.id,
                    lastLocation = null,
                    progress = 0f,
                    createdAt = data.createdAt,
                    lastReadAt = null,
                    updatedAt = record.updatedAt,
                ),
            )
            dao.deleteTombstone(SyncTombstoneEntity.KIND_BOOK, record.id)
            return true
        }
        if (SyncMerge.compare(existing.record(device), record) >= 0) return false
        dao.updateBookMetadata(existing.id, data.title, data.author, format.name, data.createdAt, record.updatedAt)
        return true
    }

    private suspend fun applyProgress(record: SyncRecord, device: String): Boolean {
        if (record.deleted) return false
        val data = record.data?.decodeOrNull(ProgressData.serializer()) ?: return false
        if (data.progress.isNaN() || data.progress !in 0f..1f || data.location.isEmpty()) return false
        val book = dao.bookByHash(record.id) ?: return false
        val local = book.progressRecord(device)
        if (local != null && SyncMerge.compare(local, record) >= 0) return false
        dao.updateProgress(book.id, data.location, data.progress, record.updatedAt)
        return true
    }

    private suspend fun deleteBook(record: SyncRecord, device: String, obsoleteFiles: MutableList<File>): Boolean {
        val existing = dao.bookByHash(record.id) ?: return false
        if (SyncMerge.compare(existing.record(device), record) >= 0) return false
        dao.deleteBook(existing.id)
        dao.upsertTombstone(SyncTombstoneEntity(SyncTombstoneEntity.KIND_BOOK, record.id, record.updatedAt))
        obsoleteFiles += File(existing.filePath)
        existing.coverPath?.let { obsoleteFiles += File(it) }
        return true
    }

    private suspend fun upsertGroup(
        record: SyncRecord,
        device: String,
        tombstones: Map<Pair<String, String>, SyncTombstoneEntity>,
    ): Boolean {
        val data = record.data?.decodeOrNull(GroupData.serializer()) ?: return false
        if (data.name.isBlank()) return false
        val existing = dao.groupByUuid(record.id)
        if (existing == null) {
            val tombstone = tombstones[SyncTombstoneEntity.KIND_GROUP to record.id]
            if (tombstone != null && SyncMerge.compare(tombstone.record(device), record) >= 0) return false
        } else if (SyncMerge.compare(existing.record(device), record) >= 0) {
            return false
        }
        // The parent has its own record and clock; keep it.
        dao.upsertGroup(
            existing?.copy(name = data.name, createdAt = data.createdAt, updatedAt = record.updatedAt)
                ?: BookGroupEntity(record.id, data.name, data.createdAt, record.updatedAt),
        )
        dao.deleteTombstone(SyncTombstoneEntity.KIND_GROUP, record.id)
        return true
    }

    /**
     * Removes the group. Its books keep pointing at it and so show as ungrouped; the device
     * that deleted it also published their new (empty) memberships.
     */
    private suspend fun deleteGroup(record: SyncRecord, device: String): Boolean {
        val existing = dao.groupByUuid(record.id) ?: return false
        if (SyncMerge.compare(existing.record(device), record) >= 0) return false
        dao.deleteGroup(record.id)
        dao.upsertTombstone(SyncTombstoneEntity(SyncTombstoneEntity.KIND_GROUP, record.id, record.updatedAt))
        return true
    }

    private suspend fun applyBookGroup(record: SyncRecord, device: String): Boolean {
        if (record.deleted) return false
        val data = record.data?.decodeOrNull(BookGroupData.serializer()) ?: return false
        val book = dao.bookByHash(record.id) ?: return false
        val local = book.groupRecord(device)
        if (local != null && SyncMerge.compare(local, record) >= 0) return false
        dao.updateBookGroup(book.id, data.group, record.updatedAt)
        return true
    }

    private suspend fun applyGroupParent(record: SyncRecord, device: String): Boolean {
        if (record.deleted) return false
        val data = record.data?.decodeOrNull(GroupParentData.serializer()) ?: return false
        val group = dao.groupByUuid(record.id) ?: return false
        val local = group.parentRecord(device)
        if (local != null && SyncMerge.compare(local, record) >= 0) return false
        dao.updateGroupParent(group.uuid, data.parent, record.updatedAt)
        return true
    }

    private suspend fun applyBookHidden(record: SyncRecord, device: String): Boolean {
        if (record.deleted) return false
        val data = record.data?.decodeOrNull(BookHiddenData.serializer()) ?: return false
        val book = dao.bookByHash(record.id) ?: return false
        val local = book.hiddenRecord(device)
        if (local != null && SyncMerge.compare(local, record) >= 0) return false
        dao.updateBookHidden(book.id, data.hidden, record.updatedAt)
        return true
    }

    private suspend fun applyAnnotationTags(record: SyncRecord, device: String): Boolean {
        if (record.deleted) return false
        val data = record.data?.decodeOrNull(AnnotationTagsData.serializer()) ?: return false
        // Tags of an annotation this device does not have (yet, or any more) are not applied.
        val annotation = dao.annotationByUuid(record.id) ?: return false
        val local = annotation.tagsRecord(tagDao.rawTags(annotation.id), device)
        if (local != null && SyncMerge.compare(local, record) >= 0) return false
        // Unused tags are pruned once at the end of apply() (this record counts as applied).
        tagDao.replaceTagsKeepingUnused(annotation.id, AnnotationTags.normalizeAll(data.tags), record.updatedAt)
        return true
    }

    private suspend fun deleteAnnotation(record: SyncRecord): Boolean {
        dao.annotationByUuid(record.id) ?: return false
        dao.deleteAnnotation(record.id)
        dao.upsertTombstone(SyncTombstoneEntity(SyncTombstoneEntity.KIND_ANNOTATION, record.id, record.updatedAt))
        return true
    }

    private suspend fun upsertAnnotation(
        record: SyncRecord,
        device: String,
        tombstones: Map<Pair<String, String>, SyncTombstoneEntity>,
        extra: MutableList<SyncRecord>,
    ): Boolean {
        val data = record.data?.decodeOrNull(AnnotationData.serializer()) ?: return false
        if (AnnotationType.entries.none { it.name == data.type } || data.position.isNaN()) return false
        // Deletion always wins for annotations.
        if ((SyncTombstoneEntity.KIND_ANNOTATION to record.id) in tombstones) return false
        // Annotations of books this device does not have stay in the cloud until it does.
        val book = dao.bookByHash(data.book) ?: return false
        val existing = dao.annotationByUuid(record.id)
        if (existing != null && SyncMerge.compare(existing.record(data.book, device), record) >= 0) return false

        // Two devices marked the same range independently: keep one deterministically
        // (later edit, then larger id) and delete the other everywhere.
        val occupant = dao.annotationByRange(book.id, data.type, data.cfi)?.takeIf { it.uuid != record.id }
        if (occupant != null) {
            val occupantWins = occupant.updatedAt > record.updatedAt ||
                (occupant.updatedAt == record.updatedAt && occupant.uuid > record.id)
            if (occupantWins) {
                dao.upsertTombstone(SyncTombstoneEntity(SyncTombstoneEntity.KIND_ANNOTATION, record.id, clock()))
                extra += tombstone(RecordKind.ANNOTATION, record.id, device)
                existing?.let { dao.deleteAnnotation(it.uuid) }
                return existing != null
            }
            dao.deleteAnnotation(occupant.uuid)
            dao.upsertTombstone(SyncTombstoneEntity(SyncTombstoneEntity.KIND_ANNOTATION, occupant.uuid, clock()))
            extra += tombstone(RecordKind.ANNOTATION, occupant.uuid, device)
        }

        val entity = AnnotationEntity(
            id = existing?.id ?: 0,
            bookId = book.id,
            type = data.type,
            cfi = data.cfi,
            text = data.text,
            chapter = data.chapter,
            color = data.color,
            note = data.note,
            position = data.position,
            createdAt = data.createdAt,
            updatedAt = record.updatedAt,
            uuid = record.id,
            // Tags are their own record (RecordKind.ANNOTATION_TAGS) with their own clock.
            tagsUpdatedAt = existing?.tagsUpdatedAt ?: 0,
        )
        if (existing != null) dao.updateAnnotation(entity) else dao.insertAnnotation(entity)
        return true
    }

    private fun tombstone(kind: String, id: String, device: String) =
        SyncRecord(kind, id, clock(), device, deleted = true)
}

// --- Row ↔ record ------------------------------------------------------------------------------

internal fun BookEntity.record(device: String) = SyncRecord(
    kind = RecordKind.BOOK,
    id = fileHash,
    updatedAt = updatedAt,
    device = device,
    data = BookData(title, author, format, createdAt).toJsonObject(BookData.serializer()),
)

internal fun BookEntity.progressRecord(device: String): SyncRecord? {
    val readAt = lastReadAt ?: return null
    val location = lastLocation?.takeIf { it.isNotEmpty() } ?: return null
    return SyncRecord(
        kind = RecordKind.PROGRESS,
        id = fileHash,
        updatedAt = readAt,
        device = device,
        data = ProgressData(location, progress).toJsonObject(ProgressData.serializer()),
    )
}

/** The book's group membership; null until the book was first put in (or out of) a group. */
internal fun BookEntity.groupRecord(device: String): SyncRecord? {
    if (groupUpdatedAt <= 0) return null
    return SyncRecord(
        kind = RecordKind.BOOK_GROUP,
        id = fileHash,
        updatedAt = groupUpdatedAt,
        device = device,
        data = BookGroupData(groupUuid).toJsonObject(BookGroupData.serializer()),
    )
}

/** Whether the book is private; null until it was first made private (or public again). */
internal fun BookEntity.hiddenRecord(device: String): SyncRecord? {
    if (hiddenUpdatedAt <= 0) return null
    return SyncRecord(
        kind = RecordKind.BOOK_HIDDEN,
        id = fileHash,
        updatedAt = hiddenUpdatedAt,
        device = device,
        data = BookHiddenData(hidden).toJsonObject(BookHiddenData.serializer()),
    )
}

/** That the book's file was replaced by one with other chapters. */
internal fun BookReplacementEntity.record(device: String) = SyncRecord(
    kind = RecordKind.BOOK_REPLACED,
    id = oldHash,
    updatedAt = updatedAt,
    device = device,
    data = BookReplacedData(newHash, oldLayout, newLayout).toJsonObject(BookReplacedData.serializer()),
)

internal fun BookGroupEntity.record(device: String) = SyncRecord(
    kind = RecordKind.GROUP,
    id = uuid,
    updatedAt = updatedAt,
    device = device,
    data = GroupData(name, createdAt).toJsonObject(GroupData.serializer()),
)

/** The folder the group sits in; null until the group was first moved (or created inside another). */
internal fun BookGroupEntity.parentRecord(device: String): SyncRecord? {
    if (parentUpdatedAt <= 0) return null
    return SyncRecord(
        kind = RecordKind.GROUP_PARENT,
        id = uuid,
        updatedAt = parentUpdatedAt,
        device = device,
        data = GroupParentData(parentUuid).toJsonObject(GroupParentData.serializer()),
    )
}

internal fun AnnotationEntity.record(bookHash: String, device: String) = SyncRecord(
    kind = RecordKind.ANNOTATION,
    id = uuid,
    updatedAt = updatedAt,
    device = device,
    data = AnnotationData(
        book = bookHash,
        type = type,
        cfi = cfi,
        text = text,
        chapter = chapter,
        color = color,
        note = note,
        position = position,
        createdAt = createdAt,
    ).toJsonObject(AnnotationData.serializer()),
)

/** The annotation's tag set; null until its tags were first edited. */
internal fun AnnotationEntity.tagsRecord(tags: List<String>, device: String): SyncRecord? {
    if (tagsUpdatedAt <= 0) return null
    return SyncRecord(
        kind = RecordKind.ANNOTATION_TAGS,
        id = uuid,
        updatedAt = tagsUpdatedAt,
        device = device,
        data = AnnotationTagsData(tags.sorted()).toJsonObject(AnnotationTagsData.serializer()),
    )
}

internal fun SyncTombstoneEntity.record(device: String) =
    SyncRecord(kind, syncId, deletedAt, device, deleted = true)
