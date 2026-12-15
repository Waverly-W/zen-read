package com.zenread.data.library.folder

import com.zenread.data.library.BookGroupRepository

/**
 * Which shelf folder a book from folder `dir` of the picked folder goes into (docs/folder-import.md
 * §2.3). Shelf folders are looked up by name each time, and only made when a book needs one, so
 * a folder with no new books gets none, and a folder renamed or deleted mid-import is recreated.
 *
 * @param exists whether a shelf folder is still there; the one the import started in may be deleted
 *   meanwhile, and then its books go to the top level.
 * @param findOrCreate the id of the shelf folder with that name in that parent, made if missing.
 */
internal class FolderPlacer(
    private val placement: FolderPlacement,
    private val rootName: String,
    private val parentGroupId: String?,
    private val exists: suspend (id: String) -> Boolean,
    private val findOrCreate: suspend (name: String, parentId: String?) -> String,
) {
    suspend fun groupFor(dir: String): String? {
        val parent = parentGroupId?.takeIf { exists(it) }
        return when (placement) {
            FolderPlacement.HERE -> parent
            FolderPlacement.SINGLE_FOLDER -> folder(rootName, parent)
            FolderPlacement.MIRROR -> {
                var group = folder(rootName, parent)
                if (dir.isNotEmpty()) {
                    for (segment in dir.split('/')) group = folder(segment, group)
                }
                group
            }
        }
    }

    /** A name that cleans to nothing (only spaces) adds no level. */
    private suspend fun folder(name: String, parent: String?): String? {
        val clean = runCatching { BookGroupRepository.cleanName(name) }.getOrNull() ?: return parent
        return findOrCreate(clean, parent)
    }
}
