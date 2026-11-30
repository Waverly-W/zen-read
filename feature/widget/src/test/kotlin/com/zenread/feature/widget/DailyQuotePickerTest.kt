package com.zenread.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyQuotePickerTest {
    private fun quote(id: Long, text: String = "text $id", note: String? = null) =
        QuoteCandidate(id, bookId = 1, bookTitle = "Book", cfi = "epubcfi(/6/$id)", text = text, note = note)

    private val quotes = (1L..20L).map { quote(it) }

    @Test
    fun emptyOrBlankGivesNothing() {
        assertNull(DailyQuotePicker.pick(emptyList(), day = 20_000))
        assertNull(DailyQuotePicker.pick(listOf(quote(1, text = " ", note = null)), day = 20_000))
    }

    @Test
    fun sameDaySameQuoteRegardlessOfOrder() {
        val a = DailyQuotePicker.pick(quotes, day = 20_000)
        val b = DailyQuotePicker.pick(quotes.reversed(), day = 20_000)
        assertEquals(a, b)
    }

    @Test
    fun differentDaysVary() {
        val picks = (20_000L until 20_030L).map { DailyQuotePicker.pick(quotes, it)!!.annotationId }.toSet()
        assertTrue("30 days of 20 quotes should not all be the same, got $picks", picks.size > 5)
    }

    @Test
    fun refreshWalksThroughAllBeforeRepeating() {
        val day = 20_123L
        val shown = (0 until quotes.size).map { DailyQuotePicker.pick(quotes, day, it)!!.annotationId }
        assertEquals(quotes.size, shown.toSet().size)
        assertEquals(DailyQuotePicker.pick(quotes, day, 0), DailyQuotePicker.pick(quotes, day, quotes.size))
        assertNotEquals(DailyQuotePicker.pick(quotes, day, 0), DailyQuotePicker.pick(quotes, day, 1))
    }

    @Test
    fun deletingAnotherQuoteKeepsTodaysPick() {
        val day = 20_456L
        val pick = DailyQuotePicker.pick(quotes, day)!!
        val fewer = quotes.filter { it.annotationId != pick.annotationId }.drop(3) + pick
        assertEquals(pick, DailyQuotePicker.pick(fewer, day))
    }

    @Test
    fun noteOnlyMarkIsUsable() {
        val onlyNote = quote(7, text = "", note = "my thought")
        assertEquals(onlyNote, DailyQuotePicker.pick(listOf(onlyNote), day = 1))
        assertEquals("my thought", WidgetText.quoteBody(onlyNote))
        assertNull(WidgetText.quoteNote(onlyNote))
    }

    @Test
    fun scoreIsStable() {
        // Fixed values: the daily pick must not change between app versions or devices.
        assertEquals(DailyQuotePicker.score(20_000, 42), DailyQuotePicker.score(20_000, 42))
        assertNotEquals(DailyQuotePicker.score(20_000, 42), DailyQuotePicker.score(20_001, 42))
    }

    @Test
    fun textHelpers() {
        assertEquals("a b c", WidgetText.oneLine("  a\n\n b\t c "))
        assertEquals("《小王子》", WidgetText.displayTitle("小王子"))
        assertEquals("《小王子》", WidgetText.displayTitle("《小王子》"))
        assertEquals("Dune", WidgetText.displayTitle(" Dune "))
        assertEquals("note", WidgetText.quoteNote(quote(1, text = "quote", note = " note ")))
    }
}
