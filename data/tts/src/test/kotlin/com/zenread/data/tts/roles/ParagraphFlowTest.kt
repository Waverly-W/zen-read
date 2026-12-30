package com.zenread.data.tts.roles

import com.zenread.data.tts.TtsSentence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParagraphFlowTest {
    private fun flows(a: String?, b: String?) = ParagraphFlow.continues(a, b)

    @Test
    fun `sentences of one text node`() {
        assertTrue(flows("epubcfi(/6/8!/4/2/1,:0,:12)", "epubcfi(/6/8!/4/2/1,:12,:30)"))
        assertTrue(flows("epubcfi(/6/8[c1]!/4/2[p1]/1,:0,:12)", "epubcfi(/6/8[c1]!/4/2[p1],/1:12,/3:4)"))
    }

    @Test
    fun `inline elements stay in the paragraph`() {
        assertTrue(flows("epubcfi(/6/8!/4/2/1,:0,:12)", "epubcfi(/6/8!/4/2/2/1,:0,:3)"))
        assertTrue(flows("epubcfi(/6/8!/4/2/2/1,:0,:3)", "epubcfi(/6/8!/4/2/3,:0,:9)"))
    }

    @Test
    fun `the next paragraph or chapter does not continue`() {
        assertFalse(flows("epubcfi(/6/8!/4/2/1,:0,:12)", "epubcfi(/6/8!/4/4/1,:0,:9)"))
        assertFalse(flows("epubcfi(/6/8!/4/2/1,:0,:12)", "epubcfi(/6/10!/4/2/1,:0,:9)"))
        assertFalse(flows(null, "epubcfi(/6/10!/4/2/1,:0,:9)"))
        assertFalse(flows("epubcfi(/6/10!/4/2/1,:0,:9)", "nonsense"))
    }

    // --- DialogueTracker ---

    private fun p(text: String, paragraph: Int, start: Int) =
        TtsSentence(text, "epubcfi(/6/8!/4/$paragraph/1,:$start,:${start + text.length})")

    private fun dialogue(split: QuoteSplit) = split.spans.map { it.dialogue }

    @Test
    fun `a speech goes on through the sentences of its paragraph only`() {
        val tracker = DialogueTracker()
        val a = p("他说：“第一句。", 2, 0)
        val b = p("第二句。", 2, 8)
        val c = p("第三句。", 4, 0)
        assertEquals(listOf(listOf(false, true), listOf(true), listOf(false)), tracker.split(listOf(a, b, c)).map(::dialogue))
        // Alone, and when stepping back, it is remembered.
        assertTrue(tracker.knows(b))
        assertEquals(listOf(true), dialogue(tracker.split(listOf(b)).single()))
    }

    @Test
    fun `starting in the middle of a speech looks for its end`() {
        val b = p("第二句。", 2, 8)
        val c = p("第三句。”他走了。", 2, 12)
        assertEquals(listOf(listOf(true), listOf(true, false)), DialogueTracker().split(listOf(b, c)).map(::dialogue))
    }
}
