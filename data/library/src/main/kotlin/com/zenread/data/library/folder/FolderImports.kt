package com.zenread.data.library.folder

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.zenread.data.library.BookGroupRepository
import com.zenread.data.library.BookImporter
import com.zenread.data.library.ImportFailure
import com.zenread.data.library.ImportOutcome
import com.zenread.data.library.folder.FolderImportManifest.Status
import com.zenread.data.library.folder.FolderImportManifest.StopReason
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/** A folder import in progress, for the library's progress card. */
data class FolderImportProgress(
    val id: String,
    val rootName: String,
    val done: Int,
    val total: Int,
    /** The file being imported; null before the first and after the last. */
    val current: String?,
)

/**
 * Imports every book in a picked folder in the background (docs/folder-import.md): scan, then a
 * [FolderImportWorker] that imports the books one by one, files them into shelf folders and
 * records each result in a [FolderImportStore], so it resumes where it stopped.
 */
@Singleton
class FolderImports @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scanner: FolderScanner,
    private val importer: BookImporter,
    private val groups: BookGroupRepository,
) {
    private val store = FolderImportStore(File(context.filesDir, "folder-import"))
    private val workManager get() = WorkManager.getInstance(context)

    /** See [FolderScanner.scan]: [stop] ends the search early with the books found so far. */
    suspend fun scan(
        treeUri: Uri,
        stop: StateFlow<Boolean>? = null,
        onProgress: (FolderScanProgress) -> Unit = {},
    ): FolderScan = scanner.scan(treeUri, stop, onProgress)

    /** Bytes free in app storage, where imported books are copied. */
    fun freeBytes(): Long = context.filesDir.usableSpace

    /**
     * Starts importing the books of [scan]; false when another folder import is still running
     * (one at a time, docs/folder-import.md §3.1).
     */
    suspend fun start(
        scan: FolderScan,
        includeSubfolders: Boolean,
        placement: FolderPlacement,
        parentGroupId: String?,
    ): Boolean {
        if (running()) return false
        val tree = Uri.parse(scan.treeUri)
        // The picker's grant ends with the process; the import may outlive it (§2.4).
        runCatching {
            context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.onFailure { Log.w(TAG, "No persistable grant for $tree", it) }
        // A new import replaces the last one's result.
        store.all().filter { it.finished }.forEach { store.delete(it.id) }
        val id = UUID.randomUUID().toString()
        store.write(
            FolderImportManifest.create(id, scan, includeSubfolders, placement, parentGroupId, System.currentTimeMillis()),
        )
        val request = OneTimeWorkRequestBuilder<FolderImportWorker>()
            .setInputData(workDataOf(FolderImportWorker.KEY_ID to id))
            .addTag(TAG_ID_PREFIX + id)
            .build()
        workManager.enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.KEEP, request)
        return true
    }

    fun cancel() {
        workManager.cancelUniqueWork(UNIQUE_WORK)
    }

    /** The running folder import, or null. */
    fun progress(): Flow<FolderImportProgress?> = flow {
        // The worker reports its counts; the manifest is only read again until it does.
        var known: FolderImportManifest? = null
        val progress = workManager.getWorkInfosForUniqueWorkFlow(UNIQUE_WORK)
            .map { infos ->
                val info = infos.lastOrNull { !it.state.isFinished } ?: return@map null
                val id = info.manifestId() ?: return@map null
                val data = info.progress
                val counted = FolderImportWorker.KEY_DONE in data.keyValueMap && FolderImportWorker.KEY_TOTAL in data.keyValueMap
                val manifest = known?.takeIf { counted && it.id == id }
                    ?: store.read(id)?.also { known = it }
                    ?: return@map null
                FolderImportProgress(
                    id = id,
                    rootName = manifest.rootName,
                    done = data.getInt(FolderImportWorker.KEY_DONE, manifest.done),
                    total = data.getInt(FolderImportWorker.KEY_TOTAL, manifest.total),
                    current = data.getString(FolderImportWorker.KEY_CURRENT),
                )
            }
            .distinctUntilChanged()
        emitAll(progress)
    }

    /**
     * Wraps up imports that ended without the worker saying so (cancelled, failed, or never run),
     * returns their grants, and hands back the latest result the library has not shown yet,
     * marking it shown. Call when no import is running, e.g. when [progress] turns null.
     */
    suspend fun takeResult(): FolderImportManifest? {
        val now = System.currentTimeMillis()
        for (manifest in store.all().filter { !it.finished }) {
            val infos = workManager.getWorkInfosByTagFlow(TAG_ID_PREFIX + manifest.id).first()
            val ended = when {
                infos.isEmpty() -> now - manifest.createdAt > STALE_MS
                else -> infos.all { it.state.isFinished }
            }
            if (!ended) continue
            val cancelled = infos.isEmpty() || infos.any { it.state == WorkInfo.State.CANCELLED }
            finish(manifest.id, if (cancelled) StopReason.CANCELLED else null)
        }
        val latest = store.all().lastOrNull { it.finished && !it.reported } ?: return null
        return store.update(latest.id) { it.copy(reported = true) }
    }

    /** A finished import's details, for the result panel. */
    suspend fun result(id: String): FolderImportManifest? = store.read(id)

    private suspend fun running(): Boolean =
        workManager.getWorkInfosForUniqueWorkFlow(UNIQUE_WORK).first().any { !it.state.isFinished }

    private fun WorkInfo.manifestId(): String? =
        tags.firstOrNull { it.startsWith(TAG_ID_PREFIX) }?.removePrefix(TAG_ID_PREFIX)

    /** The worker's part: imports every pending entry of manifest [id]. */
    internal suspend fun run(id: String, onProgress: suspend (FolderImportManifest, String?) -> Unit) {
        var manifest = store.read(id) ?: return
        if (manifest.finished) return
        val tree = Uri.parse(manifest.treeUri)
        val placer = FolderPlacer(
            placement = manifest.placement,
            rootName = manifest.rootName,
            parentGroupId = manifest.parentGroupId,
            exists = { groups.get(it) != null },
            findOrCreate = { name, parent -> groups.findOrCreate(name, parent).id },
        )
        val entries = manifest.entries.toMutableList()
        var missingInRow = 0
        var stop: StopReason? = null
        for (index in entries.indices) {
            val entry = entries[index]
            if (entry.status != Status.PENDING) continue
            currentCoroutineContext().ensureActive()
            onProgress(manifest, entry.name)
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, entry.documentId)
            val updated = when (val outcome = importer.importDocument(uri, entry.name)) {
                is ImportOutcome.Imported -> {
                    // A synced book whose file this supplied stays where it is.
                    if (!outcome.restored) placer.groupFor(entry.dir)?.let { groups.move(listOf(outcome.bookId), it) }
                    entry.copy(status = Status.IMPORTED, bookId = outcome.bookId)
                }
                is ImportOutcome.Duplicate -> entry.copy(status = Status.DUPLICATE, bookId = outcome.bookId)
                is ImportOutcome.Unsupported -> entry.copy(status = Status.FAILED, failure = ImportFailure.UNREADABLE)
                is ImportOutcome.Failed -> entry.copy(status = Status.FAILED, failure = outcome.kind)
            }
            entries[index] = updated
            manifest = manifest.copy(entries = entries.toList())
            store.record(id, index, updated)
            missingInRow = if (updated.failure == ImportFailure.MISSING) missingInRow + 1 else 0
            if (missingInRow >= UNREACHABLE_AFTER) {
                stop = StopReason.UNREACHABLE
                break
            }
            if (updated.failure == ImportFailure.NO_SPACE) {
                stop = StopReason.NO_SPACE
                break
            }
        }
        onProgress(manifest, null)
        finish(id, stop)
    }

    private suspend fun finish(id: String, stop: StopReason?) {
        val manifest = store.update(id) { it.copy(finished = true, stop = it.stop ?: stop) } ?: return
        val stillUsed = store.all().any { !it.finished && it.treeUri == manifest.treeUri }
        if (!stillUsed) {
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    Uri.parse(manifest.treeUri),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
    }

    internal companion object {
        const val TAG = "FolderImports"
        const val UNIQUE_WORK = "folder-import"
        const val TAG_ID_PREFIX = "folder-import:"

        /** This many unopenable files in a row stop the import: the folder is gone (§5). */
        const val UNREACHABLE_AFTER = 5

        /** A manifest with no work after this long was never enqueued (the app died in between). */
        const val STALE_MS = 60_000L
    }
}
