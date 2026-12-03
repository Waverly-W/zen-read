package com.zenread.reader.comic

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReferenceArray
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * A PDF read as a comic: every page is rendered by the system [PdfRenderer] to a JPEG in
 * `cacheDir/comic/<key>/`, and the rest of the comic reader works on those images as it does
 * on CBZ pages. Meant for PDFs that are scanned or drawn pages; text is rendered as pixels.
 *
 * Opening reads only the PDF's page count, so construct it off the main thread; it throws
 * [IOException] for a file the renderer cannot open, and [SecurityException] for an encrypted
 * one. Rendered pages stay after [close] for the next opening, within the caps of
 * [PdfPageCache] (which also drops them when the PDF file changed).
 *
 * Page names are `page-1.jpg`, `page-2.jpg`, … so locations are `epubcfi(/6/{2n}[page-n.jpg])`.
 * foliate-js turns the step index into the page number and ignores the name, so the WebView
 * PDF reader and this source read each other's positions and bookmarks (§9.1).
 */
class PdfComicSource(
    file: File,
    cacheDir: File,
    key: String = ZipComicSource.defaultKey(file),
) : ComicSource {
    private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer: PdfRenderer = try {
        PdfRenderer(descriptor)
    } catch (e: Throwable) {
        descriptor.close()
        throw e
    }

    /**
     * [PdfRenderer] allows one open page at a time; also guards [close]. Fair, so a page
     * render waits for at most one size read of [size]'s batch, not for all of them.
     */
    private val lock = ReentrantLock(true)

    @Volatile
    private var closed = false

    override val pages: List<ComicPage> = List(renderer.pageCount) { index ->
        ComicPage(index, pageName(index), size = 0)
    }

    override val comicInfo: ComicInfo? = null

    /** Rendered sizes, filled on first use of each page; read without the lock. */
    private val sizes = AtomicReferenceArray<PageSize?>(pages.size)
    private val rendered = ConcurrentHashMap<Int, File>()
    private val renderLocks = ConcurrentHashMap<Int, Mutex>()

    /** Render and encode at most this many pages at once: each bitmap can take ~48 MB. */
    private val renderPermits = Semaphore(RENDER_PERMITS)

    private val cache = PdfPageCache(
        comicDir = ComicPageSizes.bookCacheDir(cacheDir, key).parentFile!!,
        key = key,
        stamp = "1:$RENDER_WIDTH:$MAX_PIXELS:$JPEG_QUALITY:${file.length()}:${file.lastModified()}",
    )

    override suspend fun open(page: ComicPage): InputStream = file(page).inputStream()

    override suspend fun file(page: ComicPage): File {
        rendered[page.index]?.let { return it }
        val pageLock = renderLocks.getOrPut(page.index) { Mutex() }
        return pageLock.withLock {
            rendered[page.index] ?: withContext(Dispatchers.IO) {
                cache.get(page.index) ?: renderPermits.withPermit { render(page) }
            }.also { rendered[page.index] = it }
        }
    }

    /**
     * The size [file] renders the page at, without rendering it; null when the page cannot be
     * opened. Known sizes are answered without the lock; a missing one is read together with
     * the next missing ones ([SIZE_BATCH]), taking the lock for each page on its own.
     */
    override suspend fun size(page: ComicPage): PageSize? {
        sizes[page.index]?.let { return it }
        return withContext(Dispatchers.IO) {
            var index = page.index
            var read = 0
            while (index < pages.size && read < SIZE_BATCH) {
                if (sizes[index] == null) {
                    val size = try {
                        lock.withLock {
                            check(!closed) { "PdfComicSource is closed" }
                            renderer.openPage(index).use { renderSize(it.width, it.height) }
                        }
                    } catch (e: IllegalStateException) {
                        // Closed, or a page the renderer cannot open.
                        if (index == page.index) return@withContext null
                        break
                    }
                    sizes.compareAndSet(index, null, size)
                    read++
                }
                index++
            }
            sizes[page.index]
        }
    }

    private fun render(page: ComicPage): File {
        val target = cache.target(page.index)
        val temp = File(target.path + ".tmp")
        // Rendering holds the lock: PdfRenderer is not thread-safe and allows one open page.
        val bitmap = lock.withLock {
            if (closed) throw IOException("PdfComicSource is closed")
            renderer.openPage(page.index).use { pdfPage ->
                val size = renderSize(pdfPage.width, pdfPage.height)
                sizes.set(page.index, size)
                val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                // PDF pages are transparent where nothing is drawn; paper is white.
                bitmap.eraseColor(Color.WHITE)
                pdfPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }
        }
        try {
            target.parentFile?.mkdirs()
            temp.outputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                    throw IOException("Cannot encode page ${page.index + 1}")
                }
            }
        } catch (e: IOException) {
            temp.delete()
            throw e
        } finally {
            bitmap.recycle()
        }
        // Closed while encoding: nobody wants the page any more.
        if (closed) {
            temp.delete()
            throw IOException("PdfComicSource is closed")
        }
        if (!temp.renameTo(target)) {
            temp.delete()
            throw IOException("Cannot write ${target.path}")
        }
        // Pages of this book the caps pushed out are rendered again when needed.
        cache.put(page.index, target).forEach { rendered.remove(it) }
        return target
    }

    /** Closes the PDF. The rendered pages stay for the next opening ([PdfPageCache]). */
    override fun close() {
        lock.withLock {
            if (closed) return
            closed = true
            renderer.close()
            descriptor.close()
        }
        rendered.clear()
    }

    companion object {
        /** Pages are rendered this many pixels wide… */
        const val RENDER_WIDTH = 2048

        /** …unless that makes more pixels than this (tall strips): then smaller, same shape. */
        const val MAX_PIXELS = 12_000_000

        private const val JPEG_QUALITY = 90

        /** Pages rendered and encoded at the same time (the page on screen and one preload). */
        private const val RENDER_PERMITS = 2

        /** Page sizes read in one go by [size]. */
        private const val SIZE_BATCH = 16

        fun pageName(index: Int) = "page-${index + 1}.jpg"

        /**
         * The pixel size a page of [widthPt] × [heightPt] points renders at: [RENDER_WIDTH] wide,
         * scaled down to at most [MAX_PIXELS]. A constant, so sizes cached by page name in
         * `pages.json` always match the images.
         */
        fun renderSize(widthPt: Int, heightPt: Int): PageSize {
            val w = widthPt.coerceAtLeast(1).toDouble()
            val h = heightPt.coerceAtLeast(1).toDouble()
            var scale = RENDER_WIDTH / w
            if (w * scale * h * scale > MAX_PIXELS) scale = sqrt(MAX_PIXELS / (w * h))
            return PageSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
        }
    }
}
