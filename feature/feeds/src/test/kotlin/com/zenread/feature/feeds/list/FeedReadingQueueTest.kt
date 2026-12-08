package com.zenread.feature.feeds.list

import com.zenread.core.model.FeedArticle
import com.zenread.core.model.FeedNeighbours
import com.zenread.feature.feeds.testing.FakeFeedsGateway
import com.zenread.feature.feeds.testing.itemEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedReadingQueueTest {
    private val gateway = FakeFeedsGateway()
    private val queue = FeedReadingQueue(ArticleOpener(gateway, fileExists = { false }))

    @Test
    fun neighboursFollowTheRememberedList() {
        queue.remember(listOf(5, 3, 9))

        assertEquals(FeedNeighbours(previous = null, next = 3), queue.neighbours(5))
        assertEquals(FeedNeighbours(previous = 5, next = 9), queue.neighbours(3))
        assertEquals(FeedNeighbours(previous = 3, next = null), queue.neighbours(9))
        assertNull(queue.neighbours(4))
    }

    @Test
    fun rememberingAnotherListReplacesTheFirst() {
        queue.remember(listOf(1, 2))
        queue.remember(listOf(7, 8))

        assertNull(queue.neighbours(1))
        assertEquals(FeedNeighbours(previous = 7, next = null), queue.neighbours(8))
    }

    @Test
    fun openLeadsToTheBookOrAPreviewAndMarksTheItemRead() = runTest {
        gateway.items[1] = itemEntity(1, savedBookId = 3)
        gateway.existingBooks += 3L
        gateway.items[2] = itemEntity(2)

        assertEquals(FeedArticle.Book(1, 3), queue.open(1))
        val preview = queue.open(2) as FeedArticle.Preview
        assertEquals(2L, preview.feedItemId)
        assertEquals(2L, preview.preview.feedItemId)
        assertEquals(listOf(1L, 2L), gateway.seen)
    }

    @Test
    fun itemsThatCannotOpenGiveNull() = runTest {
        gateway.items[1] = itemEntity(1, url = null)

        assertNull(queue.open(1))
        assertNull(queue.open(42))
        assertTrue(gateway.previewsBuilt.isEmpty())
    }
}
