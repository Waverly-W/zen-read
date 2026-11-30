package com.zenread.feature.quotecard

import com.zenread.feature.quotecard.QuoteCardText.QuoteSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuoteCardTextTest {

    @Test
    fun cjkCountsDouble() {
        assertEquals(4, QuoteCardText.weight("读书"))
        assertEquals(5, QuoteCardText.weight("hello"))
        assertEquals(5, QuoteCardText.weight("a 书,"))
        // Surrogate pair (CJK extension B) is one wide character.
        assertEquals(2, QuoteCardText.weight("𠀀"))
    }

    @Test
    fun normalizeTrimsLinesAndDropsBlankOnes() {
        val text = "  第一段  \n\n\n　　第二段\n  two   spaces\there "
        assertEquals("第一段\n第二段\ntwo spaces here", QuoteCardText.normalize(text))
    }

    @Test
    fun shortTextIsNotTruncated() {
        assertEquals("短句。", QuoteCardText.truncate("短句。", 10))
    }

    @Test
    fun cjkTruncationStaysWithinBudget() {
        val text = "天".repeat(400)
        val cut = QuoteCardText.truncate(text, QuoteCardText.MAX_QUOTE_WEIGHT)
        assertTrue(cut.endsWith(QuoteCardText.ELLIPSIS))
        assertTrue(QuoteCardText.weight(cut) <= QuoteCardText.MAX_QUOTE_WEIGHT)
        assertEquals(349, cut.length - 1)
    }

    @Test
    fun latinTruncationEndsAtWordBoundary() {
        val text = "the quick brown fox jumps over the lazy dog"
        val cut = QuoteCardText.truncate(text, 22)
        assertEquals("the quick brown fox…", cut)
        assertTrue(QuoteCardText.weight(cut) <= 22)
    }

    @Test
    fun truncationDropsTrailingPunctuation() {
        assertEquals("春眠不觉晓…", QuoteCardText.truncate("春眠不觉晓，处处闻啼鸟。", 13))
    }

    @Test
    fun truncationNeverSplitsSurrogatePairs() {
        val text = "𠀀".repeat(10)
        val cut = QuoteCardText.truncate(text, 6)
        assertEquals("𠀀𠀀…", cut)
    }

    @Test
    fun fontSizeStepsDownWithLength() {
        assertEquals(QuoteSize.LARGE, QuoteCardText.quoteSize("人生如逆旅，我亦是行人。"))
        assertEquals(QuoteSize.MEDIUM, QuoteCardText.quoteSize("字".repeat(60)))
        assertEquals(QuoteSize.SMALL, QuoteCardText.quoteSize("a".repeat(300)))
        assertEquals(QuoteSize.SMALLEST, QuoteCardText.quoteSize("字".repeat(300)))
        // Sizes and line heights only ever go down.
        QuoteSize.entries.zipWithNext().forEach { (a, b) ->
            assertTrue(a.fontSp > b.fontSp)
            assertTrue(a.lineHeightSp > b.lineHeightSp)
        }
    }

    @Test
    fun longestQuoteUsesSmallestSize() {
        val quote = QuoteCardText.prepareQuote("很长的句子".repeat(500))
        assertEquals(QuoteSize.SMALLEST, QuoteCardText.quoteSize(quote))
    }

    @Test
    fun chineseTitlesGetBookMarks() {
        assertEquals("《红楼梦》", QuoteCardText.displayTitle("红楼梦"))
        assertEquals("《红楼梦》", QuoteCardText.displayTitle("《红楼梦》"))
        assertEquals("Moby-Dick", QuoteCardText.displayTitle(" Moby-Dick "))
        assertEquals("", QuoteCardText.displayTitle("  "))
    }

    @Test
    fun containsWide() {
        assertTrue(QuoteCardText.containsWide("Vol. 1 上"))
        assertFalse(QuoteCardText.containsWide("Vol. 1"))
    }
}
