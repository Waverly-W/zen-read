package com.zenread.data.feeds.save

import com.zenread.data.feeds.article.ArticleContent
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArticlePreviewCacheTest {
    private val dir: File = Files.createTempDirectory("preview").toFile().also { it.deleteOnExit() }

    private fun content(n: Int, author: String? = null) = ArticleContent(
        url = "https://example.com/$n?utm_source=rss",
        normalizedUrl = "https://example.com/$n",
        title = "标题 $n",
        author = author,
        siteName = null,
        publishedAt = if (n % 2 == 0) 1_700_000_000_000L + n else null,
        html = "<p>正文 $n</p>",
        coverUrl = null,
    )

    @Test
    fun roundTripsThroughDisk() {
        val entry = PreviewEntry(content(2, author = "某人"), feedUrl = "https://example.com/feed")
        ArticlePreviewCache(dir).put(entry)
        // A new instance has an empty memory and reads the JSON file.
        assertEquals(entry, ArticlePreviewCache(dir).get("https://example.com/2"))
        assertEquals(PreviewEntry(content(3)), PreviewEntry(content(3)).also { ArticlePreviewCache(dir).put(it) }
            .let { ArticlePreviewCache(dir).get("https://example.com/3") })
        assertNull(ArticlePreviewCache(dir).get("https://example.com/404"))
    }

    @Test
    fun removeDeletesBothFiles() {
        val cache = ArticlePreviewCache(dir)
        cache.put(PreviewEntry(content(1)))
        val epub = cache.epubFile("https://example.com/1").apply { writeText("x") }
        cache.remove("https://example.com/1")
        assertFalse(epub.exists())
        assertNull(ArticlePreviewCache(dir).get("https://example.com/1"))
    }

    @Test
    fun pruneKeepsNewest() {
        val cache = ArticlePreviewCache(dir, maxEntries = 2)
        for (n in 1..4) {
            cache.put(PreviewEntry(content(n)))
            cache.epubFile(content(n).normalizedUrl).writeText("epub $n")
            File(dir, ArticlePreviewCache.key(content(n).normalizedUrl) + ".json").setLastModified(1_000_000L * n)
            cache.epubFile(content(n).normalizedUrl).setLastModified(1_000_000L * n)
        }
        cache.prune()
        assertFalse(cache.epubFile("https://example.com/1").exists())
        assertFalse(cache.epubFile("https://example.com/2").exists())
        assertTrue(cache.epubFile("https://example.com/4").exists())
        assertNull(cache.get("https://example.com/1"))
        assertEquals("标题 3", cache.get("https://example.com/3")?.content?.title)
    }

    @Test
    fun ignoresCorruptFiles() {
        val cache = ArticlePreviewCache(dir)
        File(dir.apply { mkdirs() }, ArticlePreviewCache.key("https://example.com/9") + ".json").writeText("{not json")
        assertNull(cache.get("https://example.com/9"))
    }
}
