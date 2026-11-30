package com.zenread.feature.library

/** Which books the library shows: all, those in no group, or one group's. */
sealed interface ShelfFilter {
    data object All : ShelfFilter
    data object Ungrouped : ShelfFilter
    data class Group(val id: String) : ShelfFilter

    /** For saving in a Bundle. */
    val key: String
        get() = when (this) {
            All -> KEY_ALL
            Ungrouped -> KEY_UNGROUPED
            is Group -> id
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
