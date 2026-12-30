package com.zenread.data.tts.roles

import com.zenread.data.tts.TtsSentence
import kotlinx.serialization.Serializable

/** A line of dialogue, `[start, end)` in the squeezed text, and who says it (null: unclear). */
@Serializable
data class AttributedLine(val start: Int, val end: Int, val speaker: String?)

/**
 * A stretch of a chapter with its speakers worked out. [text] has all whitespace removed: the
 * same words reach the player cut into sentences or into groups, depending on the engine, and
 * matching the bare text finds them either way.
 */
data class AttributedText(val section: Int, val text: String, val lines: List<AttributedLine>)

/** Finds passages in [AttributedText]s. Pure. */
internal object AttributionLookup {
    /** Text compared to tell repeated short sentences (“嗯。”) apart. */
    private const val PROBE_CHARS = 60

    fun squeeze(text: String): String = text.filterNot(Char::isWhitespace)

    /** Where a passage was found: [offset] in the squeezed text of [source]. */
    class Place(val source: AttributedText, val offset: Int)

    /**
     * Places of [passages], which follow each other in the book; null for those not covered.
     * [texts] are in the order they were worked out; the latest wins.
     */
    fun locate(passages: List<TtsSentence>, texts: List<AttributedText>): List<Place?> {
        if (texts.isEmpty()) return passages.map { null }
        val squeezed = passages.map { squeeze(it.text) }
        val sections = passages.map { ParagraphFlow.section(it.cfi) }
        val newestFirst = texts.asReversed()
        val places = mutableListOf<Place?>()
        for (i in passages.indices) {
            val own = squeezed[i]
            if (own.isEmpty()) {
                places += null
                continue
            }
            val probe = StringBuilder(own)
            var next = i + 1
            while (probe.length < PROBE_CHARS && next < passages.size && sections[next] == sections[i]) probe.append(squeezed[next++])
            val before = places.lastOrNull()?.takeIf { sections[i - 1] == sections[i] }
            places += newestFirst.firstNotNullOfOrNull { source ->
                if (source.section != sections[i]) return@firstNotNullOfOrNull null
                val offset = unique(source.text, probe.toString())
                    // Right after the passage before.
                    ?: before?.takeIf { it.source === source }?.let { it.offset + squeezed[i - 1].length }
                        ?.takeIf { source.text.startsWith(own, it) }
                    // The probe may run past the end of what was worked out.
                    ?: unique(source.text, own)
                offset?.let { Place(source, it) }
            }
        }
        return places
    }

    /** The offset of [part] when [text] has it exactly once. */
    private fun unique(text: String, part: String): Int? =
        text.indexOf(part).takeIf { it >= 0 && it == text.lastIndexOf(part) }

    /** Who says the dialogue starting at [start] of [passage], found at [place]. */
    fun speaker(passage: String, start: Int, place: Place): String? {
        val at = place.offset + squeeze(passage.substring(0, start)).length
        return place.source.lines.firstOrNull { at >= it.start && at < it.end }?.speaker
    }
}
