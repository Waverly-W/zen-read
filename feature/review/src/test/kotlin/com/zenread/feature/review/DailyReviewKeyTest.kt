package com.zenread.feature.review

import com.zenread.data.review.ReviewFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyReviewKeyTest {
    @Test
    fun `empty key is the daily review`() {
        assertTrue(DailyReviewKey().filter.isAll)
        assertEquals(ReviewFilter.DAILY_KEY, DailyReviewKey().filter.key)
    }

    @Test
    fun `theme keys map to filters`() {
        assertEquals(ReviewFilter(bookId = 7), DailyReviewKey(bookId = 7).filter)
        assertEquals("color:62B0F0", DailyReviewKey(color = "62b0f0").filter.key)
    }
}
