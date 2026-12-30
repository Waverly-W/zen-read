package com.zenread.data.tts.roles

import com.zenread.data.tts.TtsSentence

/**
 * Splits passages into narration and dialogue as they come from the text source, remembering
 * which quote each one starts inside of: a line of dialogue is often several sentences, and only
 * the first and last carry the marks. Belongs to one playback session; not thread-safe.
 */
internal class DialogueTracker {
    private class Entry(val open: QuoteMark?)

    /** State at the start of each passage seen, by CFI. */
    private val entries = object : LinkedHashMap<String, Entry>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > MAX_ENTRIES
    }

    /** Whether [passage]'s state at the start is known, so no look at what follows is needed. */
    fun knows(passage: TtsSentence): Boolean = passage.cfi in entries

    /** Splits [passages], which follow each other in the book. */
    fun split(passages: List<TtsSentence>): List<QuoteSplit> {
        var open: QuoteMark? = null
        return passages.mapIndexed { index, passage ->
            val known = passage.cfi?.let(entries::get)
            val entry = when {
                known != null -> known.open
                index == 0 -> lookAhead(passages)
                ParagraphFlow.continues(passages[index - 1].cfi, passage.cfi) -> open
                else -> null
            }
            passage.cfi?.let { entries[it] = Entry(entry) }
            DialogueSplitter.split(passage.text, entry).also { open = it.open }
        }
    }

    private fun lookAhead(passages: List<TtsSentence>): QuoteMark? {
        val paragraph = passages.withIndex()
            .takeWhile { (i, passage) -> i == 0 || ParagraphFlow.continues(passages[i - 1].cfi, passage.cfi) }
        return DialogueSplitter.openAtStart(paragraph.map { it.value.text })
    }

    private companion object {
        const val MAX_ENTRIES = 1_000
    }
}
