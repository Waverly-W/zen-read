package com.zenread.data.ai.highlights

import com.zenread.data.ai.chat.ChatMessage
import com.zenread.data.ai.chat.ChatRole
import com.zenread.data.ai.prompt.PromptAssembler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightPromptTest {
    private fun hit(id: Long, text: String = "highlight $id", note: String? = null, tags: List<String> = emptyList()) = HighlightHit(
        annotationId = id, bookId = id * 10, bookTitle = "Book $id", bookAuthor = "Author", chapter = "Chapter $id",
        cfi = "epubcfi(/6/4!/4/2:$id)", text = text, note = note, color = "F6C945", createdAt = 0, tags = tags,
    )

    @Test
    fun `user turn lists each highlight's tags`() {
        val turn = HighlightPrompt.userTurn(
            "q",
            HighlightRetrieval(RetrievalMode.ALL, listOf(hit(1, tags = listOf("金句", "habits")), hit(2)), poolSize = 2),
        )
        assertTrue(turn.contains("Highlight: highlight 1\nTags: #金句, #habits\n"))
        assertFalse(turn.contains("Highlight: highlight 2\nTags:"))
    }

    @Test
    fun `refs round trip even when the cfi contains colons`() {
        val ref = HighlightRef(annotationId = 7, bookId = 3, cfi = "epubcfi(/6/4!/4/2,/1:0,/1:12)")
        assertEquals(ref, HighlightRef.decode(ref.encode()))
        assertNull(HighlightRef.decode("epubcfi(/6/4)"))
        assertNull(HighlightRef.decode("zenread-highlight:x:3:cfi"))
    }

    @Test
    fun `citations are numbered in order and point at the highlight`() {
        val citations = HighlightPrompt.citations(listOf(hit(1), hit(2)))
        assertEquals(listOf(1, 2), citations.map { it.number })
        assertEquals("Book 2", citations[1].chapter)
        assertEquals("highlight 2", citations[1].excerpt)
        assertEquals(HighlightRef(2, 20, "epubcfi(/6/4!/4/2:2)"), HighlightRef.decode(citations[1].cfi))
    }

    @Test
    fun `user turn numbers entries and separates highlights from notes`() {
        val turn = HighlightPrompt.userTurn(
            "关于习惯？",
            HighlightRetrieval(RetrievalMode.SEARCH, listOf(hit(1), hit(2, note = "我的想法\n第二行")), poolSize = 300),
        )
        assertTrue(turn.startsWith("<highlights note=\"The 2 highlights most related to this question, out of 300"))
        assertTrue(turn.contains("[1] Book: \"Book 1\" by Author · Chapter: Chapter 1"))
        assertTrue(turn.contains("Highlight: highlight 2\nUser's note: 我的想法 第二行\n"))
        assertFalse(turn.contains("[3]"))
        assertTrue(turn.endsWith("</highlights>\n\n关于习惯？"))
    }

    @Test
    fun `empty retrieval says so`() {
        val turn = HighlightPrompt.userTurn("q", HighlightRetrieval(RetrievalMode.ALL, emptyList(), 0))
        assertTrue(turn.contains("(no highlights in scope)"))
    }

    @Test
    fun `long entries are clipped`() {
        val turn = HighlightPrompt.userTurn("q", HighlightRetrieval(RetrievalMode.ALL, listOf(hit(1, text = "a".repeat(5000))), 1))
        assertTrue(turn.contains("a".repeat(HighlightPrompt.ENTRY_CHARS) + "…"))
        assertFalse(turn.contains("a".repeat(HighlightPrompt.ENTRY_CHARS + 1)))
    }

    @Test
    fun `budget keeps the best entries and always at least one`() {
        val hits = (1L..10L).map { hit(it, text = "x".repeat(1000)) }
        val kept = HighlightPrompt.fitToBudget(hits, budget = 3_500)
        assertEquals(listOf(1L, 2L, 3L), kept.map { it.annotationId })
        assertEquals(1, HighlightPrompt.fitToBudget(hits, budget = 10).size)
    }

    @Test
    fun `messages put the system prompt first and trim history`() {
        val history = (1..40).map { if (it % 2 == 1) ChatMessage.user("u$it") else ChatMessage.assistant("a$it") }
        val messages = HighlightPrompt.messages("Chinese", history, "q", HighlightRetrieval(RetrievalMode.ALL, listOf(hit(1)), 1))
        assertEquals(ChatRole.SYSTEM, messages.first().role)
        assertTrue(messages.first().content.contains("Reply in Chinese"))
        assertEquals(1 + HighlightPrompt.HISTORY_TURNS * 2 + 1, messages.size)
        assertTrue(messages.last().content.endsWith("q"))
    }

    @Test
    fun `cited numbers and links work with the shared citation helpers`() {
        val citations = HighlightPrompt.citations(listOf(hit(1), hit(2), hit(3)))
        val answer = "习惯靠环境[2]，也靠身份认同[1][2]。不存在的[9]。"
        assertEquals(listOf(2, 1, 9), PromptAssembler.citedNumbers(answer))
        val linked = PromptAssembler.linkCitations(answer, citations)
        assertTrue(linked.contains("[2](cite:2)"))
        assertTrue(linked.contains("[9]") && !linked.contains("[9](cite:9)"))
    }
}
