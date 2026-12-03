package com.zenread.data.ai.comments

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.zenread.data.sync.engine.ApplyResult
import com.zenread.data.sync.engine.SyncExtension
import com.zenread.data.sync.engine.SyncFolder
import com.zenread.data.sync.engine.SyncJson
import com.zenread.data.sync.engine.SyncMerge
import com.zenread.data.sync.engine.SyncRecord
import com.zenread.data.sync.engine.versionTag
import com.zenread.data.sync.transport.RemoteEntry
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * 书友圈 across devices, through the library's WebDAV / S3 sync (docs/ai-comments.md §16):
 *
 * - **Log records**: the per-book switch and overrides ([KIND_BOOK], clock
 *   `book_ai_comments.updatedAt`), the reader's like / hide of each comment ([KIND_MARK],
 *   clock `comment.markedAt`) and the reader's personas ([KIND_PERSONA], clock `persona.updatedAt`).
 * - **Files** under `ZenRead/v1/comments/<book>/` ([CommentPacks]): generated chapters and the
 *   story memory, so a chapter is generated once and read everywhere.
 *
 * Budget ledgers stay per device; so do generation jobs (two devices reading the same new
 * chapter at the same moment can still both generate it; the first one generated is kept).
 */
@Singleton
class CommentsSync @Inject constructor(private val db: CommentsDatabase) : SyncExtension {
    private val dao get() = db.dao()

    /** `ai_comments.db` runs on the bundled SQLite driver, where Room's `withTransaction` is not available. */
    private suspend fun <T> transaction(block: suspend () -> T): T = db.useWriterConnection { it.immediateTransaction { block() } }

    override val name = "comments"

    override val kinds = setOf(KIND_BOOK, KIND_MARK, KIND_PERSONA)

    override val changes: Flow<Unit> =
        db.invalidationTracker.createFlow("book_ai_comments", "comment", "chapter_state", "book_memory", "persona", emitInitialState = false).map { }

    override suspend fun snapshot(device: String): List<SyncRecord> = transaction {
        buildList {
            dao.books().filter { it.updatedAt > 0 }.forEach { add(it.record(device)) }
            dao.markedComments().forEach { add(markRecord(it.id, MarkData(it.fileHash, it.liked, it.hidden), it.markedAt, device)) }
            dao.pendingMarks().forEach { add(markRecord(it.id, MarkData(it.fileHash, it.liked, it.hidden), it.markedAt, device)) }
            dao.personas().forEach { row -> row.record(device)?.let(::add) }
        }
    }

    override suspend fun apply(records: List<SyncRecord>, device: String): ApplyResult {
        var applied = 0
        transaction {
            for (record in records) {
                if (record.deleted) continue
                val changed = when (record.kind) {
                    KIND_BOOK -> applyBook(record, device)
                    KIND_MARK -> applyMark(record, device)
                    KIND_PERSONA -> applyPersona(record, device)
                    else -> false
                }
                if (changed) applied++
            }
        }
        return ApplyResult(applied, emptyList())
    }

    private suspend fun applyBook(record: SyncRecord, device: String): Boolean {
        val data = record.decode(BookData.serializer()) ?: return false
        val local = dao.book(record.id)
        if (local != null && local.updatedAt > 0 && SyncMerge.compare(local.record(device), record) >= 0) return false
        if (local != null && data.castVersion > local.castVersion) {
            // 「清除已生成」 on another device: this device's copies are of the old circle too.
            dao.resetBook(record.id)
        }
        dao.upsertBook(
            BookCommentsEntity(
                fileHash = record.id,
                bookId = local?.bookId ?: 0,
                enabled = data.enabled,
                lookahead = data.lookahead,
                density = data.density,
                castVersion = data.castVersion,
                updatedAt = record.updatedAt,
            ),
        )
        return true
    }

    private suspend fun applyMark(record: SyncRecord, device: String): Boolean {
        val data = record.decode(MarkData.serializer()) ?: return false
        val comment = dao.comment(record.id)
        if (comment == null) {
            val pending = dao.pendingMark(record.id)
            if (pending != null && SyncMerge.compare(markRecord(pending.id, MarkData(pending.fileHash, pending.liked, pending.hidden), pending.markedAt, device), record) >= 0) return false
            dao.upsertPendingMark(PendingMarkEntity(record.id, data.book, data.liked, data.hidden, record.updatedAt))
            return true
        }
        if (comment.markedAt > 0 && SyncMerge.compare(markRecord(comment.id, MarkData(comment.fileHash, comment.liked, comment.hidden), comment.markedAt, device), record) >= 0) return false
        dao.mark(comment.id, data.liked, data.hidden, likesWith(comment, data.liked), record.updatedAt)
        return true
    }

    private suspend fun applyPersona(record: SyncRecord, device: String): Boolean {
        val id = record.id.toIntOrNull() ?: return false
        val data = record.decode(PersonaData.serializer()) ?: return false
        if (data.language !in PersonaCatalog.LANGUAGES) return false
        val persona = data.persona?.let { PersonaPool.parseOne(it.toString()) }
        if (persona == null && !data.deleted) return false
        val local = dao.persona(id)
        if (local != null && local.record(device)?.let { SyncMerge.compare(it, record) >= 0 } == true) return false
        dao.upsertPersona(
            PersonaEntity(
                id = id,
                language = data.language,
                data = persona?.let { PersonaPool.encode(it.copy(id = id)).toString() } ?: local?.data ?: "{}",
                custom = data.custom,
                enabled = data.enabled,
                pinned = data.pinned,
                deleted = data.deleted,
                updatedAt = record.updatedAt,
            ),
        )
        return true
    }

    override suspend fun syncFiles(folder: SyncFolder, device: String): SyncExtension.FileReport {
        var downloaded = 0
        var uploaded = 0
        for (book in dao.books().filter { it.enabled }) {
            val (d, u) = syncBook(folder, book)
            downloaded += d
            uploaded += u
        }
        return SyncExtension.FileReport(downloaded, uploaded)
    }

    /**
     * One book: a file is read only when its listed version changed since we last saw it, and
     * written only when the merge of local and remote differs from what the cloud has. When the
     * remote file did not change, everything in it is already here, so local changes are
     * uploaded without reading it first.
     */
    private suspend fun syncBook(folder: SyncFolder, book: BookCommentsEntity): Pair<Int, Int> {
        val hash = book.fileHash
        val entries = folder.list(hash).orEmpty().filter { !it.isDirectory }.associateBy { it.name }
        val seen = dao.syncFiles(hash).associate { it.name to it.remoteTag }
        val epoch = book.castVersion
        var downloaded = 0
        var uploaded = 0

        val chapters = dao.chapters(hash).filter { it.status in CommentGenerator.FINISHED }
        val packs = (chapters.map { CommentPacks.packOf(it.section) } + entries.keys.mapNotNull(CommentPacks::packNumber)).toSortedSet()
        for (pack in packs) {
            val name = CommentPacks.fileName(pack)
            val entry = entries[name]
            val localRows = chapters.filter { CommentPacks.packOf(it.section) == pack }
            val remoteChanged = entry != null && entry.versionTag != seen[name]
            val localDirty = localRows.any { !it.remote }
            if (!remoteChanged && !localDirty) continue
            val remote = if (remoteChanged) folder.read("$hash/$name")?.let(CommentPacks::decode) else null
            if (remote != null && remote.epoch > epoch) continue // our switch record is behind; next sync
            val remoteChapters = remote?.takeIf { it.epoch == epoch }?.chapters
            val local = transaction {
                localRows.map { it.toPack(dao.generatedComments(hash, it.section)) }
            }
            val merge = CommentPacks.merge(local, remoteChapters)
            if (merge.toImport.isNotEmpty()) {
                importChapters(hash, merge.toImport)
                downloaded++
            }
            // A file of an older circle (remoteChapters null) is never "in sync".
            if (entry != null && remoteChapters != null && !merge.uploadNeeded(remoteChapters)) {
                dao.upsertSyncFile(SyncFileEntity(hash, name, entry.versionTag))
                for (c in merge.merged) dao.markChapterRemote(hash, c.section, c.version, c.updatedAt)
                continue
            }
            if (merge.merged.isEmpty()) {
                if (entry != null) folder.delete("$hash/$name")
                dao.deleteSyncFile(hash, name)
                continue
            }
            folder.write("$hash/$name", CommentPacks.encode(PackFile(epoch = epoch, chapters = merge.merged)))
            uploaded++
            remember(folder, hash, name)
            for (c in merge.merged) dao.markChapterRemote(hash, c.section, c.version, c.updatedAt)
        }

        val memory = dao.memory(hash)
        val memoryEntry = entries[CommentPacks.MEMORY]
        val remoteChanged = memoryEntry != null && memoryEntry.versionTag != seen[CommentPacks.MEMORY]
        if (remoteChanged || (memory != null && !memory.remote)) {
            val remote = if (remoteChanged) folder.read("$hash/${CommentPacks.MEMORY}")?.let(CommentPacks::decode) else null
            if (remote == null || remote.epoch <= epoch) {
                val remoteMemory = remote?.takeIf { it.epoch == epoch }?.memory
                val localMemory = memory?.toPack()
                val winner = when {
                    remoteMemory == null -> localMemory
                    localMemory == null -> remoteMemory
                    CommentPacks.compare(localMemory, remoteMemory) >= 0 -> localMemory
                    else -> remoteMemory
                }
                if (winner != null && winner == remoteMemory && winner != localMemory) {
                    dao.upsertMemory(winner.toEntity(hash))
                    downloaded++
                }
                if (winner != null && winner != remoteMemory) {
                    folder.write("$hash/${CommentPacks.MEMORY}", CommentPacks.encode(PackFile(epoch = epoch, memory = winner)))
                    uploaded++
                    remember(folder, hash, CommentPacks.MEMORY)
                } else if (memoryEntry != null) {
                    dao.upsertSyncFile(SyncFileEntity(hash, CommentPacks.MEMORY, memoryEntry.versionTag))
                }
                if (winner != null) dao.markMemoryRemote(hash, winner.updatedAt)
                if (winner == null && memoryEntry != null) {
                    // Only a stale memory of an older circle is left.
                    folder.delete("$hash/${CommentPacks.MEMORY}")
                    dao.deleteSyncFile(hash, CommentPacks.MEMORY)
                }
            }
        }
        return downloaded to uploaded
    }

    /** Stores the version of a file we just wrote, so the next sync does not read it back. */
    private suspend fun remember(folder: SyncFolder, hash: String, name: String) {
        val tag = runCatching { folder.stat("$hash/$name") }.getOrNull()?.let(RemoteEntry::versionTag)
        if (tag != null) dao.upsertSyncFile(SyncFileEntity(hash, name, tag)) else dao.deleteSyncFile(hash, name)
    }

    /** Replaces local chapters with the cloud's versions, keeping the reader's marks. */
    private suspend fun importChapters(hash: String, chapters: List<PackChapter>) = transaction {
        for (chapter in chapters) {
            val existing = dao.generatedComments(hash, chapter.section).associateBy { it.id }
            val incoming = chapter.comments.mapTo(HashSet()) { it.id }
            // Like regenerating: comments of the replaced version go, unless the reader liked them.
            dao.deleteComments(existing.values.filter { it.id !in incoming && !it.liked }.map { it.id })
            val rows = chapter.comments.map { c ->
                val row = c.toEntity(hash, chapter.section, chapter.version)
                val old = existing[c.id]
                val pending = if (old == null || old.markedAt == 0L) dao.pendingMark(c.id) else null
                when {
                    pending != null && pending.markedAt >= (old?.markedAt ?: 0) -> {
                        dao.deletePendingMark(c.id)
                        row.copy(liked = pending.liked, hidden = pending.hidden, markedAt = pending.markedAt)
                    }
                    old != null -> row.copy(liked = old.liked, hidden = old.hidden, markedAt = old.markedAt)
                    else -> row
                }.let { it.copy(likes = it.likes + if (it.liked) 1 else 0) }
            }
            dao.insertComments(rows)
            dao.upsertChapter(chapter.toEntity(hash))
        }
    }

    private fun BookCommentsEntity.record(device: String) = SyncRecord(
        kind = KIND_BOOK,
        id = fileHash,
        updatedAt = updatedAt,
        device = device,
        data = SyncJson.encodeToJsonElement(BookData.serializer(), BookData(enabled, lookahead, density, castVersion)).jsonObject,
    )

    /** Null for a row this version cannot read (nothing to send). */
    private fun PersonaEntity.record(device: String): SyncRecord? {
        val persona = if (deleted) null else runCatching { SyncJson.parseToJsonElement(data).jsonObject }.getOrNull() ?: return null
        return SyncRecord(
            kind = KIND_PERSONA,
            id = id.toString(),
            updatedAt = updatedAt,
            device = device,
            data = SyncJson.encodeToJsonElement(PersonaData.serializer(), PersonaData(language, custom, enabled, pinned, deleted, persona)).jsonObject,
        )
    }

    private fun markRecord(id: String, data: MarkData, at: Long, device: String) = SyncRecord(
        kind = KIND_MARK,
        id = id,
        updatedAt = at,
        device = device,
        data = SyncJson.encodeToJsonElement(MarkData.serializer(), data).jsonObject,
    )

    private fun <T> SyncRecord.decode(serializer: kotlinx.serialization.KSerializer<T>): T? =
        data?.let { runCatching { SyncJson.decodeFromJsonElement(serializer, it) }.getOrNull() }

    private fun likesWith(comment: CommentEntity, liked: Boolean): Int = when {
        liked == comment.liked -> comment.likes
        liked -> comment.likes + 1
        else -> (comment.likes - 1).coerceAtLeast(0)
    }

    /** `aicommentbook` record data: the per-book switch and overrides. */
    @Serializable
    data class BookData(
        val enabled: Boolean,
        val lookahead: Int? = null,
        val density: String? = null,
        /** Raised by 「清除已生成」; generated files of an older value are stale. */
        val castVersion: Int = 0,
    )

    /** `aicommentmark` record data: the reader's marks on one generated comment. */
    @Serializable
    data class MarkData(
        /** Book (file SHA-256). */
        val book: String,
        val liked: Boolean = false,
        val hidden: Boolean = false,
    )

    /** `aicommentpersona` record data: the reader's own persona or their version of a built-in one. */
    @Serializable
    data class PersonaData(
        val language: String,
        val custom: Boolean,
        val enabled: Boolean = true,
        val pinned: Boolean = false,
        /** A removed persona of their own, or a built-in one restored to the shipped version. */
        val deleted: Boolean = false,
        /** The persona in the entry format of `assets/personas`; absent when [deleted]. */
        val persona: JsonObject? = null,
    )

    companion object {
        const val KIND_BOOK = "aicommentbook"
        const val KIND_MARK = "aicommentmark"
        const val KIND_PERSONA = "aicommentpersona"
    }
}
