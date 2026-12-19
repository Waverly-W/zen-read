package com.zenread.data.library.folder

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.zenread.core.common.IoDispatcher
import com.zenread.data.library.BookImporter
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.Collator
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** How far a scan has got, for the 「正在查找书籍」 dialog. */
data class FolderScanProgress(
    val books: Int = 0,
    /** Folders listed so far, the picked one included. */
    val folders: Int = 0,
    /** The folder listed last, `"a/b"`; empty for the picked folder. */
    val current: String = "",
)

/**
 * Lists the books in a folder picked with `OpenDocumentTree`, subfolders included, without
 * reading any file (docs/folder-import.md §3.2). One provider query per folder: unlike
 * `DocumentFile.listFiles()`, it does not query again for every child.
 *
 * Several folders are listed at once: each query is a binder call into the provider, and slow
 * providers (SD cards, USB drives, cloud and network storage) spend most of the time waiting.
 */
class FolderScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    /**
     * [onProgress] is called after each folder, from a background thread. When [stop] turns
     * true, the scan ends at once with what it found so far ([FolderScan.stopped]). Cancellable.
     */
    suspend fun scan(
        treeUri: Uri,
        stop: StateFlow<Boolean>? = null,
        onProgress: (FolderScanProgress) -> Unit = {},
    ): FolderScan = withContext(io) {
        val resolver = context.contentResolver
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootName = resolver.query(
            DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId),
            arrayOf(Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?: rootId.substringAfterLast(':').substringAfterLast('/').ifBlank { rootId }

        val walk = Walk(treeUri)
        var stopped = false
        coroutineScope {
            val job = launch { walk.run(rootId, onProgress) }
            val watcher = stop?.let { flow ->
                launch {
                    flow.first { it }
                    stopped = true
                    job.cancel()
                }
            }
            job.join()
            watcher?.cancel()
        }
        ensureActive()
        assemble(treeUri.toString(), rootName, walk.entries(), walk.truncated, stopped && !walk.truncated)
    }

    /** One scan's traversal; its results stay readable after it is cancelled. */
    private inner class Walk(private val treeUri: Uri) {
        private val found = ArrayList<FolderScanEntry>()
        private val books = AtomicInteger()
        private val folders = AtomicInteger()
        private val gate = Semaphore(PARALLEL_QUERIES)

        @Volatile var truncated = false
            private set

        fun entries(): List<FolderScanEntry> = synchronized(found) { found.toList() }

        suspend fun run(rootId: String, onProgress: (FolderScanProgress) -> Unit) {
            coroutineScope { visit(this, rootId, "", 0, onProgress) }
        }

        /** Every folder is listed in [walk], so reaching a limit can end the whole walk. */
        private fun visit(walk: CoroutineScope, folderId: String, dir: String, depth: Int, onProgress: (FolderScanProgress) -> Unit) {
            walk.launch {
                val (entries, subfolders) = gate.withPermit { list(folderId, dir) }
                val total = synchronized(found) {
                    found += entries
                    books.addAndGet(entries.count { it is FolderScanEntry.Book })
                }
                onProgress(FolderScanProgress(total, folders.incrementAndGet(), dir))
                if (total >= FolderScan.MAX_BOOKS || folders.get() >= MAX_FOLDERS) {
                    truncated = true
                    walk.cancel()
                    return@launch
                }
                // A folder linked into itself (a symlink on shared storage) would nest forever.
                if (depth >= MAX_DEPTH) return@launch
                subfolders.forEach { (id, path) -> visit(walk, id, path, depth + 1, onProgress) }
            }
        }

        private suspend fun list(folderId: String, dir: String): Pair<List<FolderScanEntry>, List<Pair<String, String>>> {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, folderId)
            val entries = ArrayList<FolderScanEntry>()
            val subfolders = ArrayList<Pair<String, String>>()
            cancellableQuery { signal ->
                context.contentResolver.query(children, COLUMNS, null, null, null, signal)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0) ?: continue
                        val name = cursor.getString(1) ?: continue
                        val directory = cursor.getString(2) == Document.MIME_TYPE_DIR
                        val size = if (cursor.isNull(3)) 0L else cursor.getLong(3)
                        if (directory) {
                            if (!hiddenName(name)) subfolders += id to (if (dir.isEmpty()) name else "$dir/$name")
                            continue
                        }
                        classify(id, name, dir, size)?.let(entries::add)
                    }
                }
            }
            return entries to subfolders
        }
    }

    /** Runs a blocking provider query that a coroutine cancellation also cancels in the provider. */
    private suspend fun <T> cancellableQuery(block: (CancellationSignal) -> T): T = coroutineScope {
        val signal = CancellationSignal()
        val watcher = launch { try { awaitCancellation() } finally { signal.cancel() } }
        try {
            runInterruptible { block(signal) }
        } catch (e: OperationCanceledException) {
            ensureActive()
            throw e
        } finally {
            watcher.cancel()
        }
    }

    private companion object {
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
        )

        /** Folder listings in flight at once. */
        const val PARALLEL_QUERIES = 6

        /** Deeper folders are not opened: real libraries are a few levels deep, loops are not. */
        const val MAX_DEPTH = 24

        /** A scan stops after this many folders (with [FolderScan.truncated]). */
        const val MAX_FOLDERS = 20_000
    }
}

/** One file as the scan saw it. */
internal sealed interface FolderScanEntry {
    data class Book(val file: FolderBookFile) : FolderScanEntry
    data class Skipped(val file: SkippedFile) : FolderScanEntry
}

/** Dot files and folders (`.thumbnails`, `.trash`…) and macOS archive leftovers. */
internal fun hiddenName(name: String): Boolean = name.startsWith('.') || name == "__MACOSX"

/** What to do with a file found by the scan; null to leave it out without a count. */
internal fun classify(documentId: String, name: String, dir: String, size: Long): FolderScanEntry? = when {
    hiddenName(name) -> null
    !BookImporter.isSupported(name) -> FolderScanEntry.Skipped(SkippedFile(dir, SkipReason.OTHER))
    // A size of 0 usually means the provider does not know it: keep the file.
    name.endsWith(".txt", ignoreCase = true) && size in 1 until FolderScan.SMALL_TXT_BYTES ->
        FolderScanEntry.Skipped(SkippedFile(dir, SkipReason.SMALL_TXT))
    else -> FolderScanEntry.Book(FolderBookFile(documentId, name, dir, size))
}

/**
 * Books in folder order (a folder, then its subfolders by name, depth first), by name within a
 * folder. Folders are listed in parallel, so the order comes from the paths, not from the scan.
 */
internal fun assemble(
    treeUri: String,
    rootName: String,
    entries: List<FolderScanEntry>,
    truncated: Boolean,
    stopped: Boolean = false,
): FolderScan {
    val collator = Collator.getInstance()
    val folderOrder = Comparator<String> { a, b ->
        val left = if (a.isEmpty()) emptyList() else a.split('/')
        val right = if (b.isEmpty()) emptyList() else b.split('/')
        for (i in 0 until minOf(left.size, right.size)) {
            val c = collator.compare(left[i], right[i])
            if (c != 0) return@Comparator c
            val raw = left[i].compareTo(right[i])
            if (raw != 0) return@Comparator raw
        }
        left.size - right.size
    }
    val books = entries.filterIsInstance<FolderScanEntry.Book>().map { it.file }
        .sortedWith(compareBy<FolderBookFile, String>(folderOrder) { it.dir }.thenBy(collator) { it.name })
    return FolderScan(
        treeUri = treeUri,
        rootName = rootName,
        books = books.take(FolderScan.MAX_BOOKS),
        skipped = entries.filterIsInstance<FolderScanEntry.Skipped>().map { it.file },
        truncated = truncated,
        stopped = stopped,
    )
}
