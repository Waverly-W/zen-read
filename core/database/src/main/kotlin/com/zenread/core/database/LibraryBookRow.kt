package com.zenread.core.database

import androidx.room.ColumnInfo
import androidx.room.Embedded

/** A book as the library lists it: the `books` row and, for a saved web article, its site. */
data class LibraryBookRow(
    @Embedded val book: BookEntity,
    @ColumnInfo(name = "is_article") val isArticle: Boolean,
    @ColumnInfo(name = "article_site_name") val siteName: String?,
)

fun LibraryBookRow.asModel() = book.asModel().copy(isArticle = isArticle, siteName = siteName)
