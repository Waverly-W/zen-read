package com.zenread.reader.comic.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.request.Options
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source

/** Memory cache key of a page: source key + page name (the page's identity, §4.1). */
internal object ComicPageKeyer : Keyer<ComicPageRef> {
    fun prefix(sourceKey: String) = "comic-page:$sourceKey:"
    override fun key(data: ComicPageRef, options: Options): String = prefix(data.sourceKey) + data.page.name
}

internal object ComicStripKeyer : Keyer<ComicStripRef> {
    fun prefix(sourceKey: String) = "comic-strip:$sourceKey:"
    override fun key(data: ComicStripRef, options: Options): String =
        prefix(data.sourceKey) + "${data.page.name}:${data.top}-${data.bottom}@${data.sampleSize}"
}

/**
 * Streams a page from [com.zenread.reader.comic.ComicSource.open]; Coil's decoder then samples it
 * down to the request size (§5.2).
 */
internal class ComicPageFetcher(
    private val data: ComicPageRef,
    private val options: Options,
    private val images: ComicImageLoader,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val source = images.source(data.sourceKey) ?: throw IOException("Comic source ${data.sourceKey} is not attached")
        val stream = source.open(data.page)
        return SourceFetchResult(
            source = ImageSource(stream.source().buffer(), options.fileSystem),
            mimeType = comicMimeType(data.page.name),
            dataSource = DataSource.DISK,
        )
    }

    class Factory(private val images: ComicImageLoader) : Fetcher.Factory<ComicPageRef> {
        override fun create(data: ComicPageRef, options: Options, imageLoader: ImageLoader): Fetcher =
            ComicPageFetcher(data, options, images)
    }
}

/**
 * Decodes one strip of a long webtoon page from the page's extracted file with a pooled
 * [BitmapRegionDecoder] (§5.3), so only the visible strips of an 800×40000 page are in memory.
 */
internal class ComicStripFetcher(
    private val data: ComicStripRef,
    private val images: ComicImageLoader,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val source = images.source(data.sourceKey) ?: throw IOException("Comic source ${data.sourceKey} is not attached")
        val file = source.file(data.page)
        val bitmap = withContext(Dispatchers.IO) {
            images.regionDecoders.decode(
                key = data.sourceKey,
                name = data.page.name,
                file = file,
                top = data.top,
                bottom = data.bottom,
                sampleSize = data.sampleSize,
            )
        }
        // Not "sampled": the sample size is part of the data (and the cache key), so this is the
        // full-quality result for the request; Coil would otherwise treat cache hits as stale.
        return ImageFetchResult(bitmap.asImage(), isSampled = false, dataSource = DataSource.DISK)
    }

    class Factory(private val images: ComicImageLoader) : Fetcher.Factory<ComicStripRef> {
        override fun create(data: ComicStripRef, options: Options, imageLoader: ImageLoader): Fetcher =
            ComicStripFetcher(data, images)
    }
}

/**
 * A few open [BitmapRegionDecoder]s, most recently used kept. Opening one parses the whole file
 * header (and, for JPEG, builds an index), so consecutive strips of a page reuse it.
 */
internal class ComicImageRegionDecoders(private val maxOpen: Int = 3) {
    private val open = LinkedHashMap<String, BitmapRegionDecoder>(8, 0.75f, true)

    fun decode(key: String, name: String, file: File, top: Int, bottom: Int, sampleSize: Int): Bitmap {
        val id = "$key\u0000$name"
        repeat(2) { attempt ->
            val decoder = obtain(id, file)
            try {
                val region = Rect(0, top.coerceIn(0, decoder.height), decoder.width, bottom.coerceIn(0, decoder.height))
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize.coerceAtLeast(1)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                return decoder.decodeRegion(region, options)
                    ?: throw IOException("Could not decode $name [$top, $bottom)")
            } catch (e: IllegalStateException) {
                // Evicted (recycled) by another thread between obtain and decode: reopen once.
                synchronized(open) { if (open[id] === decoder) open.remove(id) }
                if (attempt == 1) throw IOException("Region decoder for $name was closed", e)
            }
        }
        error("unreachable")
    }

    private fun obtain(id: String, file: File): BitmapRegionDecoder {
        synchronized(open) { open[id]?.let { return it } }
        val created = newDecoder(file)
        val evicted = ArrayList<BitmapRegionDecoder>()
        val result = synchronized(open) {
            val existing = open[id]
            if (existing != null) {
                evicted += created
                existing
            } else {
                open[id] = created
                while (open.size > maxOpen) {
                    val eldest = open.entries.iterator().next()
                    evicted += eldest.value
                    open.remove(eldest.key)
                }
                created
            }
        }
        // recycle() waits for a decodeRegion in progress on the same decoder.
        evicted.forEach { it.recycle() }
        return result
    }

    /** Closes the decoders of every page of the source under [key]. */
    fun close(key: String) {
        val prefix = "$key\u0000"
        val closing = synchronized(open) {
            val ids = open.keys.filter { it.startsWith(prefix) }
            ids.mapNotNull { open.remove(it) }
        }
        closing.forEach { it.recycle() }
    }

    private fun newDecoder(file: File): BitmapRegionDecoder =
        if (Build.VERSION.SDK_INT >= 31) {
            BitmapRegionDecoder.newInstance(file.path)
        } else {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(file.path, false)
        } ?: throw IOException("Unsupported image: ${file.name}")
}
