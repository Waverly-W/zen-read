package com.zenread.data.feeds.parser

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedDatesTest {
    private fun millis(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test
    fun rfc822Variants() {
        val expected = millis("2024-12-02T08:00:00Z")
        listOf(
            "Mon, 02 Dec 2024 08:00:00 GMT",
            "Mon, 02 Dec 2024 08:00:00 +0000",
            "Mon, 2 Dec 2024 08:00:00 UT",
            "02 Dec 2024 08:00:00 GMT",
            "Mon, 02 Dec 24 08:00:00 GMT",
            "Mon, 02 Dec 2024 16:00:00 +0800",
            "Mon, 02 Dec 2024 03:00:00 EST",
            "  Mon,  02 Dec 2024 08:00 GMT ",
            // Wrong weekday: java.time would reject it if the weekday were checked.
            "Fri, 02 Dec 2024 08:00:00 GMT",
            "Mon, 02 Dec 2024 08:00:00",
        ).forEach { assertEquals(it, expected, FeedDates.parse(it)) }
    }

    @Test
    fun isoVariants() {
        val expected = millis("2024-08-19T00:03:40Z")
        listOf(
            "2024-08-19T00:03:40Z",
            "2024-08-19T00:03:40+00:00",
            "2024-08-19T00:03:40-00:00",
            "2024-08-19T08:03:40+08:00",
            "2024-08-19T08:03:40+0800",
            "2024-08-19T00:03:40.000Z",
            "2024-08-19 08:03:40+08:00",
            "2024-08-19T00:03:40",
            "2024-08-19 00:03:40",
        ).forEach { assertEquals(it, expected, FeedDates.parse(it)) }
    }

    @Test
    fun dateOnly() {
        assertEquals(millis("2024-08-19T00:00:00Z"), FeedDates.parse("2024-08-19"))
        assertEquals(millis("2024-08-19T00:00:00Z"), FeedDates.parse("Aug 19, 2024"))
    }

    @Test
    fun garbage() {
        assertNull(FeedDates.parse(""))
        assertNull(FeedDates.parse("yesterday"))
    }

    @Test
    fun publishedClampsTheFuture() {
        val now = millis("2026-12-07T00:00:00Z")
        assertEquals(now to false, FeedDates.published(null, now))
        assertEquals(now to false, FeedDates.published("2026-12-09T00:00:00Z", now))
        assertEquals(millis("2026-12-07T23:00:00Z") to true, FeedDates.published("2026-12-07T23:00:00Z", now))
    }
}
