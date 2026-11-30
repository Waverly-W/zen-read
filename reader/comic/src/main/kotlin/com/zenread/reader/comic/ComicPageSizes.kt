package com.zenread.reader.comic

import android.graphics.BitmapFactory
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Page sizes as stored (§5.2), read from each image's header only and cached in
 * `cacheDir/comic/<bookKey>/pages.json` by page name, so the next opening needs no reads.
 * Pairing spreads, webtoon detection and wide-page handling all need them.
 *
 * [sizes] starts with every page unknown and fills in while [load] runs, so the reader can
 * show pages before all sizes are known. A page whose header cannot be read stays null.
 */
class ComicPageSizes(
    private val source: ComicSource,
    cacheDir: File,
    bookKey: String,
) {
    private val cacheFile = File(bookCacheDir(cacheDir, bookKey), "pages.json")
    private val mutex = Mutex()
    private val _sizes = MutableStateFlow<List<PageSize?>>(List(source.pages.size) { null })

    /** The sizes known so far, by page index. */
    val sizes: StateFlow<List<PageSize?>> = _sizes.asStateFlow()

    /**
     * Fills [sizes] from the cache, then reads the missing headers in page order and saves
     * the cache. Cancellable between pages; what was read before cancelling is still saved.
     * [onProgress] gets the same lists as [sizes], at most every [PROGRESS_STEP] pages.
     */
    suspend fun load(onProgress: ((List<PageSize?>) -> Unit)? = null): List<PageSize?> = mutex.withLock {
        val pages = source.pages
        val cached = readCache()
        val sizes = pages.map { page ->
            cached[page.name]?.takeIf { it.width > 0 && it.height > 0 }?.let { PageSize(it.width, it.height) }
        }.toMutableList()
        fun publish() {
            val snapshot = sizes.toList()
            _sizes.value = snapshot
            onProgress?.invoke(snapshot)
        }
        publish()
        val missing = pages.filter { sizes[it.index] == null }
        if (missing.isEmpty()) return@withLock sizes.toList()

        var found = 0
        try {
            for ((n, page) in missing.withIndex()) {
                currentCoroutineContext().ensureActive()
                val size = try {
                    source.read(page, ::decodeBounds)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (size != null) {
                    sizes[page.index] = size
                    found++
                }
                if ((n + 1) % PROGRESS_STEP == 0) publish()
            }
        } finally {
            if (found > 0) {
                withContext(NonCancellable) {
                    writeCache(cached, pages.mapNotNull { page -> sizes[page.index]?.let { page.name to it } })
                }
            }
        }
        publish()
        sizes.toList()
    }

    private fun readCache(): Map<String, CachedPage> = try {
        if (cacheFile.isFile) json.decodeFromString<PagesFile>(cacheFile.readText()).pages else emptyMap()
    } catch (e: Exception) {
        // A damaged cache is just rebuilt.
        emptyMap()
    }

    private fun writeCache(old: Map<String, CachedPage>, sizes: List<Pair<String, PageSize>>) {
        try {
            val pages = LinkedHashMap(old)
            for ((name, size) in sizes) {
                val previous = pages[name]
                pages[name] = CachedPage(size.width, size.height, previous?.crop.takeIf { previous?.matches(size) == true })
            }
            cacheFile.parentFile?.mkdirs()
            val temp = File(cacheFile.path + ".tmp")
            temp.writeText(json.encodeToString(PagesFile.serializer(), PagesFile(pages = pages)))
            if (!temp.renameTo(cacheFile)) temp.delete()
        } catch (e: Exception) {
            // Only a cache: the sizes are read again next time.
        }
    }

    companion object {
        /** Progress is published after this many header reads. */
        const val PROGRESS_STEP = 8

        private val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

        /** `cacheDir/comic/<bookKey>`: this book's page sizes and extracted pages. */
        fun bookCacheDir(cacheDir: File, bookKey: String): File = File(File(cacheDir, "comic"), bookKey)

        /** The stored pixel size from the image header, or null when it is not a decodable image. */
        fun decodeBounds(input: InputStream): PageSize? {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(input, null, options)
            return if (options.outWidth > 0 && options.outHeight > 0) PageSize(options.outWidth, options.outHeight) else null
        }
    }
}

/** `pages.json`: sizes by page name; [CachedPage.crop] is reserved for border cropping (P2). */
@Serializable
internal data class PagesFile(val version: Int = 1, val pages: Map<String, CachedPage> = emptyMap())

@Serializable
internal data class CachedPage(
    @SerialName("w") val width: Int,
    @SerialName("h") val height: Int,
    val crop: CachedCrop? = null,
) {
    fun matches(size: PageSize) = width == size.width && height == size.height
}

/** Pixels to cut from each edge. */
@Serializable
internal data class CachedCrop(val left: Int, val top: Int, val right: Int, val bottom: Int)
