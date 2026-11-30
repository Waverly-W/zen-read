package com.zenread.core.database

/** Reading statistics of one book, for its detail page. Times are UTC millis. */
data class BookReadingSummaryRow(
    val readMs: Long,
    val listenMs: Long,
    /** Start of the first reading or listening session; null if never read here. */
    val firstReadAt: Long?,
    /** When the book was first finished; null if not finished. */
    val finishedAt: Long?,
)
