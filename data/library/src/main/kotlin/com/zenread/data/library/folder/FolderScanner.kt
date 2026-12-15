package com.zenread.data.library.folder

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.zenread.core.common.IoDispatcher
import com.zenread.data.library.BookImporter
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.Collator
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Lists the books in a folder picked with `OpenDocumentTree`, subfolders included, without
 * reading any file (docs/folder-import.md §3.2). One provider query per folder: unlike
 * `DocumentFile.listFiles()`, it does not query again for every child.
 */
class FolderScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val io: CoroutineDispatcher,
) {
    /** [onProgress] gets the number of books found so far, after each folder. Cancellable. */
    suspend fun scan(treeUri: Uri, onProgress: (Int) -> Unit = {}): FolderScan = withContext(io) {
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

        val entries = ArrayList<FolderScanEntry>()
        // Depth first, so a folder's books stay together.
        val pending = ArrayDeque<Pair<String, String>>().apply { add(rootId to "") }
        var books = 0
        var truncated = false
        while (pending.isNotEmpty() && !truncated) {
            ensureActive()
            val (folderId, dir) = pending.removeLast()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, folderId)
            val subfolders = ArrayList<Pair<String, String>>()
            resolver.query(children, COLUMNS, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val directory = cursor.getString(2) == Document.MIME_TYPE_DIR
                    val size = if (cursor.isNull(3)) 0L else cursor.getLong(3)
                    if (directory) {
                        if (!hiddenName(name)) subfolders += id to (if (dir.isEmpty()) name else "$dir/$name")
                        continue
                    }
                    val entry = classify(id, name, dir, size) ?: continue
                    entries += entry
                    if (entry is FolderScanEntry.Book && ++books >= FolderScan.MAX_BOOKS) {
                        truncated = true
                        break
                    }
                }
            }
            // Reversed onto the stack, so subfolders are visited in name order.
            subfolders.sortedWith(compareBy(collator) { it.second }).asReversed().forEach(pending::addLast)
            onProgress(books)
        }
        assemble(treeUri.toString(), rootName, entries, truncated)
    }

    private val collator = Collator.getInstance()

    private companion object {
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
        )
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

/** Books in folder order, by name within a folder. */
internal fun assemble(treeUri: String, rootName: String, entries: List<FolderScanEntry>, truncated: Boolean): FolderScan {
    val collator = Collator.getInstance()
    val books = entries.filterIsInstance<FolderScanEntry.Book>().map { it.file }
    // Stable: folders keep the scan's depth-first order; files sort by name inside each.
    val folderOrder = books.map { it.dir }.distinct().withIndex().associate { it.value to it.index }
    return FolderScan(
        treeUri = treeUri,
        rootName = rootName,
        books = books.sortedWith(compareBy<FolderBookFile> { folderOrder.getValue(it.dir) }.thenBy(collator) { it.name }),
        skipped = entries.filterIsInstance<FolderScanEntry.Skipped>().map { it.file },
        truncated = truncated,
    )
}
