package com.zenread.data.feeds.save

import com.zenread.core.database.ArticleDao
import com.zenread.core.database.ArticleEntity
import com.zenread.data.feeds.article.ImageSource
import com.zenread.data.feeds.extract.ArticleFetchException
import com.zenread.data.feeds.extract.ExtractedArticle
import com.zenread.data.library.ImportOutcome
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArticleSaverTest {
    private val cacheDir: File = Files.createTempDirectory("saver").toFile().also { it.deleteOnExit() }
    private val dao = FakeArticleDao()
    private val importer = FakeImporter()
    private val loads = AtomicInteger()
    private var page: (String) -> LoadedPage = { url ->
        LoadedPage(url, extracted("正文".repeat(100)), PageMeta(siteName = "示例站"))
    }

    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)

    private fun saver(clock: () -> Long = { 1000L }, images: ImageSource = ImageSource { _, _ -> null }) = ArticleSaver(
        cacheDir = cacheDir,
        pages = PageLoader { url ->
            loads.incrementAndGet()
            delay(10)
            page(url)
        },
        importer = importer,
        articles = dao,
        images = images,
        io = Dispatchers.IO,
        clock = clock,
    )

    private fun extracted(text: String) = ExtractedArticle(
        title = "一篇文章 - 示例站",
        byline = null,
        contentHtml = "<p>$text</p><p><img src=\"https://example.com/a.png\"/></p>",
        textContent = text,
        excerpt = null,
        siteName = null,
        publishedTime = null,
        lang = null,
        length = text.length,
    )

    @Test
    fun savesOnceAndRecordsArticle() = runTest {
        val saver = saver()
        val first = saver.save("https://example.com/p?utm_source=rss", FallbackContent(html = "<p>短</p>", feedUrl = "https://example.com/feed"))
        assertEquals(SaveResult.Saved(1, alreadyExisted = false), first)
        val row = dao.rows.getValue(1)
        assertEquals("https://example.com/p", row.url)
        assertEquals("示例站", row.siteName)
        assertEquals("https://example.com/feed", row.feedUrl)
        assertEquals(1000L, row.savedAt)
        assertEquals("一篇文章.epub", importer.names.single())

        assertEquals(SaveResult.Saved(1, alreadyExisted = true), saver.save("https://example.com/p#top"))
        assertEquals(1, loads.get())
        assertTrue("temporary EPUBs are deleted", File(cacheDir, "feeds/tmp").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun concurrentSavesOfSameUrlFetchOnce() = runTest {
        val saver = saver()
        val results = (1..4).map { async(Dispatchers.Default) { saver.save("https://example.com/same") } }.awaitAll()
        assertEquals(1, loads.get())
        assertEquals(1, importer.names.size)
        assertEquals(setOf(1L), results.map { (it as SaveResult.Saved).bookId }.toSet())
        assertEquals(3, results.count { (it as SaveResult.Saved).alreadyExisted })
    }

    @Test
    fun fetchFailureWithoutFallbackFails() = runTest {
        page = { throw ArticleFetchException("HTTP 404", 404) }
        val result = saver().save("https://example.com/missing")
        assertEquals(SaveResult.Failed(SaveFailure.HTTP_ERROR, "HTTP 404", 404), result)
        assertEquals(SaveResult.Failed(SaveFailure.INVALID_URL), saver().save("ftp://example.com/x"))
        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun fetchFailureUsesFallback() = runTest {
        page = { throw ArticleFetchException("timeout") }
        val result = saver().save("https://example.com/f", FallbackContent(html = "<p>订阅全文</p>", title = "订阅标题"))
        assertEquals(SaveResult.Saved(1, alreadyExisted = false), result)
        assertTrue(importer.chapters.single().contains("订阅全文"))
    }

    @Test
    fun promoteReusesPreviewContentAndKeepsChapterText() = runTest {
        val saver = saver(images = ImageSource { _, _ -> png })
        val content = (saver.fetchContent("https://example.com/prev") as ContentResult.Loaded).content
        val preview = saver.buildPreview(content, feedItemId = 7)
        assertEquals("https://example.com/prev", preview.url)
        assertEquals(7L, preview.feedItemId)
        assertTrue(File(preview.filePath).isFile)
        val previewChapter = chapter(File(preview.filePath).readBytes())

        // The page changed meanwhile; promoting must not fetch it again.
        page = { url -> LoadedPage(url, extracted("改过的正文"), PageMeta()) }
        val saved = saver.promote(preview)
        assertEquals(SaveResult.Saved(1, alreadyExisted = false), saved)
        assertEquals(1, loads.get())
        val savedChapter = importer.chapters.single()
        // Only the image sources differ (remote in the preview, packed when saved).
        assertTrue(savedChapter.contains("../images/00001.png"))
        assertEquals(previewChapter.replace(Regex("<img[^>]*>"), "IMG"), savedChapter.replace(Regex("<img[^>]*>"), "IMG"))
        assertTrue(savedChapter.contains("正文正文"))
    }

    @Test
    fun saveAfterSummaryPreviewFetchesThePage() = runTest {
        val saver = saver()
        saver.buildPreview("https://example.com/sum", FallbackContent(html = "<p>只有摘要</p>", title = "标题"))

        val result = saver.save("https://example.com/sum", FallbackContent(html = "<p>只有摘要</p>", title = "标题"))

        assertEquals(SaveResult.Saved(1, alreadyExisted = false), result)
        assertEquals(1, loads.get())
        val chapter = importer.chapters.single()
        assertTrue(chapter.contains("正文正文"))
        assertTrue(!chapter.contains("只有摘要"))
    }

    @Test
    fun saveFallsBackToPreviewWhenOffline() = runTest {
        val saver = saver()
        saver.buildPreview("https://example.com/off", FallbackContent(html = "<p>预览里的正文</p>", title = "标题"))
        page = { throw ArticleFetchException("timeout") }

        val result = saver.save("https://example.com/off")

        assertEquals(SaveResult.Saved(1, alreadyExisted = false), result)
        assertTrue(importer.chapters.single().contains("预览里的正文"))
    }

    @Test
    fun previewFromFeedNeedsNoNetwork() = runTest {
        val preview = saver().buildPreview("https://example.com/feeditem", FallbackContent(html = "<p>摘要</p>", title = "标题 | 博客", siteName = "博客"))
        assertEquals("标题", preview.title)
        assertEquals(0, loads.get())
    }

    private class FakeImporter : EpubImporter {
        val names = mutableListOf<String>()
        val chapters = mutableListOf<String>()
        private val byHash = HashMap<String, Long>()

        override suspend fun import(file: File, displayName: String): ImportOutcome {
            val bytes = file.readBytes()
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            byHash[hash]?.let { return ImportOutcome.Duplicate(displayName, it) }
            names += displayName
            chapters += chapter(bytes)
            val id = byHash.size + 1L
            byHash[hash] = id
            return ImportOutcome.Imported(displayName, id)
        }
    }

    class FakeArticleDao : ArticleDao {
        val rows = LinkedHashMap<Long, ArticleEntity>()
        private val flow = MutableStateFlow<List<ArticleEntity>>(emptyList())

        override suspend fun upsert(article: ArticleEntity) {
            check(rows.values.none { it.url == article.url && it.bookId != article.bookId }) { "UNIQUE constraint failed: articles.url" }
            rows[article.bookId] = article
            flow.value = rows.values.toList()
        }

        override suspend fun findByUrl(url: String) = rows.values.firstOrNull { it.url == url }
        override suspend fun get(bookId: Long) = rows[bookId]
        override fun observeAll(): Flow<List<ArticleEntity>> = flow
        override suspend fun delete(bookId: Long) {
            rows.remove(bookId)
            flow.value = rows.values.toList()
        }
    }

    companion object {
        fun chapter(epub: ByteArray): String {
            ZipInputStream(ByteArrayInputStream(epub)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: error("no chapter")
                    if (entry.name == "OEBPS/text/00001.xhtml") return zip.readBytes().toString(Charsets.UTF_8)
                }
            }
        }
    }
}
