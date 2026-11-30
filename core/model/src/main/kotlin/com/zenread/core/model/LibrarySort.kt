package com.zenread.core.model

/** Order of the books on the library screen. */
enum class LibrarySort {
    /** Last read first; books never opened count from when they were added. */
    RECENT,
    TITLE,
    AUTHOR,
    /** Newest import first. */
    ADDED,
    /** Furthest read first. */
    PROGRESS,
}
