package com.zenread.data.tts.roles

import com.zenread.data.tts.SpeechParams
import com.zenread.data.tts.SpeechProgress
import com.zenread.data.tts.TtsReplaceRule
import com.zenread.data.tts.TtsTextRewriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechPlanTest {
    private val narrator = SpeechParams("n", 1f, 1f)
    private val actor = SpeechParams("d", 1f, 1f)

    private fun plan(text: String, vararg rules: Pair<String, String>): List<SpeechSegment> {
        val spans = DialogueSplitter.split(text).spans.map { StyledSpan(it.start, it.end, if (it.dialogue) actor else narrator) }
        return SpeechPlan.segments(text, spans, TtsTextRewriter(rules.map { (from, to) -> TtsReplaceRule(from, from, to, regex = true) }))
    }

    private fun List<SpeechSegment>.shown() = map { "${it.params.voice}:${it.text}" }

    @Test
    fun `each voice gets its text`() {
        assertEquals(listOf("d:“好，”", "n:他说，", "d:“走。”"), plan("“好，”他说，“走。”").shown())
        assertEquals(listOf("n:他走了。"), plan("他走了。").shown())
    }

    @Test
    fun `bare punctuation joins its neighbour`() {
        assertEquals(listOf("d:“好。”……“走。”"), plan("“好。”……“走。”").shown())
        assertEquals(listOf("d:——“走。”", "n:他说"), plan("——“走。”他说").shown())
        assertTrue(plan("……").isEmpty())
    }

    @Test
    fun `rules cannot move the cuts`() {
        // Dropping the quotes themselves, growing and shrinking text, and emptying a part.
        assertEquals(listOf("d:好，", "n:他说，", "d:走。"), plan("“好，”他说，“走。”", "[“”]" to "").shown())
        assertEquals(listOf("d:“好好好，”", "n:曾子曰，"), plan("“好，”他说，", "好" to "好好好", "他说" to "曾子曰").shown())
        assertEquals(listOf("d:“好，”，“走。”"), plan("“好，”他说，“走。”", "他说" to "").shown())
        assertTrue(plan("PS：他说“谢谢。”", "^PS：.*$" to "").isEmpty())
    }

    @Test
    fun `offsets and fractions map back to the whole passage`() {
        val text = "“好，”他说，“走。”"
        val segments = plan(text, "他" to "这个人")
        val narration = segments[1]
        assertEquals("这个人说，", narration.text)
        assertEquals(text.indexOf("说"), narration.inPassage(SpeechProgress(offset = 3)).offset)
        val last = segments[2]
        assertEquals(text.indexOf("走"), last.inPassage(SpeechProgress(offset = 1)).offset)
        assertEquals(text.lastIndexOf("“") / text.length.toFloat(), last.inPassage(SpeechProgress(fraction = 0f)).fraction!!, 0.001f)
        assertEquals(1f, last.inPassage(SpeechProgress(fraction = 1f)).fraction!!, 0.001f)
        assertEquals(4f / text.length, segments[0].inPassage(SpeechProgress(fraction = 1f)).fraction!!, 0.001f)
    }
}
