package com.zenread.data.ai.comments

import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reader's personas (§6.5): merging with the shipped pools and joining books' circles. */
class PersonaCatalogTest {
    private fun asset(name: String) = PersonaPool.parse(File("src/main/assets/personas/$name").readText())
    private val zh = asset("zh.json")
    private val en = asset("en.json")
    private val builtins = mapOf(PersonaCatalog.ZH to zh, PersonaCatalog.EN to en)

    private fun row(persona: Persona, language: String = "zh", custom: Boolean = false, enabled: Boolean = true, pinned: Boolean = false, deleted: Boolean = false) =
        PersonaEntity(persona.id, language, PersonaPool.encode(persona).toString(), custom, enabled, pinned, deleted, updatedAt = 1)

    private fun custom(id: Int, nick: String = "我的马甲") = zh.first().copy(id = id, nick = nick, tone = "慢条斯理")

    @Test
    fun `every shipped persona survives encoding`() {
        for (p in zh + en) assertEquals(p, PersonaPool.parseOne(PersonaPool.encode(p).toString()))
        assertNull(PersonaPool.parseOne("""{"id":1,"nick":"","archetype":"roaster","len":[3,9]}"""))
    }

    @Test
    fun `changes replace built-ins and the reader's own come first`() {
        val edited = zh[3].copy(nick = "改过的", tone = "阴阳怪气", catchphrases = listOf("就这"))
        val mine = custom(PersonaCatalog.CUSTOM_IDS + 5)
        val gone = custom(PersonaCatalog.CUSTOM_IDS + 6)
        val rows = listOf(
            row(edited),
            row(zh[4], enabled = false),
            row(zh[5].copy(nick = "已恢复"), deleted = true),
            row(mine, custom = true, pinned = true),
            row(gone, custom = true, deleted = true),
        )
        val all = PersonaCatalog.merge(builtins, rows)
        assertEquals(201, all.size)
        assertEquals(mine, all.first().persona)
        assertTrue(all.first().custom && all.first().pinned)
        val byId = all.associateBy { it.persona.id }
        assertEquals(edited, byId.getValue(edited.id).persona)
        assertTrue(byId.getValue(edited.id).modified)
        assertFalse(byId.getValue(zh[4].id).enabled)
        assertEquals(zh[5], byId.getValue(zh[5].id).persona)
        assertFalse(byId.getValue(zh[5].id).modified)
        assertNull(byId[gone.id])
        assertEquals(PersonaCatalog.EN, byId.getValue(en.first().id).language)
    }

    @Test
    fun `circles follow the reader's changes`() {
        val stored = CastBuilder.build(zh, Random(3)).map { CastEntity("h", it.persona.id, it.regular) }
        val first = stored.first().personaId
        val renamed = zh.first { it.id == first }.copy(nick = "新名字")
        val mine = custom(PersonaCatalog.CUSTOM_IDS + 1)
        val mineEnglish = custom(PersonaCatalog.CUSTOM_IDS + 2)
        val disabled = stored[1].personaId
        val personas = PersonaCatalog.merge(
            builtins,
            listOf(
                row(renamed),
                row(zh.first { it.id == disabled }, enabled = false),
                row(mine, custom = true, pinned = true),
                row(mineEnglish, language = "en", custom = true, pinned = true),
            ),
        )
        val resolved = CastBuilder.resolve(stored, personas, PersonaCatalog.ZH, Random(3))
        assertTrue(resolved.added.isEmpty())
        val ids = resolved.cast.map { it.persona.id }
        assertEquals("新名字", resolved.cast.first().persona.nick)
        assertFalse(disabled in ids)
        assertTrue(mine.id in ids && resolved.cast.single { it.persona.id == mine.id }.regular)
        assertFalse(mineEnglish.id in ids)
        assertEquals(CastBuilder.SIZE, resolved.cast.size) // 30 − 1 disabled + 1 pinned
    }

    @Test
    fun `a circle mostly disabled is topped up and a new one is drawn from enabled personas`() {
        val stored = CastBuilder.build(zh, Random(5)).map { CastEntity("h", it.persona.id, it.regular) }
        val off = stored.take(20).map { id -> row(zh.first { it.id == id.personaId }, enabled = false) }
        val personas = PersonaCatalog.merge(builtins, off)
        val resolved = CastBuilder.resolve(stored, personas, PersonaCatalog.ZH, Random(5))
        assertEquals(CastBuilder.SIZE, resolved.cast.size)
        assertEquals(20, resolved.added.size)
        assertTrue(resolved.added.none { a -> stored.any { it.personaId == a.persona.id } })

        val fresh = CastBuilder.resolve(emptyList(), personas, PersonaCatalog.ZH, Random(5))
        assertEquals(CastBuilder.SIZE, fresh.added.size)
        assertTrue(fresh.cast.all { member -> personas.single { it.persona.id == member.persona.id }.enabled })
    }
}
