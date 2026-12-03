package com.zenread.data.ai.comments

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceSplitterTest {
    private fun split(vararg paragraphs: String, locale: Locale = Locale.CHINESE) =
        SentenceSplitter.split(paragraphs.map { Paragraph(it, "cfi") }, locale)

    private fun texts(vararg paragraphs: String) = split(*paragraphs).map { it.text }

    @Test
    fun `breaks after terminal punctuation`() {
        assertEquals(listOf("他来了。", "她走了！", "真的吗？"), texts("他来了。她走了！真的吗？"))
    }

    @Test
    fun `a quote followed by narration stays one sentence`() {
        assertEquals(listOf("“走！”他说。", "然后转身离开了。"), texts("“走！”他说。然后转身离开了。"))
    }

    @Test
    fun `back-to-back quotes are separate sentences`() {
        assertEquals(listOf("“你来了。”", "“嗯，来了。”"), texts("“你来了。”“嗯，来了。”"))
    }

    @Test
    fun `ellipses and runs of marks end together`() {
        assertEquals(listOf("他看着远方……", "什么也没说！！！", "为什么？！"), texts("他看着远方……什么也没说！！！为什么？！"))
    }

    @Test
    fun `short fragments merge but a one-line paragraph stays`() {
        assertEquals(listOf("好。我们出发吧，天快黑了。"), texts("好。我们出发吧，天快黑了。"))
        val alone = split("杀！")
        assertEquals(1, alone.size)
        assertTrue(alone.single().standalone)
    }

    @Test
    fun `long sentences are cut at commas`() {
        val long = (1..30).joinToString("，") { "这是第${it}个分句" } + "。"
        val parts = texts(long)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= SentenceSplitter.MAX_LENGTH })
        assertEquals(long, parts.joinToString(""))
    }

    @Test
    fun `offsets, ids and paragraphs line up`() {
        val paragraphs = listOf("  第一句。第二句话！ ", "", "第三句在第二段。")
        val sentences = SentenceSplitter.split(paragraphs.map { Paragraph(it, null) })
        assertEquals(listOf(0, 1, 2), sentences.map { it.sid })
        assertEquals(listOf(0, 0, 2), sentences.map { it.paragraph })
        for (s in sentences) assertEquals(s.text, paragraphs[s.paragraph].substring(s.start, s.end))
    }

    @Test
    fun `latin text uses the platform sentence iterator`() {
        val sentences = split("He came back. She left at once! Really, why?", locale = Locale.ENGLISH)
        assertEquals(listOf("He came back.", "She left at once!", "Really, why?"), sentences.map { it.text })
    }
}
