package com.zenread.data.tts.roles

/**
 * Whether two passages in reading order belong to one paragraph, judged from their CFIs. The
 * text source reports sentences (or groups of up to 240 characters), and a quote goes on from
 * one to the next only inside a paragraph. Pure.
 */
object ParagraphFlow {
    /**
     * True when [next] continues the paragraph [previous] ends in: it starts at the very point
     * the other ends, or one of them borders on text that sits directly in the element holding
     * both (`text <em>text</em>`), which paragraphs next to each other never do.
     */
    fun continues(previous: String?, next: String?): Boolean {
        val end = previous?.let { point(it, end = true) } ?: return false
        val start = next?.let { point(it, end = false) } ?: return false
        if (end == start) return true
        val a = steps(end)
        val b = steps(start)
        val common = a.zip(b).takeWhile { (x, y) -> x == y }.size
        // The same text node with a gap: the source skipped something, but not a paragraph.
        if (common == a.size && common == b.size) return true
        return isOwnText(a, common) || isOwnText(b, common)
    }

    /**
     * The chapter a CFI points into, as the step of its spine item: a number that grows in
     * reading order. [NO_SECTION] when it is not known.
     */
    fun section(cfi: String?): Int = cfi
        ?.substringBefore('!', "")
        ?.replace(assertion, "")
        ?.substringAfterLast('/')
        ?.toIntOrNull()
        ?: NO_SECTION

    const val NO_SECTION = 0

    /** [steps] leave the common element at [common] straight into a text node (an odd step). */
    private fun isOwnText(steps: List<String>, common: Int): Boolean =
        steps.size == common + 1 && steps.last().toIntOrNull()?.let { it % 2 == 1 } == true

    /** Start or end point of a range CFI, without its id assertions. */
    private fun point(cfi: String, end: Boolean): String? {
        val body = cfi.trim().removeSurrounding("epubcfi(", ")").replace(assertion, "")
        val parts = body.split(',')
        return when (parts.size) {
            1 -> body
            3 -> parts[0] + if (end) parts[2] else parts[1]
            else -> null
        }
    }

    /** Element and text steps, the character offset dropped. The section step stays part of the path. */
    private fun steps(point: String): List<String> =
        point.substringBeforeLast(':').replace("!", "/!").split('/').filter { it.isNotEmpty() }

    private val assertion = Regex("""\[(?:\^.|[^]^])*]""")
}
