package com.zenread.feature.library

/**
 * Which books the library shows: all, those in no group, one group's, or the private ones.
 * Private books appear only on [Private].
 */
sealed interface ShelfFilter {
    data object All : ShelfFilter
    data object Ungrouped : ShelfFilter
    data class Group(val id: String) : ShelfFilter

    /** The private shelf (私密书架); never saved, so it always needs unlocking again. */
    data object Private : ShelfFilter

    /** For saving in a Bundle. */
    val key: String
        get() = when (this) {
            All -> KEY_ALL
            Ungrouped -> KEY_UNGROUPED
            is Group -> id
            Private -> KEY_ALL
        }

    companion object {
        private const val KEY_ALL = "*all"
        private const val KEY_UNGROUPED = "*none"

        fun fromKey(key: String?): ShelfFilter = when (key) {
            null, KEY_ALL -> All
            KEY_UNGROUPED -> Ungrouped
            else -> Group(key)
        }
    }
}
