package com.zenread.feature.reader

import com.zenread.core.model.TocItem

/**
 * The contents side panel's tree (docs/toc-drawer.md §1.3): which rows show for the expanded
 * entries, which entry is the current chapter, and what starts expanded. Entries are named by
 * their index path, e.g. `"2.0.5"`, which stays stable while the book is open.
 */
internal object TocTree {
    /** Up to this many entries in all, the whole tree starts expanded. */
    const val EXPAND_ALL_LIMIT = 60

    data class Row(
        val item: TocItem,
        val key: String,
        /** 0 for top-level entries. */
        val depth: Int,
        val expandable: Boolean,
        val expanded: Boolean,
    )

    /** Depth first; the children of an entry show only while its key is in [expanded]. */
    fun visibleRows(items: List<TocItem>, expanded: Set<String>): List<Row> {
        val rows = ArrayList<Row>()
        fun walk(list: List<TocItem>, prefix: String, depth: Int) {
            list.forEachIndexed { index, item ->
                val key = if (prefix.isEmpty()) "$index" else "$prefix.$index"
                val expandable = item.children.isNotEmpty()
                val open = expandable && key in expanded
                rows += Row(item, key, depth, expandable, open)
                if (open) walk(item.children, key, depth + 1)
            }
        }
        walk(items, "", 0)
        return rows
    }

    /** Keys of every entry that has children. */
    fun expandableKeys(items: List<TocItem>): Set<String> {
        val keys = HashSet<String>()
        fun walk(list: List<TocItem>, prefix: String) {
            list.forEachIndexed { index, item ->
                if (item.children.isEmpty()) return@forEachIndexed
                val key = if (prefix.isEmpty()) "$index" else "$prefix.$index"
                keys += key
                walk(item.children, key)
            }
        }
        walk(items, "")
        return keys
    }

    fun count(items: List<TocItem>): Int = items.sumOf { 1 + count(it.children) }

    /**
     * Key of the current chapter's entry: the first whose href is [currentHref], else the first in
     * the same file (the href without its `#` fragment). When neither matches (a cover or a page
     * the contents leave out), the last entry starting at or before [fraction], if any.
     */
    fun currentKey(items: List<TocItem>, currentHref: String?, fraction: Float?): String? {
        val flat = ArrayList<Pair<String, TocItem>>()
        fun walk(list: List<TocItem>, prefix: String) {
            list.forEachIndexed { index, item ->
                val key = if (prefix.isEmpty()) "$index" else "$prefix.$index"
                flat += key to item
                walk(item.children, key)
            }
        }
        walk(items, "")
        if (currentHref != null) {
            flat.firstOrNull { it.second.href == currentHref }?.let { return it.first }
            val file = currentHref.substringBefore('#')
            flat.firstOrNull { it.second.href.substringBefore('#') == file }?.let { return it.first }
        }
        if (fraction == null) return null
        return flat.lastOrNull { it.second.startPercentage <= fraction }?.first
    }

    /** Where a chapter starts, 0..1, and its name; see [chapterAt]. */
    data class ChapterStart(val fraction: Float, val label: String)

    /**
     * The start of every entry in reading order, for [chapterAt]. Empty when the contents do not
     * say where chapters start, rather than naming one of them for the whole book.
     */
    fun chapterStarts(items: List<TocItem>): List<ChapterStart> {
        val starts = ArrayList<ChapterStart>()
        fun walk(list: List<TocItem>) {
            for (item in list) {
                if (item.label.isNotBlank()) starts += ChapterStart(item.startPercentage, item.label.trim())
                walk(item.children)
            }
        }
        walk(items)
        return if (starts.any { it.fraction > 0f }) starts else emptyList()
    }

    /** Name of the chapter that holds [fraction] of the book: the last to start at or before it. */
    fun chapterAt(starts: List<ChapterStart>, fraction: Float): String? =
        starts.lastOrNull { it.fraction <= fraction }?.label

    /** Keys of the entries that contain [key], outermost first; `"2.0.5"` → `["2", "2.0"]`. */
    fun ancestors(key: String): List<String> {
        val parts = key.split('.')
        return (1 until parts.size).map { parts.subList(0, it).joinToString(".") }
    }

    /**
     * What is expanded when the panel opens: everything for a short contents, otherwise only the
     * entries that contain the current chapter.
     */
    fun initialExpanded(items: List<TocItem>, currentKey: String?): Set<String> =
        if (count(items) <= EXPAND_ALL_LIMIT) {
            expandableKeys(items)
        } else {
            currentKey?.let { ancestors(it).toSet() }.orEmpty()
        }
}
