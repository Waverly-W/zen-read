package com.zenread.reader.comic

import java.io.File

/**
 * The pages [PdfComicSource] rendered, kept across sessions in each book's
 * `cacheDir/comic/<key>/` as `pdf-<index>.jpg`, so reopening a PDF does not render every page
 * again. Bounded by [perBookCap] for one book and [globalCap] for the rendered pages of all
 * books, oldest use first ([PdfPageCacheLru]).
 *
 * A `pdf.stamp` next to the pages names the PDF file (length, modification time) and the
 * render settings they were made from; when it does not match, the book's pages are deleted
 * first, so a changed file never shows old pages. The key is already the file's content hash
 * for library books; the stamp also covers a file replaced under the same key.
 *
 * Thread-safe; does file I/O, so call it off the main thread.
 */
internal class PdfPageCache(
    private val comicDir: File,
    private val key: String,
    private val stamp: String,
    private val perBookCap: Long = PER_BOOK_CAP,
    private val globalCap: Long = GLOBAL_CAP,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val dir = File(comicDir, key)
    private val lock = Any()
    private var entries: MutableList<PdfPageCacheLru.Entry>? = null

    /**
     * Where to render page [index]. Call before writing it: the first use of the cache drops
     * stale pages, which would otherwise include a page written before.
     */
    fun target(index: Int): File = synchronized(lock) {
        load()
        File(dir, name(index))
    }

    /** The page's cached file when there is one; marks it as used. */
    fun get(index: Int): File? = synchronized(lock) {
        val all = load()
        val name = name(index)
        val i = all.indexOfFirst { it.book == key && it.name == name }
        if (i < 0) return null
        val file = File(dir, name)
        if (!file.isFile) {
            all.removeAt(i)
            return null
        }
        val time = now()
        file.setLastModified(time)
        all[i] = all[i].copy(lastUsed = time)
        file
    }

    /**
     * Adds the freshly rendered page [index] and deletes what the caps no longer allow (never
     * this page). Returns the indexes of this book's pages that were deleted.
     */
    fun put(index: Int, file: File): List<Int> = synchronized(lock) {
        val all = load()
        val name = name(index)
        all.removeAll { it.book == key && it.name == name }
        all += PdfPageCacheLru.Entry(key, name, file.length(), now())
        val evicted = PdfPageCacheLru.evictions(all, key, perBookCap, globalCap, protect = name)
        for (entry in evicted) {
            File(File(comicDir, entry.book), entry.name).delete()
            all.remove(entry)
        }
        evicted.filter { it.book == key }.mapNotNull { index(it.name) }
    }

    // First use: drop pages of another PDF or other render settings, half-written files, and
    // list every book's rendered pages for the caps.
    private fun load(): MutableList<PdfPageCacheLru.Entry> {
        entries?.let { return it }
        dir.mkdirs()
        val stampFile = File(dir, STAMP)
        val stale = runCatching { stampFile.readText() }.getOrNull() != stamp
        dir.listFiles()?.forEach { file ->
            val n = file.name
            if (n.startsWith(PREFIX) && (n.endsWith(TEMP) || (stale && n.endsWith(SUFFIX)))) file.delete()
        }
        if (stale) runCatching { stampFile.writeText(stamp) }
        val all = mutableListOf<PdfPageCacheLru.Entry>()
        comicDir.listFiles()?.forEach { book ->
            book.listFiles()?.forEach { file ->
                if (index(file.name) != null) all += PdfPageCacheLru.Entry(book.name, file.name, file.length(), file.lastModified())
            }
        }
        entries = all
        return all
    }

    companion object {
        /** About 200 pages of a scanned book. */
        const val PER_BOOK_CAP = 200L * 1024 * 1024

        /** All books' rendered pages together (docs/comic-reader.md §5.2). */
        const val GLOBAL_CAP = 300L * 1024 * 1024

        private const val PREFIX = "pdf-"
        private const val SUFFIX = ".jpg"
        private const val TEMP = ".jpg.tmp"
        private const val STAMP = "pdf.stamp"

        fun name(index: Int) = "$PREFIX$index$SUFFIX"

        fun index(name: String): Int? =
            if (name.startsWith(PREFIX) && name.endsWith(SUFFIX)) name.substring(PREFIX.length, name.length - SUFFIX.length).toIntOrNull() else null
    }
}

/** Which rendered pages to delete; pure. */
internal object PdfPageCacheLru {
    /** A rendered page [name] of the book [book], [bytes] long, last used at [lastUsed]. */
    data class Entry(val book: String, val name: String, val bytes: Long, val lastUsed: Long)

    /**
     * The entries to delete, least recently used first: [book]'s own pages until they fit
     * [perBookCap], then any book's until all fit [globalCap]. [protect] (a page of [book]) is
     * never deleted.
     */
    fun evictions(entries: List<Entry>, book: String, perBookCap: Long, globalCap: Long, protect: String?): List<Entry> {
        val byAge = entries.sortedBy { it.lastUsed }
        val evicted = LinkedHashSet<Entry>()
        fun deletable(e: Entry) = e !in evicted && !(e.book == book && e.name == protect)

        var bookBytes = entries.filter { it.book == book }.sumOf { it.bytes }
        for (e in byAge) {
            if (bookBytes <= perBookCap) break
            if (e.book == book && deletable(e)) {
                evicted += e
                bookBytes -= e.bytes
            }
        }
        var total = entries.sumOf { it.bytes } - evicted.sumOf { it.bytes }
        for (e in byAge) {
            if (total <= globalCap) break
            if (deletable(e)) {
                evicted += e
                total -= e.bytes
            }
        }
        return evicted.toList()
    }
}
