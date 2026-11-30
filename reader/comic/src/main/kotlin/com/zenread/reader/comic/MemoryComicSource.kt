package com.zenread.reader.comic

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/**
 * An in-memory comic for tests and Compose previews. [entries] are archive entries
 * (name → bytes); pages and ComicInfo are found in them as [ZipComicSource] would, unless
 * [comicInfo] is given. Page order uses android.icu, so on the JVM it needs Robolectric.
 */
class MemoryComicSource(
    private val entries: Map<String, ByteArray>,
    comicInfo: ComicInfo? = null,
    private val cacheDir: File? = null,
) : ComicSource {
    override val pages: List<ComicPage> = ComicPageOrder.pageNames(entries.keys.toList())
        .mapIndexed { index, name -> ComicPage(index, name, entries.getValue(name).size.toLong()) }

    override val legacyPageNames: List<String> = ComicPageOrder.legacyPageNames(entries.keys.toList())

    override val comicInfo: ComicInfo? = comicInfo ?: entries.entries
        .filter { !ComicPageOrder.isJunk(it.key) && it.key.substringAfterLast('/').lowercase() == "comicinfo.xml" }
        .minByOrNull { it.key.split('/').size }
        ?.let { ComicInfoParser.parse(it.value) }

    /** How many times [open] or [read] was called, for tests. */
    @Volatile
    var opens: Int = 0
        private set

    override suspend fun open(page: ComicPage): InputStream {
        opens++
        return ByteArrayInputStream(entries.getValue(page.name))
    }

    override suspend fun file(page: ComicPage): File {
        val dir = cacheDir ?: File(System.getProperty("java.io.tmpdir"), "memory-comic")
        dir.mkdirs()
        val ext = ComicPageOrder.extensionOf(page.name).ifEmpty { ".img" }
        return File(dir, "${page.index}$ext").apply { writeBytes(entries.getValue(page.name)) }
    }

    override fun close() = Unit
}
