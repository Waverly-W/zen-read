package com.zenread.data.tts.roles

import com.zenread.data.tts.TtsSentence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttributionPlannerTest {
    /** Sentence [n] of paragraph [paragraph] in chapter [chapter]; start offsets chain within it. */
    private fun paragraph(chapter: Int, paragraph: Int, vararg sentences: String): List<TtsSentence> {
        var at = 0
        return sentences.map { text ->
            TtsSentence(text, "epubcfi(/6/$chapter!/4/$paragraph/1,:$at,:${at + text.length})").also { at += text.length }
        }
    }

    private fun plan(passages: List<TtsSentence>, covered: List<Boolean> = passages.map { false }, read: String = "") =
        AttributionPlanner.plan(passages, DialogueTracker().split(passages), covered, read)

    @Test
    fun `a line cut into sentences is one line`() {
        val batch = plan(paragraph(4, 2, "他说：“好。", "我去。”", "她笑了。") + paragraph(4, 4, "“走吧！”"), read = "前文。").batch!!
        assertEquals("他说：“好。我去。”她笑了。\n“走吧！”", batch.text)
        assertEquals(listOf("“好。我去。”", "“走吧！”"), batch.lines.map { batch.text.substring(it.start, it.end) })
        assertEquals("前文。", batch.before)
    }

    @Test
    fun `chapters are saved apart`() {
        val batch = plan(paragraph(4, 2, "“好。”") + paragraph(6, 2, "开头。", "“谁 啊？”")).batch!!
        assertEquals(listOf("“好。”", "“谁 啊？”"), batch.lines.map { batch.text.substring(it.start, it.end) })
        val saved = batch.attributed(listOf("甲", "乙"))
        assertEquals(listOf(4, 6), saved.map { it.section })
        assertEquals(AttributedText(6, "开头。“谁啊？”", listOf(AttributedLine(3, 8, "乙"))), saved[1])
    }

    @Test
    fun `nothing to ask without dialogue or with enough ready`() {
        assertNull(plan(paragraph(4, 2, "没有对话。")).batch)
        val long = "字".repeat(700) + "。"
        val passages = paragraph(4, 2, long) + paragraph(4, 4, long) + paragraph(4, 6, "“好。”")
        val ready = plan(passages)
        assertNull(ready.batch)
        assertEquals(1402 - AttributionPlanner.RUNWAY_CHARS, ready.clearChars)
        assertNotNull(plan(passages.drop(1) + paragraph(4, 8, long, long)).batch)
    }

    @Test
    fun `a batch is bounded and takes a short rest along`() {
        fun chapter(count: Int) = (1..count).flatMap { paragraph(4, it * 2, "“" + "话".repeat(97) + "”。") }
        val big = plan(chapter(100)).batch!!
        assertTrue(big.text.length in AttributionPlanner.BATCH_CHARS..AttributionPlanner.BATCH_CHARS + 200)
        assertEquals(40, plan(chapter(40)).batch!!.lines.size)
    }

    @Test
    fun `small gaps are left alone and small tails wait`() {
        val passages = paragraph(4, 2, "“好。”") + paragraph(4, 4, "字".repeat(500))
        assertNull(plan(passages, listOf(false, true)).batch)
        assertNull(plan(paragraph(4, 2, "字".repeat(500)) + paragraph(4, 4, "“好。”")).batch)
    }

    // --- AttributionLookup ---

    private val text = AttributedText(4, "他说：“好。我去。”“嗯。”她说。“嗯。”", listOf(AttributedLine(3, 10, "甲"), AttributedLine(10, 14, "乙"), AttributedLine(17, 21, "甲")))

    private fun speakers(passages: List<TtsSentence>, texts: List<AttributedText> = listOf(text)): List<List<String?>> {
        val splits = DialogueTracker().split(passages)
        return AttributionLookup.locate(passages, texts).mapIndexed { i, place ->
            splits[i].spans.map { span -> if (span.dialogue && place != null) AttributionLookup.speaker(passages[i].text, span.start, place) else null }
        }
    }

    @Test
    fun `found whether read in sentences or groups`() {
        assertEquals(
            listOf(listOf(null, "甲"), listOf("甲"), listOf("乙", null), listOf("甲")),
            speakers(paragraph(4, 2, "他说：“好。", "我 去。”", "“嗯。”她说。", "“嗯。”")),
        )
        assertEquals(listOf(listOf(null, "甲", "乙", null, "甲")), speakers(paragraph(4, 2, "他说：“好。\n我去。”“嗯。”她说。“嗯。”")))
    }

    @Test
    fun `ambiguous or foreign text is not found`() {
        // “嗯。” alone occurs twice.
        assertNull(AttributionLookup.locate(paragraph(4, 2, "“嗯。”", "别的。"), listOf(text)).first())
        assertNull(AttributionLookup.locate(paragraph(6, 2, "我去。”"), listOf(text)).first())
    }

    @Test
    fun `the latest attribution wins`() {
        val newer = text.copy(lines = text.lines.map { it.copy(speaker = "丙") })
        assertEquals(listOf("丙"), speakers(paragraph(4, 2, "他说：“好。"), listOf(text, newer)).single().filterNotNull())
    }
}
