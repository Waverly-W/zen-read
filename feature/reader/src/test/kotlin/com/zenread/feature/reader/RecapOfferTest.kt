package com.zenread.feature.reader

import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecapOfferTest {
    private val day = 24 * 60 * 60 * 1000L
    private val now = 100 * day

    private fun book(lastReadAt: Long?, progress: Float = 0.4f, format: BookFormat = BookFormat.EPUB) = Book(
        id = 1, title = "t", author = "", format = format, filePath = "", coverPath = null, fileHash = "h",
        lastLocation = null, progress = progress, createdAt = 0, lastReadAt = lastReadAt,
    )

    @Test
    fun `offers after three whole days away`() {
        assertEquals(3, RecapOffer.daysAway(book(now - 3 * day), now))
        assertEquals(40, RecapOffer.daysAway(book(now - 40 * day - 5), now))
        assertNull(RecapOffer.daysAway(book(now - 3 * day + 1), now))
    }

    @Test
    fun `not for unread, just started, finished or picture books`() {
        assertNull(RecapOffer.daysAway(book(null), now))
        assertNull(RecapOffer.daysAway(book(now - 10 * day, progress = 0.01f), now))
        assertNull(RecapOffer.daysAway(book(now - 10 * day, progress = 0.99f), now))
        assertNull(RecapOffer.daysAway(book(now - 10 * day, format = BookFormat.CBZ), now))
    }

    @Test
    fun `reading on three pages ends the offer`() {
        val counter = RecapOffer.ReadOnCounter()
        assertFalse(counter.onPageTurn())
        assertFalse(counter.onPageTurn())
        assertTrue(counter.onPageTurn())
    }
}
