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

    private fun draft(sid: Int, text: String, style: SlotStyle = SlotStyle(), who: Persona = persona) =
        DraftComment(CommentSlot(1, Sentence(sid, 0, 0, 4, "原句。", false), who, Angle.ROAST, false, style = style), text)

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

    @Test
    fun `a catchphrase the slot did not ask for is cut from the start`() {
        val phrases = listOf("不一定吧", "我不这么认为")
        assertEquals("他就是装的", CommentPolisher.dropCatchphrase("不一定吧，他就是装的", phrases))
        assertEquals("这不对", CommentPolisher.dropCatchphrase("我不这么认为！这不对", phrases))
        assertEquals("不一定吧他", CommentPolisher.dropCatchphrase("不一定吧他", phrases))
        assertEquals("我看不一定吧", CommentPolisher.dropCatchphrase("我看不一定吧", phrases))
        assertNull(CommentPolisher.dropCatchphrase("不一定吧？？", phrases))
        assertEquals("he's lying", CommentPolisher.dropCatchphrase("Lol, he's lying", listOf("lol")))

        val mouthy = persona.copy(catchphrases = listOf("家人们"))
        val out = CommentPolisher.polish(
            listOf(
                draft(0, "家人们，这谁顶得住", SlotStyle(catchphrase = false), mouthy),
                draft(1, "家人们，又来了", SlotStyle(catchphrase = true), mouthy),
            ),
            heat = doubleArrayOf(1.0, 1.0),
            random = Random(1),
        )
        assertEquals(listOf("这谁顶得住", "家人们，又来了"), out.map { it.text })
    }

    @Test
    fun `a persona does not repeat itself or keep opening the same way`() {
        val recent = mapOf(persona.id to listOf("笑死，又装上了", "我猜他要跑", "笑死，这谁顶得住"))
        val out = CommentPolisher.polish(
            listOf(
                draft(0, "我猜他要跑了"),
                draft(1, "笑死，师父也来了"),
                draft(2, "这下真要打起来"),
                draft(3, "这下没人拦得住"),
                draft(4, "这下谁都跑不了"),
            ),
            heat = DoubleArray(5) { 1.0 },
            random = Random(1),
            recent = recent,
        )
        // A near copy, a third "笑死", and a third "这下" are dropped.
        assertEquals(listOf("这下真要打起来", "这下没人拦得住"), out.map { it.text })
        assertEquals("这下", CommentPolisher.opener("“这下真要打起来”", english = false))
        assertEquals("i think", CommentPolisher.opener("I think, he's done", english = true))
    }

    @Test
    fun `full stops mostly go and typos are one homophone`() {
        val random = Random(4)
        val ends = (1..1_000).map { CommentPolisher.casual("他回来了。", english = false, random) }
        assertTrue(ends.count { it == "他回来了" } in 780..920)
        assertEquals("等等。。", CommentPolisher.casual("等等。。", english = false, random))
        val slipped = (1..200).map { Typos.apply("我已经说过了", english = false, Random(it)) }.toSet()
        assertTrue(slipped.all { it.length == "我已经说过了".length })
        assertTrue("我以经说过了" in slipped)
        assertEquals("your kidding", Typos.apply("you're kidding", english = true, Random(1)))
        assertEquals("abc", Typos.apply("abc", english = false, Random(1)))
    }
}
