package com.zenread.data.ai.comments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentPromptsTest {
    private val sentences = listOf(
        Sentence(0, 0, 0, 4, "他来了。", false),
        Sentence(1, 0, 4, 8, "她走了。", false),
        Sentence(2, 1, 0, 3, "杀！", true),
    )
    private val prompt = ChapterPrompt("书", "作者", "第一章", StoryCard(), "", emptyList(), sentences, english = false)

    @Test
    fun `both calls share a cached prefix`() {
        val hot = CommentPrompts.hotspots(prompt)
        val persona = PersonaPool.parse(
            """{"personas":[{"id":1,"nick":"阿树","archetype":"roaster","len":[3,9],"likes":["funny"],"examples":["笑死"]}]}""",
        ).single()
        val comments = CommentPrompts.comments(prompt, listOf(CommentSlot(1, sentences[2], persona, Angle.ROAST, false)))
        assertEquals(hot.take(2), comments.take(2))
        assertTrue(hot[1].cacheBreakpoint)
        assertTrue(hot.drop(2).none { it.cacheBreakpoint })
        assertTrue(comments.last().content.contains("#1 ⟨2⟩ @阿树 — 吐槽"))
    }

    @Test
    fun `marks every sentence and keeps paragraphs on their own lines`() {
        assertEquals("⟨0⟩他来了。⟨1⟩她走了。\n⟨2⟩杀！", CommentPrompts.markedText(sentences))
    }

    @Test
    fun `parses hotspots leniently`() {
        val reply = """
            好的：
            ```json
            {"hot":[{"sid":2,"score":5,"type":"hype"},{"sid":9,"score":3,"type":"twist"},{"sid":0,"score":"4","type":"反转"}],
             "summary":"他来了，她走了。","cardDelta":{"add":[{"kind":"人物","name":"他","note":"主角"}],"resolve":["玉佩"]},
             "chapterHeat":7,"genre":"xuanhuan"}
            ```
        """.trimIndent()
        val parsed = CommentPrompts.parseHotspots(reply, sentences.size)!!
        assertEquals(mapOf(2 to (5 to HotType.HYPE), 0 to (4 to HotType.TWIST)), parsed.hot)
        assertEquals("他来了，她走了。", parsed.summary)
        assertEquals(5, parsed.chapterHeat)
        assertEquals("他", parsed.delta.add.single().second)
        assertEquals(listOf("玉佩"), parsed.delta.resolve)
        assertNull(CommentPrompts.parseHotspots("no json here", 3))
    }

    @Test
    fun `parses comments and skips empty ones`() {
        val parsed = CommentPrompts.parseComments("""{"comments":[{"slot":1,"text":"好家伙"},{"slot":2,"text":"  "},{"slot":"3","text":"6"}]}""")
        assertEquals(mapOf(1 to "好家伙", 3 to "6"), parsed)
    }

    @Test
    fun `slots carry their style and personas see what they said lately`() {
        val persona = PersonaPool.parse(
            """{"personas":[{"id":1,"nick":"阿树","archetype":"roaster","len":[3,9],"catchphrases":["笑死"],"examples":["笑死"]}]}""",
        ).single()
        val slots = listOf(
            CommentSlot(1, sentences[0], persona, Angle.ROAST, false, style = SlotStyle(length = 6, form = Form.QUESTION, catchphrase = false)),
            CommentSlot(2, sentences[2], persona, Angle.MEME, false, style = SlotStyle(length = 3, catchphrase = true)),
        )
        val task = CommentPrompts.comments(prompt, slots, mapOf(1 to listOf("笑死我了😂", "又来"), 9 to listOf("别人"))).last().content
        assertTrue(task.contains("#1 ⟨0⟩ @阿树 — 吐槽｜约6字｜用问句\n"))
        assertTrue(task.contains("#2 ⟨2⟩ @阿树 — 玩梗｜约3字｜可带口头禅"))
        assertTrue(task.contains("@阿树：「笑死我了」 「又来」"))
        assertFalse(task.contains("别人"))
    }
}
