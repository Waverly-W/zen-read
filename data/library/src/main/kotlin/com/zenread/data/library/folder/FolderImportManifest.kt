package com.zenread.data.library.folder

import com.zenread.data.library.ImportFailure
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * One folder import: what to import and how far it got (docs/folder-import.md §3.2). Each book's
 * result is saved as it comes, so an import stopped by the system resumes at the first
 * [Status.PENDING].
 */
@Serializable
data class FolderImportManifest(
    val id: String,
    val treeUri: String,
    val rootName: String,
    val placement: FolderPlacement,
    /** The shelf folder that was open when the import started; null for the top level. */
    val parentGroupId: String?,
    val entries: List<Entry>,
    val skippedSmallTxt: Int = 0,
    val skippedOther: Int = 0,
    val truncated: Boolean = false,
    val createdAt: Long,
    /** Set once the import is over, whether it ran through or stopped early. */
    val finished: Boolean = false,
    val stop: StopReason? = null,
    /** The library has shown the result. */
    val reported: Boolean = false,
) {
    @Serializable
    data class Entry(
        val documentId: String,
        val name: String,
        val dir: String,
        val size: Long,
        val status: Status = Status.PENDING,
        val bookId: Long? = null,
        val failure: ImportFailure? = null,
    )

    @Serializable
    enum class Status { PENDING, IMPORTED, DUPLICATE, FAILED }

    @Serializable
    enum class StopReason {
        CANCELLED,

        /** Several files in a row could not be opened: the folder is gone or its storage removed. */
        UNREACHABLE,
        NO_SPACE,
    }

    val total: Int get() = entries.size
    val done: Int get() = entries.count { it.status != Status.PENDING }
    fun count(status: Status): Int = entries.count { it.status == status }

    companion object {
        fun create(
            id: String,
            scan: FolderScan,
            includeSubfolders: Boolean,
            placement: FolderPlacement,
            parentGroupId: String?,
            now: Long,
        ) = FolderImportManifest(
            id = id,
            treeUri = scan.treeUri,
            rootName = scan.rootName,
            placement = placement,
            parentGroupId = parentGroupId,
            entries = scan.books(includeSubfolders).map { Entry(it.documentId, it.name, it.dir, it.size) },
            skippedSmallTxt = scan.skipped(includeSubfolders, SkipReason.SMALL_TXT),
            skippedOther = scan.skipped(includeSubfolders, SkipReason.OTHER),
            truncated = scan.truncated,
            createdAt = now,
        )
    }
}

/**
 * Manifests as JSON files in one directory (`files/folder-import/`). Writes replace the file
 * atomically and are serialized, so a reader never sees half a manifest. File work runs on the IO
 * dispatcher.
 *
 * The result of one book ([record]) is a line appended to `<id>.log` instead: a folder may hold
 * thousands of books, and rewriting the whole list after each took longer the more there were.
 * Reading applies the log over the manifest, and the next whole write absorbs it.
 */
class FolderImportStore(private val dir: File) {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private fun file(id: String) = File(dir, "$id.json")
    private fun log(id: String) = File(dir, "$id.log")

    private suspend fun <T> locked(block: () -> T): T = withContext(Dispatchers.IO) { mutex.withLock { block() } }

    suspend fun write(manifest: FolderImportManifest) = locked { writeUnlocked(manifest) }

    /** Saves the result of entry [index] of manifest [id]. */
    suspend fun record(id: String, index: Int, entry: FolderImportManifest.Entry) = locked {
        // The line break comes first, so a line cut short by the process dying spoils no other.
        log(id).appendText("\n" + json.encodeToString(Result.serializer(), Result(index, entry)))
    }

    suspend fun read(id: String): FolderImportManifest? = locked { readUnlocked(id) }

    /** Reads, changes and writes manifest [id] in one step; null when there is none. */
    suspend fun update(id: String, transform: (FolderImportManifest) -> FolderImportManifest): FolderImportManifest? =
        locked { readUnlocked(id)?.let(transform)?.also(::writeUnlocked) }

    suspend fun all(): List<FolderImportManifest> = locked {
        dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { readUnlocked(it.name.removeSuffix(".json")) }
            .sortedBy { it.createdAt }
    }

    suspend fun delete(id: String) = locked {
        log(id).delete()
        file(id).delete()
    }

    private fun writeUnlocked(manifest: FolderImportManifest) {
        dir.mkdirs()
        val tmp = File(dir, "${manifest.id}.json.tmp")
        tmp.writeText(json.encodeToString(FolderImportManifest.serializer(), manifest))
        if (!tmp.renameTo(file(manifest.id))) {
            tmp.copyTo(file(manifest.id), overwrite = true)
            tmp.delete()
        }
        // Dying before this is harmless: the manifest holds these results, applying them again changes nothing.
        log(manifest.id).delete()
    }

    private fun readUnlocked(id: String): FolderImportManifest? {
        val f = file(id)
        if (!f.exists()) return null
        val manifest = runCatching { json.decodeFromString(FolderImportManifest.serializer(), f.readText()) }.getOrNull()
        return manifest?.let(::withLog)
    }

    private fun withLog(manifest: FolderImportManifest): FolderImportManifest {
        val log = log(manifest.id).takeIf { it.exists() } ?: return manifest
        val entries = manifest.entries.toMutableList()
        log.forEachLine { line ->
            val result = runCatching { json.decodeFromString(Result.serializer(), line) }.getOrNull() ?: return@forEachLine
            if (result.index in entries.indices) entries[result.index] = result.entry
        }
        return manifest.copy(entries = entries)
    }

    @Serializable
    private data class Result(val index: Int, val entry: FolderImportManifest.Entry)
}
