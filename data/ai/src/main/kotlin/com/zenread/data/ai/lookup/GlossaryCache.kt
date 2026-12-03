package com.zenread.data.ai.lookup

/** A saved glossary, generated from the text before [boundaryCfi] (reading progress [fraction]). */
data class SavedGlossary(
    val bookId: Long,
    val boundaryCfi: String,
    val fraction: Float,
    val entries: List<GlossaryEntry>,
    val createdAt: Long,
)

/** Which saved glossary to show at the reader's position. Pure. */
object GlossaryCache {
    /** Progress (0..1) after which a glossary is offered for refreshing. */
    const val STALE_AFTER = 0.05f

    /** Glossaries kept per book. */
    const val KEEP_PER_BOOK = 5

    data class Choice(val glossary: SavedGlossary, val stale: Boolean)

    /**
     * The glossary generated furthest along that is still not past [position]. A glossary built
     * beyond the position (the reader went back, or another device read on) is never chosen: it
     * would describe things the reader has not reached.
     */
    fun choose(saved: List<SavedGlossary>, position: String, fraction: Float): Choice? {
        // Every CFI is parsed once, not on each comparison.
        val here = CfiOrder.parse(position) ?: return null
        val usable = saved.mapNotNull { glossary ->
            val path = CfiOrder.parse(glossary.boundaryCfi) ?: return@mapNotNull null
            (glossary to path).takeIf { CfiOrder.compare(path, here) <= 0 }
        }
        val best = usable.maxWithOrNull { (a, pathA), (b, pathB) ->
            CfiOrder.compare(pathA, pathB).takeIf { it != 0 } ?: a.createdAt.compareTo(b.createdAt)
        }?.first ?: return null
        return Choice(best, stale = fraction - best.fraction >= STALE_AFTER)
    }

    /** Glossaries to delete after saving, oldest first, so at most [KEEP_PER_BOOK] remain. */
    fun toPrune(saved: List<SavedGlossary>): List<SavedGlossary> =
        saved.sortedByDescending { it.createdAt }.drop(KEEP_PER_BOOK)
}
