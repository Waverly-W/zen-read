package com.zenread.reader.comic.render

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil3.ImageLoader
import coil3.memory.MemoryCache
import coil3.request.crossfade
import coil3.request.maxBitmapSize
import coil3.size.Size
import com.zenread.reader.comic.ComicSource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The comic reader's own Coil [ImageLoader] (docs/comic-reader.md §5.1, §5.4): no disk cache (pages
 * are local), a memory cache of a quarter of the heap class (at most 128 MB), and fetchers for
 * [ComicPageRef] / [ComicStripRef]. Not shared with covers so they don't evict each other.
 *
 * Sources are looked up by key: [attach] a source before requesting its pages and [detach] it when
 * the book closes (the viewers do both when given a source). The memory cache is cleared on
 * `onTrimMemory(RUNNING_LOW)` and worse, not when the app merely goes to the background.
 */
class ComicImageLoader private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val sources = ConcurrentHashMap<String, ComicSource>()
    internal val regionDecoders = ComicImageRegionDecoders()

    val imageLoader: ImageLoader = ImageLoader.Builder(appContext)
        .components {
            add(ComicPageKeyer)
            add(ComicStripKeyer)
            add(ComicPageFetcher.Factory(this@ComicImageLoader))
            add(ComicStripFetcher.Factory(this@ComicImageLoader))
        }
        .memoryCache {
            val memoryClass = appContext.getSystemService(ActivityManager::class.java)?.memoryClass ?: 128
            MemoryCache.Builder().maxSizeBytes(comicMemoryCacheBytes(memoryClass)).build()
        }
        .diskCache(null)
        .crossfade(false)
        .maxBitmapSize(Size(COMIC_MAX_BITMAP_SIDE, COMIC_MAX_BITMAP_SIDE))
        .build()

    private val attachments = HashMap<String, Pair<ComicSource, Int>>()

    /**
     * Makes [source] readable under [key]. Attachments are counted, so two viewers (say, while
     * switching between paged and webtoon) can share a source; attaching a different source under
     * the same key replaces it and drops the old one's cached pages.
     */
    fun attach(key: String, source: ComicSource) {
        val replaced = synchronized(attachments) {
            sources[key] = source
            val current = attachments[key]
            if (current != null && current.first === source) {
                attachments[key] = source to current.second + 1
                false
            } else {
                attachments[key] = source to 1
                current != null
            }
        }
        if (replaced) evict(key)
    }

    /**
     * Undoes one [attach]. When the last attachment of [key] goes, the source is forgotten and its
     * cached bitmaps and open region decoders are dropped. Never closes the source.
     */
    fun detach(key: String, source: ComicSource) {
        val gone = synchronized(attachments) {
            val current = attachments[key]
            when {
                current == null || current.first !== source -> false
                current.second > 1 -> {
                    attachments[key] = source to current.second - 1
                    false
                }
                else -> {
                    attachments.remove(key)
                    sources.remove(key, source)
                    true
                }
            }
        }
        if (gone) evict(key)
    }

    internal fun source(key: String): ComicSource? = sources[key]

    /** Drops every cached page bitmap. */
    fun clearMemory() {
        imageLoader.memoryCache?.clear()
    }

    private fun evict(key: String) {
        regionDecoders.close(key)
        val cache = imageLoader.memoryCache ?: return
        val prefixes = listOf(ComicPageKeyer.prefix(key), ComicStripKeyer.prefix(key))
        cache.keys.filter { k -> prefixes.any { k.key.startsWith(it) } }.forEach(cache::remove)
    }

    private val trimCallbacks = object : ComponentCallbacks2 {
        @Suppress("DEPRECATION")
        override fun onTrimMemory(level: Int) {
            // RUNNING_LOW / RUNNING_CRITICAL while in the foreground, COMPLETE before being killed.
            // UI_HIDDEN / BACKGROUND (going to the background) keep the cache.
            if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
            ) {
                clearMemory()
            }
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = clearMemory()
    }

    init {
        appContext.registerComponentCallbacks(trimCallbacks)
    }

    companion object {
        @Volatile private var instance: ComicImageLoader? = null
        private val keys = AtomicLong()

        /** The process-wide comic image loader. */
        fun get(context: Context): ComicImageLoader =
            instance ?: synchronized(this) {
                instance ?: ComicImageLoader(context).also { instance = it }
            }

        /** A key unique within the process, for sources that don't have a stable one. */
        fun newSourceKey(): String = "comic-" + keys.incrementAndGet()
    }
}

/** A process-unique key for [source], stable while it stays the same object. */
@Composable
fun rememberComicSourceKey(source: ComicSource): String = remember(source) { ComicImageLoader.newSourceKey() }

/** Attaches [source] to [images] under [key] for as long as the caller stays composed. */
@Composable
internal fun ComicSourceAttachment(images: ComicImageLoader, key: String, source: ComicSource) {
    remember(images, key, source) { Attachment(images, key, source) }
}

private class Attachment(
    private val images: ComicImageLoader,
    private val key: String,
    private val source: ComicSource,
) : RememberObserver {
    // Attached during composition so that requests started by children find the source.
    init {
        images.attach(key, source)
    }

    override fun onRemembered() = Unit
    override fun onForgotten() = images.detach(key, source)
    override fun onAbandoned() = images.detach(key, source)
}

/** [ComicImageLoader.get] for the current context. */
@Composable
fun rememberComicImageLoader(): ComicImageLoader {
    val context = LocalContext.current
    return remember(context) { ComicImageLoader.get(context) }
}
