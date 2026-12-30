package com.zenread.core.model

/** How the lines of a TXT book that start a chapter are found (docs/txt-chapters.md §3). */
sealed interface ChapterRule {
    /** What importing a TXT does. */
    data object Automatic : ChapterRule

    /** 第X章. */
    data object Chapters : ChapterRule

    /** 第X卷 / 第X部, with 第X章 inside. */
    data object Volumes : ChapterRule

    /** `1.`, `001 标题`, `一、`. */
    data object Numbers : ChapterRule

    /** `【标题】`. */
    data object Brackets : ChapterRule

    /** `Chapter N`, `Part N`. */
    data object English : ChapterRule

    /** No chapters: parts of about the same length. */
    data object BySize : ChapterRule

    /** The reader's own regular expression, kept for all books. Any line it is found in is a heading. */
    data class Custom(val id: String, val name: String, val pattern: String) : ChapterRule

    companion object {
        val PRESETS = listOf(Automatic, Chapters, Volumes, Numbers, Brackets, English, BySize)

        /** Custom rules, so that trying them all stays quick. */
        const val MAX_CUSTOM = 20
        const val MAX_PATTERN = 300
    }
}
