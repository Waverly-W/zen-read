package com.zenread.feature.quotecard

import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * File naming and cleanup for rendered cards. Shared cards live in `cacheDir/quotes/`, the only
 * folder [QuoteCardFileProvider] exposes. A few recent files are kept because the receiving app
 * may read the previous share a little later; older ones are deleted on each new share.
 * File names never contain the quote or the book title.
 */
internal object QuoteCardFiles {
    const val DIR = "quotes"
    const val KEEP = 5
    private const val PREFIX = "quote-"
    private const val SUFFIX = ".png"
    private val GALLERY_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

    fun cacheFileName(nowMillis: Long): String = "$PREFIX$nowMillis$SUFFIX"

    /** Display name in the gallery, e.g. `ZenRead_20261130_154210.png`. */
    fun galleryName(time: LocalDateTime): String = "ZenRead_${time.format(GALLERY_TIME)}$SUFFIX"

    fun isCardFile(name: String): Boolean = timestamp(name) != null

    private fun timestamp(name: String): Long? =
        if (name.startsWith(PREFIX) && name.endsWith(SUFFIX)) {
            name.substring(PREFIX.length, name.length - SUFFIX.length).toLongOrNull()
        } else {
            null
        }

    /** Card files among [names] beyond the newest [keep]; other files are left alone. */
    fun stale(names: Collection<String>, keep: Int): List<String> =
        names.filter(::isCardFile).sortedByDescending { timestamp(it) }.drop(keep.coerceAtLeast(0))

    /** Makes room in [dir] so it holds at most [KEEP] cards with the new one, and returns its file. */
    fun newCardFile(dir: File, nowMillis: Long): File {
        dir.mkdirs()
        stale(dir.list()?.toList().orEmpty(), KEEP - 1).forEach { File(dir, it).delete() }
        return File(dir, cacheFileName(nowMillis))
    }
}
