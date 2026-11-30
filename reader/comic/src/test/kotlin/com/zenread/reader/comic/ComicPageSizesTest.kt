package com.zenread.reader.comic

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import javax.imageio.ImageIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
// Real BitmapFactory: the legacy shadow reports 100 × 100 for bytes that are no image.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComicPageSizesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun image(width: Int, height: Int, format: String = "png"): ByteArray {
        val out = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, out)
        return out.toByteArray()
    }

    private val entries = linkedMapOf(
        "1.png" to image(800, 1200),
        "2.gif" to image(1600, 1200, "gif"),
        "3.png" to "not an image".toByteArray(),
        "4.png" to image(700, 5000),
    )

    @Test
    fun readsHeadersAndCaches() = runBlocking {
        val cache = tmp.newFolder()
        val source = MemoryComicSource(entries)
        val progress = mutableListOf<List<PageSize?>>()
        val sizes = ComicPageSizes(source, cache, "book")
        val expected = listOf(PageSize(800, 1200), PageSize(1600, 1200), null, PageSize(700, 5000))
        assertEquals(expected, sizes.load { progress += it })
        assertEquals(expected, sizes.sizes.value)
        assertEquals(listOf(null, null, null, null), progress.first())
        assertEquals(expected, progress.last())
        assertTrue(File(cache, "comic/book/pages.json").isFile)

        // Second opening: only the unreadable page is read again.
        val again = MemoryComicSource(entries)
        assertEquals(expected, ComicPageSizes(again, cache, "book").load())
        assertEquals(1, again.opens)
    }

    @Test
    fun cacheIsKeyedByName() = runBlocking {
        val cache = tmp.newFolder()
        ComicPageSizes(MemoryComicSource(entries), cache, "book").load()
        // Same file names, new page order (a page added in front): sizes follow the names.
        val reordered = MemoryComicSource(linkedMapOf("0.png" to image(10, 20)) + entries)
        val sizes = ComicPageSizes(reordered, cache, "book").load()
        assertEquals(listOf(PageSize(10, 20), PageSize(800, 1200), PageSize(1600, 1200), null, PageSize(700, 5000)), sizes)
        assertEquals(2, reordered.opens)
    }

    @Test
    fun damagedCacheIsRebuilt() = runBlocking {
        val cache = tmp.newFolder()
        File(cache, "comic/book").mkdirs()
        File(cache, "comic/book/pages.json").writeText("{ nope")
        val sizes = ComicPageSizes(MemoryComicSource(entries), cache, "book").load()
        assertEquals(PageSize(800, 1200), sizes[0])
        assertTrue(File(cache, "comic/book/pages.json").readText().contains("\"w\":800"))
    }

    @Test
    fun cancellingKeepsWhatWasRead() = runBlocking {
        val cache = tmp.newFolder()
        val blocked = CompletableDeferred<Unit>()
        val memory = MemoryComicSource(entries)
        // Hangs on the third page until cancelled.
        val source = object : ComicSource by memory {
            override suspend fun <T> read(page: ComicPage, block: (InputStream) -> T): T {
                if (page.index == 2) {
                    blocked.complete(Unit)
                    awaitCancellation()
                }
                return memory.read(page, block)
            }
        }
        val job = async { ComicPageSizes(source, cache, "book").load() }
        blocked.await()
        job.cancel()
        yield()
        assertTrue(job.isCancelled)
        val counting = MemoryComicSource(entries)
        val sizes = ComicPageSizes(counting, cache, "book").load()
        assertEquals(PageSize(700, 5000), sizes[3])
        // Pages 1 and 2 came from the cache; 3 (unreadable) and 4 were read.
        assertEquals(2, counting.opens)
    }
}
