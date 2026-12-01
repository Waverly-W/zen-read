package com.zenread.reader.comic

import android.icu.text.CollationKey
import android.icu.text.Collator
import android.icu.text.RuleBasedCollator
import java.util.Locale

/**
 * Which archive entries are pages, and in what order (docs/comic-reader.md §4.3).
 *
 * Must match `comicPageNames` / `legacyComicPageNames` in the WebView reader's
 * `comic-book.js` exactly: page numbers in saved locations depend on it. Both sides
 * run the shared vectors in `src/test/resources/comic-page-order.json`.
 */
object ComicPageOrder {
    /** Lower-case image extensions, with the dot. */
    val IMAGE_EXTENSIONS: Set<String> =
        setOf(".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp", ".svg", ".jxl", ".avif")

    /**
     * The page order since 0.7: no `__MACOSX` or dot-prefixed path segments, image
     * extensions in any case, natural order one path segment at a time.
     */
    fun pageNames(names: List<String>): List<String> {
        val pages = names.filter { !isJunk(it) && extensionOf(it) in IMAGE_EXTENSIONS }
        // Decorate-sort-undecorate: collation keys are built once per name instead of splitting
        // and collating both names on every comparison. Key order equals [Collator.compare].
        val keys = synchronized(collator) { pages.map(::sortKey) }
        return keys.sortedWith(keyComparator).map { it.name }
    }

    /**
     * The page order of 0.6.x and earlier: case-sensitive extensions, no junk filter and a
     * plain UTF-16 code unit sort (JavaScript's default `.sort()`). Only used to map old
     * locations without a file name (§9.1).
     *
     * The filter and the sort use each entry's name as 0.6.x saw it, [legacyNames] (same
     * size and order as [names]; zip.js's CP437 names for entries without the UTF-8 flag,
     * see [ZipJsCp437]); the result holds the current [names]. Stable: entries with equal
     * legacy names keep archive order, as in `legacyComicPageNames` in comic-book.js.
     */
    fun legacyPageNames(names: List<String>, legacyNames: List<String> = names): List<String> {
        require(legacyNames.size == names.size) { "legacyNames must match names" }
        return names.indices
            .filter { i -> IMAGE_EXTENSIONS.any { legacyNames[i].endsWith(it) } }
            .sortedWith { a, b -> legacyNames[a].compareTo(legacyNames[b]) }
            .map { names[it] }
    }

    /** `compareComicPages` in comic-book.js. */
    val comparator: Comparator<String> = Comparator { a, b -> compare(a, b) }

    /** The lower-case extension of the last path segment, with the dot; empty when none. */
    fun extensionOf(name: String): String {
        val base = name.substring(name.lastIndexOf('/') + 1)
        val dot = base.lastIndexOf('.')
        return if (dot > 0) base.substring(dot).lowercase(Locale.ROOT) else ""
    }

    /** macOS resource forks (`__MACOSX/…`, `._001.jpg`), `.DS_Store`, hidden folders. */
    fun isJunk(name: String): Boolean =
        name.split('/').any { it == "__MACOSX" || it.startsWith('.') }

    // A fixed locale, so the order does not change with the device language. ICU's
    // collators are not thread-safe; compare under a lock (sorting is rare and short).
    // Lazy, so the legacy order also works in plain JVM tests (no android.icu there).
    private val collator: Collator by lazy {
        (Collator.getInstance(Locale.ENGLISH) as RuleBasedCollator).apply { numericCollation = true }
    }

    private fun collate(a: String, b: String): Int = synchronized(collator) { collator.compare(a, b) }

    private fun stem(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }

    private class SortKey(val name: String, val segments: Array<CollationKey>, val stems: Array<CollationKey>)

    private fun sortKey(name: String): SortKey {
        val parts = name.split('/')
        return SortKey(
            name = name,
            segments = Array(parts.size) { collator.getCollationKey(parts[it]) },
            stems = Array(parts.size) { collator.getCollationKey(stem(parts[it])) },
        )
    }

    /** [compare] over precomputed [SortKey]s. */
    private val keyComparator = Comparator<SortKey> { a, b ->
        val pa = a.segments
        val pb = b.segments
        for (i in 0 until minOf(pa.size, pb.size)) {
            val last = i == pa.size - 1 || i == pb.size - 1
            var order = if (last) a.stems[i].compareTo(b.stems[i]) else 0
            if (order == 0) order = pa[i].compareTo(pb[i])
            if (order != 0) return@Comparator order
        }
        (pa.size - pb.size).takeIf { it != 0 } ?: a.name.compareTo(b.name).coerceIn(-1, 1)
    }

    private fun compare(a: String, b: String): Int {
        val pa = a.split('/')
        val pb = b.split('/')
        for (i in 0 until minOf(pa.size, pb.size)) {
            val last = i == pa.size - 1 || i == pb.size - 1
            var order = if (last) collate(stem(pa[i]), stem(pb[i])) else 0
            if (order == 0) order = collate(pa[i], pb[i])
            if (order != 0) return order
        }
        return (pa.size - pb.size).takeIf { it != 0 } ?: a.compareTo(b).coerceIn(-1, 1)
    }
}
