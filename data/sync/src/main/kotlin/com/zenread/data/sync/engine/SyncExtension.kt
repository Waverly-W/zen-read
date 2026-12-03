package com.zenread.data.sync.engine

import com.zenread.data.sync.transport.RemoteEntry
import com.zenread.data.sync.transport.SyncTransport
import com.zenread.data.sync.transport.checkRelativePath
import kotlinx.coroutines.flow.Flow

/**
 * Data another module syncs through the same cloud folder (for example AI reader comments in
 * `data:ai`), bound into a `Set<SyncExtension>` with `@Binds @IntoSet`.
 *
 * An extension takes part in two steps of every sync:
 * - **Records**: its own [kinds] of [SyncRecord] go through the shared log with the library's
 *   records and are merged the same way ([SyncMerge]). Use them for small user state with a
 *   clock (switches, likes). Older app versions keep these records but never apply them.
 * - **Files**: [syncFiles] runs after the log step with a [SyncFolder] rooted at
 *   `ZenRead/v1/<name>/`, for content too large or too numerous for the log.
 */
interface SyncExtension {
    /** Folder name under `ZenRead/v1/`: lower-case letters only, not a name the engine uses. */
    val name: String

    /** Record kinds this extension owns; must not collide with [RecordKind.KNOWN]. */
    val kinds: Set<String>

    /** Emits after local changes that should be synced soon (debounced by the scheduler). */
    val changes: Flow<Unit>

    /** Every local row of [kinds] as a record (with its local clock). */
    suspend fun snapshot(device: String): List<SyncRecord>

    /**
     * Applies remote versions of [kinds] that won the merge; like [SyncLocalStore.apply], each
     * one is compared again with the current local row before it is written.
     */
    suspend fun apply(records: List<SyncRecord>, device: String): ApplyResult

    /** Exchanges files with the cloud. Returns how many files were downloaded and uploaded. */
    suspend fun syncFiles(folder: SyncFolder, device: String): FileReport

    data class FileReport(val downloaded: Int = 0, val uploaded: Int = 0)
}

/**
 * The part of the cloud folder that belongs to one [SyncExtension]: `ZenRead/v1/<name>/`.
 * Paths are relative to it and checked, so an extension cannot reach the log or books.
 */
class SyncFolder internal constructor(private val transport: SyncTransport, val root: String) {
    private fun path(relative: String): String {
        if (relative.isEmpty()) return root
        checkRelativePath(relative)
        return "$root/$relative"
    }

    /** Children of a directory; null when it does not exist (S3 may return an empty list). */
    suspend fun list(relative: String = ""): List<RemoteEntry>? =
        transport.list(path(relative))?.filterNot { RemoteLayout.isIgnorable(it.name) }

    suspend fun stat(relative: String): RemoteEntry? = transport.stat(path(relative))

    suspend fun read(relative: String, maxBytes: Long = MAX_FILE_BYTES): ByteArray? = transport.read(path(relative), maxBytes)

    /** Writes a file atomically, creating its parent directories. */
    suspend fun write(relative: String, bytes: ByteArray, contentType: String = SyncTransport.CONTENT_TYPE_JSON) {
        val full = path(relative)
        transport.ensureDirectory(full.substringBeforeLast('/'))
        transport.write(full, bytes, contentType)
    }

    suspend fun delete(relative: String) = transport.delete(path(relative))

    companion object {
        const val MAX_FILE_BYTES = 16L * 1024 * 1024
    }
}

/**
 * A remote file's version as far as listings tell: the ETag when the server gives one, else
 * size and modification time. Extensions store it to skip reading files that did not change.
 */
val RemoteEntry.versionTag: String get() = etag?.takeIf { it.isNotBlank() } ?: "${size ?: -1}:${modifiedAt ?: -1}"
