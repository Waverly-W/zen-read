package com.zenread.data.tts.roles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DialogueSplitterTest {
    /** Dialogue in [], narration as it is. */
    private fun marked(text: String, open: QuoteMark? = null): String {
        val split = DialogueSplitter.split(text, open)
        assertEquals("spans cover the text", text, split.spans.joinToString("") { text.substring(it.start, it.end) })
        return split.spans.joinToString("") { span ->
            text.substring(span.start, span.end).let { if (span.dialogue) "[$it]" else it }
        }
    }

    @Test
    fun `text without quotes is narration`() {
        assertEquals("他走了。", marked("他走了。"))
        assertEquals("", marked(""))
    }

    @Test
    fun `every quote style holds dialogue`() {
        assertEquals("[“你好。”]他说。", marked("“你好。”他说。"))
        assertEquals("他说：[「你好。」]", marked("他说：「你好。」"))
        assertEquals("[『走吧！』]她笑了。", marked("『走吧！』她笑了。"))
        assertEquals("[\"Come in,\"] she said.", marked("\"Come in,\" she said."))
    }

    @Test
    fun `dialogue interrupted by narration`() {
        assertEquals("[“好，”]他说，[“我这就去。”]", marked("“好，”他说，“我这就去。”"))
        assertEquals("[“谁？”][“是我。”]", marked("“谁？”“是我。”"))
    }

    @Test
    fun `nested quotes stay in the outer dialogue`() {
        assertEquals("[“他说‘不去’，还说「算了」。”]我答道。", marked("“他说‘不去’，还说「算了」。”我答道。"))
        assertEquals("[「書名是『紅樓夢』，你看過嗎？」]", marked("「書名是『紅樓夢』，你看過嗎？」"))
    }

    @Test
    fun `an open quote runs to the end and is reported`() {
        assertEquals("他说：[“第一段还没完。]", marked("他说：“第一段还没完。"))
        assertEquals(QuoteMark.DOUBLE, DialogueSplitter.split("他说：“还没完。").open)
        assertNull(DialogueSplitter.split("他说：“完了。”").open)
    }

    @Test
    fun `a passage may start inside a quote`() {
        assertEquals("[我走了。”]他说。[“再见。”]", marked("我走了。”他说。“再见。”", QuoteMark.DOUBLE))
        assertEquals("[还在说。]", marked("还在说。", QuoteMark.CORNER))
        assertEquals(QuoteMark.CORNER, DialogueSplitter.split("还在说。", QuoteMark.CORNER).open)
        assertEquals("[」]他说。", marked("」他说。", QuoteMark.CORNER))
    }

    @Test
    fun `quoted terms stay narration`() {
        for (text in listOf(
            "所谓“自由”，不过如此。",
            "“自由”是什么？",
            "“自由”、“平等”和“博爱”写在墙上。",
            "所谓“自由”“平等”都是空话。",
            "大家都知道“老地方”在哪。",
            "这就是传说“天书”。",
            "The so-called \"free world\" is gone.",
        )) assertEquals(text, marked(text))
    }

    @Test
    fun `short lines of dialogue are not terms`() {
        assertEquals("[“好”]，他点头。", marked("“好”，他点头。"))
        assertEquals("他说[“好”]。", marked("他说“好”。"))
        assertEquals("她问道，[“谁”]。", marked("她问道，“谁”。"))
        assertEquals("他只回了一个字：[“滚”]", marked("他只回了一个字：“滚”"))
        assertEquals("他低声[“嗯？”]了一下。", marked("他低声“嗯？”了一下。"))
        assertEquals("He said [\"yes\"] again.", marked("He said \"yes\" again."))
        assertEquals("他推门。[“走”]，她回头。", marked("他推门。“走”，她回头。"))
    }

    @Test
    fun `long quotes in narration count as dialogue`() {
        assertEquals("书上写着[“天下大势分久必合合久必分”]。", marked("书上写着“天下大势分久必合合久必分”。"))
    }

    @Test
    fun `inch marks do not open a quote`() {
        assertEquals("a 12\" pipe and a 5\" one", marked("a 12\" pipe and a 5\" one"))
    }

    @Test
    fun `start state from the closing mark ahead`() {
        assertEquals(QuoteMark.DOUBLE, DialogueSplitter.openAtStart(listOf("中间一句。", "最后一句。”他说。")))
        assertNull(DialogueSplitter.openAtStart(listOf("他说：", "“你好。”")))
        assertNull(DialogueSplitter.openAtStart(listOf("没有引号。")))
    }
}
