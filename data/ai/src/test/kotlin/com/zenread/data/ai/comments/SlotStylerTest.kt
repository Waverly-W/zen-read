package com.zenread.data.ai.comments

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SlotStylerTest {
    private fun persona(id: Int, catchphrases: List<String> = listOf("不一定吧")) = Persona(
        id = id, nick = "p$id", level = 3, avatarSeed = 1, avatarKind = "color", archetype = Archetype.CONTRARIAN,
        tone = "爱抬杠", minLength = 10, maxLength = 40, emoji = 0.0, typo = 0.0, catchphrases = catchphrases,
        likes = emptySet(), activity = 0.5, examples = emptyList(),
    )

    private val sentence = Sentence(0, 0, 0, 4, "原句。", false)
    private fun slot(p: Persona, filler: Boolean = false) = CommentSlot(0, sentence, p, Angle.QUESTION_MOTIVE, filler)

    @Test
    fun `catchphrases are the exception and never twice in a row`() {
        val random = Random(1)
        val styled = (1..2_000).flatMap { SlotStyler.style(listOf(slot(persona(it)), slot(persona(it))), emptyMap(), random) }
        val share = styled.count { it.style.catchphrase }.toDouble() / styled.size
        // At most one of a persona's two slots in a call may have one.
        assertTrue(share in 0.15..0.21) // (0.2 + 0.8 × 0.2) / 2
        styled.chunked(2).forEach { assertFalse(it[0].style.catchphrase && it[1].style.catchphrase) }

        val justSaidIt = mapOf(1 to listOf("不一定吧，他就是装的"))
        assertTrue((1..500).none { SlotStyler.style(listOf(slot(persona(1))), justSaidIt, Random(it)).single().style.catchphrase })
        assertTrue((1..500).none { SlotStyler.style(listOf(slot(persona(1, emptyList()))), emptyMap(), Random(it)).single().style.catchphrase })
    }

    @Test
    fun `lengths spread toward the short end and forms do not repeat for one persona`() {
        val random = Random(2)
        val p = persona(1)
        val lengths = (1..4_000).map { SlotStyler.length(p, filler = false, random) }
        assertTrue(lengths.all { it in 5..40 })
        assertTrue(lengths.count { it < p.minLength } > 400)
        assertTrue(lengths.sorted()[lengths.size / 2] < 25)
        assertTrue((1..200).all { SlotStyler.length(p, filler = true, random) <= p.minLength })

        val styled = SlotStyler.style(List(6) { slot(p) } + slot(p, filler = true), emptyMap(), Random(3))
        val forms = styled.mapNotNull { it.style.form }
        assertEquals(forms.distinct(), forms)
        assertEquals(null, styled.last().style.form)
        styled.filter { it.style.form == Form.SOUND }.forEach { assertTrue(it.style.length!! <= p.minLength) }
    }
}
