package com.zenread.feature.widget

import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetPlumbingTest {
    @Test
    fun linkParsing() {
        val action = WidgetLinks.ACTION
        assertNull(WidgetLinks.parse("android.intent.action.MAIN", "book", 3, null))
        assertEquals(WidgetLink.Book(3, "epubcfi(/6/4)"), WidgetLinks.parse(action, "book", 3, "epubcfi(/6/4)"))
        assertEquals(WidgetLink.Book(3, null), WidgetLinks.parse(action, "book", 3, " "))
        assertEquals(WidgetLink.Book(3, null), WidgetLinks.parse(action, "book", 3, "x".repeat(5000)))
        assertEquals(WidgetLink.Library, WidgetLinks.parse(action, "book", 0, null))
        assertEquals(WidgetLink.Library, WidgetLinks.parse(action, "book", -2, null))
        assertEquals(WidgetLink.Stats, WidgetLinks.parse(action, "stats", 0, null))
        assertEquals(WidgetLink.Library, WidgetLinks.parse(action, "library", 0, null))
        assertEquals(WidgetLink.Library, WidgetLinks.parse(action, null, 0, null))
    }

    @Test
    fun tablesMapToWidgets() {
        assertEquals(setOf(WidgetKind.CONTINUE_READING, WidgetKind.DAILY_QUOTE), WidgetKind.affectedBy(setOf("books")))
        assertEquals(setOf(WidgetKind.DAILY_QUOTE), WidgetKind.affectedBy(setOf("ANNOTATIONS")))
        assertEquals(setOf(WidgetKind.TODAY), WidgetKind.affectedBy(setOf("reading_sessions", "sync_tombstones")))
        assertEquals(emptySet<WidgetKind>(), WidgetKind.affectedBy(setOf("book_groups")))
    }

    @Test
    fun nextMidnight() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = ZonedDateTime.of(2026, 11, 30, 23, 0, 0, 0, zone)
        assertEquals(3_600_000L + 30_000L, WidgetWork.millisUntilNextMidnight(now))
        // A 23-hour day (DST starts at 02:00 on 2026-03-08 in New York).
        val ny = ZoneId.of("America/New_York")
        val before = ZonedDateTime.of(2026, 3, 8, 0, 0, 0, 0, ny)
        assertEquals(23 * 3_600_000L + 30_000L, WidgetWork.millisUntilNextMidnight(before))
    }

    @Test
    fun coalesceWaitsForQuiet() = runTest {
        val source = flow {
            emit(setOf("a"))
            delay(1_000)
            emit(setOf("b"))
            delay(10_000)
            emit(setOf("c"))
        }
        val times = mutableListOf<Long>()
        val batches = mutableListOf<Set<String>>()
        source.coalesce(quietMs = 5_000, maxWaitMs = 60_000).collect {
            times += currentTime
            batches += it
        }
        assertEquals(listOf(setOf("a", "b"), setOf("c")), batches)
        assertEquals(6_000L, times.first())
    }

    @Test
    fun coalesceFlushesAtMaxWait() = runTest {
        // A change every second for 30 seconds never goes quiet.
        val source = flow {
            repeat(30) {
                emit(setOf(it))
                delay(1_000)
            }
        }
        val batches = source.coalesce(quietMs = 5_000, maxWaitMs = 10_500).toList()
        assertEquals((0 until 30).toSet(), batches.flatten().toSet())
        assertEquals(3, batches.size)
    }
}
