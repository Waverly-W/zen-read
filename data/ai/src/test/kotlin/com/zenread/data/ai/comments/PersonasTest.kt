package com.zenread.data.ai.comments

import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonasTest {
    private fun asset(name: String) = File("src/main/assets/personas/$name").readText()

    @Test
    fun `shipped pools parse completely`() {
        val zh = PersonaPool.parse(asset("zh.json"))
        val en = PersonaPool.parse(asset("en.json"))
        assertEquals(150, zh.size)
        assertEquals(50, en.size)
        assertTrue((zh + en).map { it.id }.toSet().size == 200)
        assertEquals(Archetype.entries.toSet(), zh.map { it.archetype }.toSet())
        assertTrue(zh.all { it.examples.isNotEmpty() && it.likes.isNotEmpty() })
        // Examples must not trip the AI-phrase filter themselves.
        assertTrue((zh + en).flatMap { it.examples }.none { CommentPolisher.isBanned(it) })
    }

    @Test
    fun `invalid entries are skipped`() {
        val json = """{"personas":[
            {"id":1,"nick":"a","archetype":"roaster","len":[3,9],"likes":["funny"]},
            {"id":2,"nick":"b","archetype":"nobody","len":[3,9]},
            {"id":3,"nick":"c","archetype":"lurker","len":[9,3]}
        ]}"""
        assertEquals(listOf(1), PersonaPool.parse(json).map { it.id })
        assertEquals(emptyList<Persona>(), PersonaPool.parse("not json"))
    }

    @Test
    fun `a book's circle is stable and has its regulars`() {
        val pool = PersonaPool.parse(asset("zh.json"))
        val a = CastBuilder.build(pool, Random(42))
        val b = CastBuilder.build(pool, Random(42))
        assertEquals(a, b)
        assertEquals(CastBuilder.SIZE, a.size)
        assertEquals(CastBuilder.REGULARS, a.count { it.regular })
    }

    @Test
    fun `picker keeps one archetype per sentence and caps distinct personas`() {
        val pool = PersonaPool.parse(asset("zh.json"))
        val cast = CastBuilder.build(pool, Random(7))
        val sentences = (0 until 20).map { Sentence(it, it, 0, 5, "句子$it。", false) }
        val demands = sentences.map { PersonaPicker.Demand(it, HotType.TWIST, 4) }
        val slots = PersonaPicker.assign(demands, cast, Random(7))
        assertEquals(80, slots.size)
        assertEquals((1..80).toList(), slots.map { it.index })
        assertTrue(slots.map { it.persona.id }.toSet().size <= PersonaPicker.MAX_PER_CHAPTER)
        for ((_, group) in slots.groupBy { it.sentence.sid }) {
            assertEquals(group.size, group.map { it.persona.archetype }.toSet().size)
        }
        assertTrue(slots.all { it.type == HotType.TWIST })
    }

    @Test
    fun `blocked personas never speak and fillers get the filler angle`() {
        val pool = PersonaPool.parse(asset("zh.json"))
        val cast = CastBuilder.build(pool, Random(1)).mapIndexed { i, m -> m.copy(blocked = i != 0) }
        val s = Sentence(0, 0, 0, 3, "好。", true)
        val slots = PersonaPicker.assign(listOf(PersonaPicker.Demand(s, HotType.DAILY, 3, filler = true)), cast, Random(1))
        assertEquals(1, slots.size)
        assertEquals(cast[0].persona.id, slots.single().persona.id)
        assertEquals(Angle.FILLER, slots.single().angle)
    }
}
