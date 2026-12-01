package com.zenread.core.database

import androidx.room.ColumnInfo

/** A highlight or underline with its book's title ([AnnotationDao.quotes]). */
data class AnnotationQuoteRow(
    val id: Long,
    @ColumnInfo(name = "book_id") val bookId: Long,
    @ColumnInfo(name = "book_title") val bookTitle: String,
    val cfi: String,
    val text: String,
    val note: String?,
)
