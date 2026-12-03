package com.zenread.data.ai.comments

import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterPlannerTest {
    private val cast = CastBuilder.build(PersonaPool.parse(File("src/main/assets/personas/zh.json").readText()), Random(5))

    @Test
    fun `names are spoilers for sentences before their first mention`() {
        val sentences = listOf("他走进酒馆。", "掌柜点了点头。", "沈七推门而入。", "沈七笑了。").mapIndexed { i, t -> Sentence(i, i, 0, t.length, t, true) }
        val spoilers = ChapterPlanner.spoilers(sentences, setOf("沈七", "不存在"))
        assertEquals(mapOf(0 to setOf("沈七"), 1 to setOf("沈七")), spoilers)
    }

    @Test
    fun `plans comments on the hot sentences within budget`() {
        val paragraphs = (0 until 60).map { "第${it}段的内容，平平无奇地叙述着一些事情。" }
        val sentences = SentenceSplitter.split(paragraphs.map { Paragraph(it, "c$it") })
        val plan = ChapterPlanner.plan(
            sentences = sentences,
            paragraphCount = paragraphs.size,
            hot = mapOf(10 to (5 to HotType.TWIST), 30 to (4 to HotType.QUOTE)),
            newNames = emptySet(),
            highlightedParagraphs = emptySet(),
            genre = null,
            budget = 20,
            cast = cast,
            random = Random(5),
            params = CommentAllocator.Params(),
        )
        val bySentence = plan.slots.filter { !it.filler }.groupBy { it.sentence.sid }
        assertTrue(plan.slots.count { !it.filler } <= 20)
        assertTrue(bySentence.getValue(10).size >= bySentence.getValue(30).size)
        assertEquals(HotType.TWIST, bySentence.getValue(10).first().type)
        assertTrue(plan.slots.count { it.filler } in 1..CommentAllocator.MAX_FILLERS)
    }

    @Test
    fun `long chapters split into renumbered windows at paragraph ends`() {
        val paragraphs = (0 until 800).map { "这是一个用来凑长度的段落，第${it}段。" }
        val sentences = SentenceSplitter.split(paragraphs.map { Paragraph(it, null) })
        val windows = CommentGenerator.windows(sentences)
        assertTrue(windows.size > 1)
        assertEquals(sentences.size, windows.sumOf { it.size })
        for (w in windows) assertEquals(w.indices.toList(), w.map { it.sid })
        assertEquals(1, CommentGenerator.windows(sentences.take(20)).size)
    }

    @Test
    fun `sentence hash is stable`() {
        assertEquals(CommentGenerator.hash("他来了。"), CommentGenerator.hash("他来了。"))
        assertTrue(CommentGenerator.hash("他来了。") != CommentGenerator.hash("她来了。"))
    }
}
