package com.zenread.feature.library

/**
 * Which part of the library is on screen: the top level, one folder, or the private books.
 * Private books appear only on [Private], which shows them flat, without folders.
 */
sealed interface ShelfFilter {
    /** The top level: top-level folders and the books in no folder. */
    data object Root : ShelfFilter

    data class Folder(val id: String) : ShelfFilter

    /** The private shelf (私密书架); never saved, so it always needs unlocking again. */
    data object Private : ShelfFilter

    /** For saving in a Bundle. */
    val key: String
        get() = when (this) {
            Root, Private -> KEY_ROOT
            is Folder -> id
        }

    companion object {
        private const val KEY_ROOT = "*all"

        /** Keys from before folders ("*none", the old ungrouped shelf) open the top level. */
        fun fromKey(key: String?): ShelfFilter = when {
            key == null || key.startsWith("*") -> Root
            else -> Folder(key)
        }
    }
}
