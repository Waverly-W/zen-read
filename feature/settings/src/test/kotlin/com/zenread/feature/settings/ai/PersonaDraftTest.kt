package com.zenread.feature.settings.ai

import com.zenread.data.ai.comments.Archetype
import com.zenread.data.ai.comments.HotType
import com.zenread.data.ai.comments.Persona
import com.zenread.data.ai.comments.PersonaInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaDraftTest {
    private val info = PersonaInfo(
        persona = Persona(
            id = 7, nick = "夜读三更", level = 7, avatarSeed = 3, avatarKind = "color", archetype = Archetype.DETECTIVE,
            tone = "神神叨叨", minLength = 10, maxLength = 60, emoji = 0.1, typo = 0.02,
            catchphrases = listOf("我赌五毛"), likes = setOf(HotType.TWIST), activity = 0.7, examples = listOf("内鬼是他", "细思极恐"),
        ),
        language = "zh",
        custom = false,
    )

    @Test
    fun anUntouchedFormIsNotDirtyAndGivesBackThePersona() {
        val draft = PersonaDraft.of(info, isNew = false)
        assertFalse(draft.dirty)
        assertEquals(info, draft.toInfo())
    }

    @Test
    fun linesAreTrimmedAndBlankOnesDropped() {
        val draft = PersonaDraft.of(info, isNew = false).copy(nick = "  新名字 ", catchphrases = "就这\n\n  离谱  \n就这", examples = "")
        val p = draft.toInfo().persona
        assertEquals("新名字", p.nick)
        assertEquals(listOf("就这", "离谱"), p.catchphrases)
        assertEquals(emptyList<String>(), p.examples)
        assertTrue(draft.dirty)
    }

    @Test
    fun nickAndStyleAreRequired() {
        val blank = PersonaDraft.of(info, isNew = true).copy(nick = " ", tone = "")
        assertTrue(blank.nickError && blank.toneError && !blank.valid)
        assertTrue(blank.copy(nick = "x".repeat(41)).nickError)
        assertTrue(blank.copy(nick = "名字", tone = "短句").valid)
    }
}
