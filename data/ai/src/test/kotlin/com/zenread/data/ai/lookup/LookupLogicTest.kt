package com.zenread.data.ai.lookup

import com.zenread.data.ai.chat.ChatRole
import com.zenread.data.ai.prompt.BookInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookupLogicTest {
    private val headings = LookupHeadings("Meaning here", "In this book")

    @Test
    fun `lookup prompt forbids spoilers and outside knowledge`() {
        val messages = LookupPrompts.lookupMessages(BookInfo("Dune", "Herbert"), "English", headings, LookupContext(term = "Muad'Dib"))
        val system = messages.first { it.role == ChatRole.SYSTEM }.content
        assertTrue(system.contains("Never reveal"))
        assertTrue(system.contains("Do not use anything you may know about this book"))
        assertTrue(system.contains("## Meaning here"))
        assertTrue(system.contains("## In this book"))
    }

    @Test
    fun `lookup turn marks the selection and lists earlier mentions`() {
        val turn = LookupPrompts.lookupUserTurn(
            LookupContext(
                term = "Gurney",
                chapterTitle = "Book One",
                paragraphBefore = "Paul looked at ",
                paragraphAfter = " and smiled.",
                occurrences = listOf(Occurrence("epubcfi(/6/2)", "Ch 1", "met ", "Gurney", " Halleck")),
                occurrenceCount = 7,
                recentText = "recent",
            ),
        )
        assertTrue(turn.contains("Paul looked at [[Gurney]] and smiled."))
        assertTrue(turn.contains("total=\"7\""))
        assertTrue(turn.contains("- (Ch 1) met Gurney Halleck"))
        assertTrue(turn.endsWith("Look up: \"Gurney\""))
    }

    @Test
    fun `glossary parsing tolerates fences, prose and unknown kinds`() {
        val reply = """
            Here you go:
            ```json
            {"entries":[{"name":"Paul","kind":"character","note":"Heir."},{"name":"Arrakis","kind":"Location","note":"Desert planet."},
            {"name":"paul","kind":"character","note":"dup"},{"name":"","kind":"term"},{"name":"Spice","kind":"weird","note":"x"}]}
            ```
        """.trimIndent()
        val entries = LookupPrompts.parseGlossary(reply)
        assertEquals(listOf("Paul", "Arrakis", "Spice"), entries.map { it.name })
        assertEquals(listOf(GlossaryKind.CHARACTER, GlossaryKind.PLACE, GlossaryKind.OTHER), entries.map { it.kind })
        assertEquals(emptyList<GlossaryEntry>(), LookupPrompts.parseGlossary("sorry, no"))
        assertEquals(1, LookupPrompts.parseGlossary("""[{"name":"A","kind":"term","note":""}]""").size)
    }

    @Test
    fun `sampler keeps short text whole and fits long text in the budget`() {
        assertEquals("a${TextSampler.GAP}b", TextSampler.sample(listOf("a", " ", "b"), 100))
        val sections = listOf("x".repeat(50_000), "y".repeat(10_000), "z".repeat(20_000) + "END")
        val sampled = TextSampler.sample(sections, 6_000)
        assertTrue(sampled.length <= 6_000)
        assertTrue(sampled.contains('x') && sampled.contains('y'))
        // The latest text read is always included.
        assertTrue(sampled.endsWith("END"))
        assertEquals("", TextSampler.sample(emptyList(), 100))
    }

    @Test
    fun `glossary cache never offers a list built past the position`() {
        fun saved(cfi: String, fraction: Float, at: Long) = SavedGlossary(1, cfi, fraction, emptyList(), at)
        val early = saved("epubcfi(/6/4!/4/2)", 0.10f, 1)
        val later = saved("epubcfi(/6/12!/4/2)", 0.40f, 2)
        val all = listOf(early, later)

        val atLater = GlossaryCache.choose(all, "epubcfi(/6/12!/4/2/1:0)", 0.41f)!!
        assertEquals(later, atLater.glossary)
        assertFalse(atLater.stale)

        assertTrue(GlossaryCache.choose(all, "epubcfi(/6/30!/4/2)", 0.60f)!!.stale)

        // Went back: only the early list is safe.
        assertEquals(early, GlossaryCache.choose(all, "epubcfi(/6/8!/4/2)", 0.25f)!!.glossary)
        assertNull(GlossaryCache.choose(all, "epubcfi(/6/2!/4/2)", 0.01f))
        assertNull(GlossaryCache.choose(listOf(saved("bad", 0f, 3)), "epubcfi(/6/2)", 0.5f))
    }

    @Test
    fun `prunes all but the newest glossaries`() {
        val list = (1..7L).map { SavedGlossary(1, "epubcfi(/6/$it)", 0f, emptyList(), it) }
        assertEquals(listOf(2L, 1L), GlossaryCache.toPrune(list).map { it.createdAt })
    }
}
