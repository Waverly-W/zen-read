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

/** How the library lays out its books and folders. */
enum class LibraryLayout {
    /** Covers in a grid. */
    GRID,

    /** One row per item: small cover, title, author and progress. */
    LIST,
}
