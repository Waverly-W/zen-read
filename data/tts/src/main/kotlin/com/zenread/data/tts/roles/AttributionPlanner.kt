package com.zenread.data.tts.roles

import com.zenread.data.tts.TtsSentence

/** Text for one attribution request, by chapter. */
internal class AttributionBatch(val parts: List<Part>, val before: String) {
    class Part(val section: Int, val text: String, val lines: List<TextRange>)

    /** The chapters' text run together, as it is sent. */
    val text: String = parts.joinToString(SEPARATOR) { it.text }

    val lines: List<TextRange> = buildList {
        var offset = 0
        for (part in parts) {
            part.lines.forEach { add(TextRange(it.start + offset, it.end + offset)) }
            offset += part.text.length + SEPARATOR.length
        }
    }

    /** The parts with [speakers], one for each of [lines], ready to be looked up. */
    fun attributed(speakers: List<String?>): List<AttributedText> {
        var line = 0
        return parts.map { part ->
            AttributedText(
                section = part.section,
                text = AttributionLookup.squeeze(part.text),
                lines = part.lines.map {
                    AttributedLine(
                        start = AttributionLookup.squeeze(part.text.substring(0, it.start)).length,
                        end = AttributionLookup.squeeze(part.text.substring(0, it.end)).length,
                        speaker = speakers.getOrNull(line++),
                    )
                },
            )
        }
    }

    private companion object {
        const val SEPARATOR = "\n\n"
    }
}

/**
 * Decides when to ask who is speaking, and about how much text. Pure. A request covers about
 * [BATCH_CHARS] characters (10–15 minutes of speech) and is made when less than [RUNWAY_CHARS]
 * of worked-out text is left, so a long listen costs a few requests an hour.
 */
internal object AttributionPlanner {
    const val RUNWAY_CHARS = 1_200
    const val BATCH_CHARS = 3_500

    /** What is left of the chapter after a batch is added to it when it is this short. */
    private const val TAIL_CHARS = 800

    /** A gap between worked-out stretches shorter than this is not worth a request. */
    private const val GAP_CHARS = 200

    /** A request this small at the end of the known text can wait while this much is still ready. */
    private const val SMALL_BATCH_CHARS = 800
    private const val WAIT_RUNWAY_CHARS = 300

    /** Text before the batch sent along for context. */
    private const val BEFORE_CHARS = 400

    /** [batch] to ask about now, if any; else nothing to do for the next [clearChars] characters. */
    class Plan(val batch: AttributionBatch?, val clearChars: Int)

    /**
     * [passages] start at the one being read; [splits] and [covered] belong to them. [read] is
     * the text just before.
     */
    fun plan(passages: List<TtsSentence>, splits: List<QuoteSplit>, covered: List<Boolean>, read: String): Plan {
        fun needsSpeaker(i: Int) = !covered[i] && splits[i].spans.any { it.dialogue }
        var from = 0
        while (true) {
            while (from < passages.size && !needsSpeaker(from)) from++
            val runway = (0 until from).sumOf { passages[it].text.length }
            if (from == passages.size || runway > RUNWAY_CHARS) return Plan(null, (runway - RUNWAY_CHARS).coerceAtLeast(0))
            val to = end(passages, splits, covered, from)
            val size = (from until to).sumOf { passages[it].text.length }
            // The next chapter may not be loaded yet; while there is time, wait for more to ask about.
            if (to == passages.size && size < SMALL_BATCH_CHARS && runway >= WAIT_RUNWAY_CHARS) return Plan(null, 0)
            if (size >= GAP_CHARS || to == passages.size || !covered[to]) {
                val before = (listOf(read) + passages.subList(0, from).map { it.text }).joinToString("").takeLast(BEFORE_CHARS)
                return Plan(AttributionBatch(parts(passages, splits, from, to), before), 0)
            }
            from = to
        }
    }

    private fun end(passages: List<TtsSentence>, splits: List<QuoteSplit>, covered: List<Boolean>, from: Int): Int {
        var to = from
        var chars = 0
        while (to < passages.size && !covered[to] && chars < BATCH_CHARS) chars += passages[to++].text.length
        if (to == passages.size || covered[to]) return to
        // Take a short rest of the chapter along instead of asking again for it.
        val section = ParagraphFlow.section(passages[to].cfi)
        var rest = to
        var restChars = 0
        while (rest < passages.size && !covered[rest] && ParagraphFlow.section(passages[rest].cfi) == section) {
            restChars += passages[rest++].text.length
            if (restChars > TAIL_CHARS) break
        }
        if (restChars <= TAIL_CHARS) return rest
        // Don't stop in the middle of a line of dialogue.
        while (to < passages.size && !covered[to] && splits[to - 1].open != null &&
            ParagraphFlow.continues(passages[to - 1].cfi, passages[to].cfi)
        ) to++
        return to
    }

    private fun parts(passages: List<TtsSentence>, splits: List<QuoteSplit>, from: Int, to: Int): List<AttributionBatch.Part> =
        (from until to).groupBy { ParagraphFlow.section(passages[it].cfi) }.map { (section, indices) ->
            val text = StringBuilder()
            val lines = mutableListOf<TextRange>()
            for (i in indices) {
                val sameParagraph = text.isNotEmpty() && ParagraphFlow.continues(passages[i - 1].cfi, passages[i].cfi)
                if (text.isNotEmpty() && !sameParagraph) text.append('\n')
                val base = text.length
                splits[i].spans.filter { it.dialogue }.forEach { span ->
                    // The rest of a line that began in the sentence before.
                    if (sameParagraph && span.start == 0 && splits[i].continued && lines.isNotEmpty()) {
                        lines[lines.lastIndex] = lines.last().copy(end = base + span.end)
                    } else {
                        lines += TextRange(base + span.start, base + span.end)
                    }
                }
                text.append(passages[i].text)
            }
            AttributionBatch.Part(section, text.toString(), lines)
        }
}
