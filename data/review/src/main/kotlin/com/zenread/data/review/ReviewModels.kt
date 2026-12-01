package com.zenread.data.review

/**
 * A highlight or underline that can be reviewed: one row of `annotations` joined with its book.
 * Bookmarks and marks in private books (ARCHITECTURE.md §21) never become candidates.
 */
data class ReviewCandidate(
    /** The annotation's sync uuid: the key of its review state (stable across devices). */
    val uuid: String,
    /** Local annotation id (row id in the main database). */
    val annotationId: Long,
    val bookId: Long,
    val bookTitle: String,
    val author: String,
    val chapter: String,
    val cfi: String,
    val text: String,
    val note: String?,
    /** RRGGBB without `#`. */
    val color: String,
    val createdAt: Long,
    /**
     * Tags of the annotation. Always empty for now: annotation tags are being added in parallel,
     * and [ReviewSource] fills this once they exist (docs/daily-review.md, "主题回顾").
     */
    val tags: Set<String> = emptySet(),
) {
    /** Text to show (and read aloud): the highlight, or the note when the mark has no text. */
    val body: String get() = text.trim().ifEmpty { note.orEmpty().trim() }

    /** The note shown under the highlight, when it has both. */
    val noteUnderBody: String? get() = note?.trim()?.takeIf { it.isNotEmpty() && text.isNotBlank() }

    val isUsable: Boolean get() = text.isNotBlank() || !note.isNullOrBlank()
}

/**
 * Narrows a review to a theme. Every non-null / non-empty condition must hold; [ALL] is the
 * daily review. Conditions are ANDed, tags within [tags] are ORed (any of them).
 */
data class ReviewFilter(
    val bookId: Long? = null,
    /** RRGGBB without `#`, compared ignoring case. */
    val color: String? = null,
    /** Reserved for annotation tags; empty means any. */
    val tags: Set<String> = emptySet(),
) {
    val isAll: Boolean get() = bookId == null && color == null && tags.isEmpty()

    fun matches(candidate: ReviewCandidate): Boolean =
        (bookId == null || candidate.bookId == bookId) &&
            (color == null || candidate.color.equals(color, ignoreCase = true)) &&
            (tags.isEmpty() || candidate.tags.any { it in tags })

    /**
     * Identifies the day's queue for this filter in `review_queue`. The daily review is `daily`;
     * themes are their conditions, e.g. `book:12|color:F6C945`. Tags are sorted so the key is stable.
     */
    val key: String
        get() = if (isAll) {
            DAILY_KEY
        } else {
            buildList {
                bookId?.let { add("book:$it") }
                color?.let { add("color:${it.uppercase()}") }
                if (tags.isNotEmpty()) add("tags:" + tags.sorted().joinToString(","))
            }.joinToString("|")
        }

    companion object {
        val ALL = ReviewFilter()
        const val DAILY_KEY = "daily"
    }
}

/** What the reader said about a card. Every answer also counts the card as reviewed today. */
enum class ReviewFeedback {
    /** Show it more often: one level up. */
    MORE,

    /** Show it less often: one level down. */
    LESS,

    /** Never show it again (until reset from the settings). */
    NEVER,

    /** Neutral: reviewed, nothing changes but the "last shown" day. */
    NEXT,
}

/** Review state of one highlight; a highlight without a row has [ReviewItemState.initial]. */
data class ReviewItemState(
    val uuid: String,
    /** -2..2, see [ReviewScheduler.multiplier]. */
    val level: Int = 0,
    val never: Boolean = false,
    /** Local epoch day it was last reviewed; null if never. */
    val lastShownDay: Long? = null,
    val timesShown: Int = 0,
) {
    companion object {
        fun initial(uuid: String) = ReviewItemState(uuid)
    }
}
