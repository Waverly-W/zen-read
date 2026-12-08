package com.zenread.feature.feeds.list

import com.zenread.data.feeds.db.FullTextStatus
import com.zenread.feature.feeds.testing.FakeFeedsGateway
import com.zenread.feature.feeds.testing.feedEntity
import com.zenread.feature.feeds.testing.itemEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArticleOpenerTest {
    private val gateway = FakeFeedsGateway().apply {
        feedEntities[1] = feedEntity(1, title = "Example Blog", url = "https://example.com/feed.xml")
    }
    private val files = HashSet<String>()
    private val opener = ArticleOpener(gateway, fileExists = { it in files })

    @Test
    fun savedItemOpensTheBook() = runTest {
        gateway.items[1] = itemEntity(1, savedBookId = 7)
        gateway.existingBooks += 7L

        assertEquals(OpenTarget.Book(7), opener.open(1))
        assertEquals(listOf(1L), gateway.seen)
        assertTrue(gateway.previewsBuilt.isEmpty())
    }

    @Test
    fun deletedBookFallsBackToPreview() = runTest {
        gateway.items[1] = itemEntity(1, savedBookId = 7)

        val target = opener.open(1)

        assertTrue(target is OpenTarget.Preview)
        assertEquals(listOf(1L to null), gateway.savedBooks)
    }

    @Test
    fun unsavedItemOpensPreviewFromFeedContent() = runTest {
        gateway.items[1] = itemEntity(1, contentHtml = "<p>Full body</p>")

        val target = opener.open(1) as OpenTarget.Preview

        val (url, content, itemId) = gateway.previewsBuilt.single()
        assertEquals("https://example.com/post/1", url)
        assertEquals(1L, itemId)
        assertEquals("<p>Full body</p>", content.html)
        assertEquals("Title 1", content.title)
        assertEquals("Example Blog", content.siteName)
        assertEquals("https://example.com/feed.xml", content.feedUrl)
        assertEquals(1L, target.preview.feedItemId)
        assertEquals(listOf(1L), gateway.seen)
    }

    @Test
    fun summaryOnlyItemIsEscapedIntoAParagraph() = runTest {
        gateway.items[1] = itemEntity(1, contentHtml = null, summary = "a < b & c")

        opener.open(1)

        assertEquals("<p>a &lt; b &amp; c</p>", gateway.previewsBuilt.single().second.html)
    }

    @Test
    fun readItemIsNotMarkedAgain() = runTest {
        gateway.items[1] = itemEntity(1, seenAt = 5)

        opener.open(1)

        assertTrue(gateway.seen.isEmpty())
    }

    @Test
    fun previewIsReusedWhileItsFileExists() = runTest {
        gateway.items[1] = itemEntity(1)
        val first = (opener.open(1) as OpenTarget.Preview).preview
        files += first.filePath

        val second = (opener.open(1) as OpenTarget.Preview).preview

        assertEquals(first, second)
        assertEquals(1, gateway.previewsBuilt.size)
    }

    @Test
    fun missingPreviewFileIsRebuilt() = runTest {
        gateway.items[1] = itemEntity(1)
        val first = (opener.open(1) as OpenTarget.Preview).preview
        // The system cleared cacheDir: the file is gone.

        val second = (opener.open(1) as OpenTarget.Preview).preview

        assertEquals(2, gateway.previewsBuilt.size)
        assertTrue(first.filePath != second.filePath)
    }

    @Test
    fun changedContentIsRebuilt() = runTest {
        gateway.items[1] = itemEntity(1, contentHtml = "<p>Summary</p>")
        files += (opener.open(1) as OpenTarget.Preview).preview.filePath
        gateway.items[1] = gateway.items.getValue(1).copy(contentHtml = "<p>Extracted full text</p>")

        opener.open(1)

        assertEquals("<p>Extracted full text</p>", gateway.previewsBuilt.last().second.html)
    }

    @Test
    fun summaryOnlyItemIsExtractedBeforeThePreview() = runTest {
        gateway.items[1] = itemEntity(1, contentHtml = null, summary = "Just a teaser")
        gateway.fullTexts[1] = "<p>" + "Full article. ".repeat(60) + "</p>"
        var unreadWhileFetching = false

        // Still unread while the page loads, so the row (and its progress) stays in the unread list.
        opener.open(1, onFetchingFullText = { unreadWhileFetching = gateway.seen.isEmpty() })

        assertTrue(unreadWhileFetching)
        assertEquals(listOf(1L), gateway.seen)
        assertEquals(listOf(1L), gateway.fullTextRequests)
        assertTrue(gateway.previewsBuilt.single().second.html.startsWith("<p>Full article."))
    }

    @Test
    fun failedExtractionPreviewsTheSummary() = runTest {
        gateway.items[1] = itemEntity(1, contentHtml = null, summary = "Just a teaser")

        opener.open(1)

        assertEquals(listOf(1L), gateway.fullTextRequests)
        assertEquals("<p>Just a teaser</p>", gateway.previewsBuilt.single().second.html)
    }

    @Test
    fun slowExtractionGivesUpAndPreviewsTheSummary() = runTest {
        gateway.items[1] = itemEntity(1, contentHtml = null, summary = "Just a teaser")
        gateway.fullTexts[1] = "<p>late</p>"
        gateway.fullTextDelayMillis = ArticleOpener.FULL_TEXT_TIMEOUT_MILLIS + 1_000

        opener.open(1)

        assertEquals("<p>Just a teaser</p>", gateway.previewsBuilt.single().second.html)
    }

    @Test
    fun longOrExtractedItemsOpenWithoutFetching() = runTest {
        gateway.items[1] = itemEntity(1, contentHtml = "<p>" + "x".repeat(600) + "</p>")
        gateway.items[2] = itemEntity(2, contentHtml = "<p>short but extracted</p>", fullTextStatus = FullTextStatus.DONE)

        opener.open(1)
        opener.open(2)

        assertTrue(gateway.fullTextRequests.isEmpty())
    }

    @Test
    fun itemWithoutLinkIsUnavailable() = runTest {
        gateway.items[1] = itemEntity(1, url = null)

        assertEquals(OpenTarget.Unavailable, opener.open(1))
        assertEquals(OpenTarget.Unavailable, opener.open(404))
    }
}
