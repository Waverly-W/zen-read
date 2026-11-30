package com.zenread.feature.widget

/** The three widgets, and which database tables each one reads. */
enum class WidgetKind(internal val tables: Set<String>) {
    CONTINUE_READING(setOf(TABLE_BOOKS)),
    TODAY(setOf(TABLE_READING_SESSIONS)),

    /** Book titles come from `books`; a deleted book takes its highlights with it. */
    DAILY_QUOTE(setOf(TABLE_ANNOTATIONS, TABLE_BOOKS)),
    ;

    companion object {
        /** Every table some widget reads (for Room's invalidation tracker). */
        val TABLES: Array<String> = entries.flatMap { it.tables }.distinct().toTypedArray()

        /** Widgets to refresh after [tables] changed; Room may report names in any case. */
        fun affectedBy(tables: Set<String>): Set<WidgetKind> {
            val changed = tables.mapTo(HashSet()) { it.lowercase() }
            return entries.filterTo(LinkedHashSet()) { kind -> kind.tables.any { it in changed } }
        }
    }
}

internal const val TABLE_BOOKS = "books"
internal const val TABLE_ANNOTATIONS = "annotations"
internal const val TABLE_READING_SESSIONS = "reading_sessions"
