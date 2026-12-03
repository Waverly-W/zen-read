package com.zenread.data.ai.comments

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The book's running "setting card" (docs/ai-comments.md §4.1): main characters, factions,
 * relationships and open foreshadowing, kept small so it fits every prompt. Merged from each
 * chapter's delta; trimmed locally (least recently touched first) when over [BUDGET_CHARS].
 */
@Serializable
data class StoryCard(
    val entries: List<CardEntry> = emptyList(),
    /** Genre guess, a key of [LocalHeat.GENRES] or null. */
    val genre: String? = null,
) {
    fun render(): String = entries.joinToString("\n") { "- [${it.kind}] ${it.name}：${it.note}" }

    fun encode(): String = JSON.encodeToString(serializer(), this)

    companion object {
        /** About 600 tokens of Chinese. */
        const val BUDGET_CHARS = 900
        const val MAX_NOTE = 60
        private val JSON = Json { ignoreUnknownKeys = true }

        fun decode(raw: String?): StoryCard =
            raw?.let { runCatching { JSON.decodeFromString(serializer(), it) }.getOrNull() } ?: StoryCard()
    }
}

@Serializable
data class CardEntry(
    val kind: String,
    val name: String,
    val note: String,
    /** Section where it was first seen. */
    val since: Int,
    /** Section where it was last added or updated. */
    val touched: Int,
)

/** What one chapter changes in the card (call ①'s `cardDelta`). */
data class CardDelta(
    val add: List<Triple<String, String, String>> = emptyList(),
    val update: List<Pair<String, String>> = emptyList(),
    val resolve: List<String> = emptyList(),
    val genre: String? = null,
)

object StoryCardMerger {
    fun merge(card: StoryCard, delta: CardDelta, section: Int): StoryCard {
        val entries = card.entries.associateBy { it.name }.toMutableMap()
        for ((kind, name, note) in delta.add) {
            val key = name.trim().takeIf { it.isNotEmpty() } ?: continue
            val existing = entries[key]
            entries[key] = CardEntry(
                kind = kind.trim().ifEmpty { existing?.kind ?: "其他" },
                name = key,
                note = note.trim().take(StoryCard.MAX_NOTE),
                since = existing?.since ?: section,
                touched = section,
            )
        }
        for ((name, note) in delta.update) {
            val existing = entries[name.trim()] ?: continue
            entries[existing.name] = existing.copy(note = note.trim().take(StoryCard.MAX_NOTE), touched = section)
        }
        for (name in delta.resolve) {
            val existing = entries[name.trim()] ?: continue
            // A resolved thread stays as a fact about a character, but foreshadowing is done.
            if (existing.kind == "伏笔" || existing.kind.equals("foreshadowing", true)) entries.remove(existing.name)
        }
        val merged = StoryCard(entries.values.sortedBy { it.since }, delta.genre?.takeIf { it in LocalHeat.GENRES } ?: card.genre)
        return trim(merged)
    }

    /** Drops least recently touched entries until the rendered card fits. */
    fun trim(card: StoryCard): StoryCard {
        var entries = card.entries
        while (entries.size > 1 && StoryCard(entries).render().length > StoryCard.BUDGET_CHARS) {
            val stalest = entries.minWith(compareBy<CardEntry>({ it.touched }, { it.since }))
            entries = entries - stalest
        }
        return card.copy(entries = entries)
    }

    /** Names first seen in [section]: for the debut feature and the spoiler check. */
    fun newNames(card: StoryCard, section: Int): Set<String> =
        card.entries.filter { it.since == section && it.kind != "伏笔" }.map { it.name }.toSet()
}
