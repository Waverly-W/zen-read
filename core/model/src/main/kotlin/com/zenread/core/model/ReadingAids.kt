package com.zenread.core.model

/**
 * What the reader shows about the rest of the book (docs/reading-aids.md §1): in the page footer
 * while reading and on the progress card when the menu is open.
 */
enum class ProgressInfo {
    OFF,

    /** "12 min left in chapter"; falls back to [PAGES_LEFT] until the reading pace is known. */
    TIME_LEFT,
    PAGES_LEFT,

    /** Share of the book read. */
    PERCENT,
}

/** Clock in the page footer while the menu (and with it the status bar) is hidden. */
enum class ReaderClock {
    OFF,
    TIME,
    TIME_AND_BATTERY,
}
