package com.zenread.data.library.folder

import kotlinx.serialization.Serializable

/** A book file found in a picked folder (docs/folder-import.md). */
@Serializable
data class FolderBookFile(
    /** The SAF document id, under the picked folder's tree URI. */
    val documentId: String,
    val name: String,
    /** Its folder inside the picked one, `"a/b"`; empty for the picked folder itself. */
    val dir: String,
    /** Bytes; 0 when the provider does not say. */
    val size: Long,
)

/** Why a file in the folder will not be imported. Hidden files are left out without a count. */
enum class SkipReason {
    /** Not a book format. */
    OTHER,

    /** A TXT under [FolderScan.SMALL_TXT_BYTES], most likely a 「下载说明.txt」, not a book. */
    SMALL_TXT,
}

data class SkippedFile(val dir: String, val reason: SkipReason)

/** Where the imported books go on the shelf (docs/folder-import.md §2.3). */
@Serializable
enum class FolderPlacement {
    /** A shelf folder named after the picked folder, with a shelf subfolder for each subfolder. */
    MIRROR,

    /** One shelf folder named after the picked folder, holding every book. */
    SINGLE_FOLDER,

    /** No new folder: the books go where the shelf is open. */
    HERE,
}

/** What a scan of a picked folder found. [books] are in import order. */
data class FolderScan(
    val treeUri: String,
    val rootName: String,
    val books: List<FolderBookFile>,
    val skipped: List<SkippedFile>,
    /** Scanning stopped at [MAX_BOOKS] books (or at the scanner's folder limit). */
    val truncated: Boolean,
    /** The user stopped the search early: [books] are the ones found until then. */
    val stopped: Boolean = false,
) {
    fun books(includeSubfolders: Boolean): List<FolderBookFile> =
        if (includeSubfolders) books else books.filter { it.dir.isEmpty() }

    fun skipped(includeSubfolders: Boolean, reason: SkipReason): Int =
        skipped.count { it.reason == reason && (includeSubfolders || it.dir.isEmpty()) }

    /** Subfolders that hold at least one book. */
    fun foldersWithBooks(includeSubfolders: Boolean): Int =
        if (includeSubfolders) books.mapTo(HashSet()) { it.dir }.count { it.isNotEmpty() } else 0

    /** Book count per format label (`EPUB`, `TXT`…), most first. */
    fun formats(includeSubfolders: Boolean): List<Pair<String, Int>> =
        books(includeSubfolders)
            .groupingBy { formatLabel(it.name) }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key to it.value }

    fun totalBytes(includeSubfolders: Boolean): Long = books(includeSubfolders).sumOf { it.size }

    companion object {
        const val SMALL_TXT_BYTES = 2048L
        const val MAX_BOOKS = 5000

        /** The extension in capitals; AZW joins AZW3 and FBZ joins FB2, as they read alike. */
        fun formatLabel(name: String): String =
            when (val ext = name.substringAfterLast('.', "").uppercase()) {
                "AZW" -> "AZW3"
                "FBZ" -> "FB2"
                else -> ext
            }
    }
}
