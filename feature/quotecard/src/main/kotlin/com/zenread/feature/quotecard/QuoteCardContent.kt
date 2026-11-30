package com.zenread.feature.quotecard

/** What goes on a quote card. Blank fields are left off the card. */
data class QuoteCardContent(
    val quote: String,
    val note: String? = null,
    val chapter: String? = null,
    val bookTitle: String = "",
    val author: String = "",
) {
    val hasNote: Boolean get() = !note.isNullOrBlank()
}
