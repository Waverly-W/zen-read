package com.zenread.data.ai.comments

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentPolisherTest {
    private val persona = Persona(
        id = 1, nick = "n", level = 3, avatarSeed = 1, avatarKind = "initial", archetype = Archetype.ROASTER,
        tone = "", minLength = 2, maxLength = 20, emoji = 0.0, typo = 0.0, catchphrases = emptyList(),
        likes = setOf(HotType.FUNNY), activity = 0.5, examples = emptyList(),
    )

    private fun draft(sid: Int, text: String) =
        DraftComment(CommentSlot(1, Sentence(sid, 0, 0, 4, "原句。", false), persona, Angle.ROAST, false), text)

    @Test
    fun `drops AI-sounding comments, near duplicates and spoilers`() {
        val out = CommentPolisher.polish(
            listOf(
                draft(0, "这段描写细腻地展现了主角的内心"),
                draft(0, "笑死，主角又开始装了"),
                draft(0, "笑死，主角又开始装了吧"),
                draft(1, "沈七肯定有问题"),
                draft(2, "沈七来了"),
            ),
            heat = doubleArrayOf(1.0, 1.0, 1.0),
            random = Random(1),
            spoilers = mapOf(1 to setOf("沈七")),
        )
        assertEquals(listOf("笑死，主角又开始装了", "沈七来了"), out.map { it.text })
    }

    @Test
    fun `length is cut at a stop or the comment dropped`() {
        assertEquals("短的。", CommentPolisher.fitLength("短的。", 20, english = false))
        val long = "这个人真的太离谱了吧，" + "怎么会这样".repeat(10)
        val cut = CommentPolisher.fitLength(long, 10, english = false)
        assertEquals("这个人真的太离谱了吧", cut)
        assertNull(CommentPolisher.fitLength("一".repeat(60), 10, english = false))
        assertNull(CommentPolisher.fitLength((1..20).joinToString(" ") { "w" }, 5, english = true))
    }

    @Test
    fun `cleaning strips wrappers`() {
        assertEquals("好家伙", CommentPolisher.clean("  “好家伙” "))
        assertEquals("first", CommentPolisher.clean("- first"))
        assertNull(CommentPolisher.clean("   "))
    }

    @Test
    fun `likes are heavy-tailed and hotter sentences get more`() {
        val random = Random(9)
        val cool = (1..2_000).map { CommentPolisher.likes(0.0, false, random) }
        val hot = (1..2_000).map { CommentPolisher.likes(3.0, false, random) }
        assertTrue(hot.average() > cool.average() * 3)
        assertTrue(cool.sorted()[1_000] < cool.max() / 10)
    }
}
