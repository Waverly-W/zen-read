package com.zenread.data.ai.comments

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryCardTest {
    @Test
    fun `merges additions, updates and resolved foreshadowing`() {
        var card = StoryCardMerger.merge(
            StoryCard(),
            CardDelta(add = listOf(Triple("人物", "林舟", "主角的师兄"), Triple("伏笔", "玉佩", "来历不明")), genre = "xuanhuan"),
            section = 3,
        )
        assertEquals(setOf("林舟", "玉佩"), StoryCardMerger.newNames(card, 3) + "玉佩")
        card = StoryCardMerger.merge(card, CardDelta(update = listOf("林舟" to "其实是卧底"), resolve = listOf("玉佩")), section = 5)
        assertEquals(listOf("林舟"), card.entries.map { it.name })
        assertEquals("其实是卧底", card.entries.single().note)
        assertEquals(3, card.entries.single().since)
        assertEquals(5, card.entries.single().touched)
        assertEquals("xuanhuan", card.genre)
        assertEquals(card, StoryCard.decode(card.encode()))
    }

    @Test
    fun `trims the stalest entries to fit`() {
        val entries = (0 until 60).map { CardEntry("人物", "角色$it", "一".repeat(30), since = it, touched = it) }
        val card = StoryCardMerger.trim(StoryCard(entries))
        assertTrue(card.render().length <= StoryCard.BUDGET_CHARS)
        assertEquals("角色59", card.entries.last().name)
        assertTrue(card.entries.none { it.name == "角色0" })
    }

    @Test
    fun `unknown genres are ignored and bad json decodes empty`() {
        val card = StoryCardMerger.merge(StoryCard(genre = "romance"), CardDelta(genre = "other"), 1)
        assertEquals("romance", card.genre)
        assertEquals(StoryCard(), StoryCard.decode("{oops"))
    }
}
