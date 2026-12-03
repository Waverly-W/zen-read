package com.zenread.data.ai.lookup

/**
 * The single place that decides whether book text may be shown to the model or listed for the
 * reader during a lookup: only text strictly before the reader's position. Everything fails
 * closed — a missing or unparseable CFI means the text is dropped.
 */
object SpoilerGuard {
    /** Items whose start ([cfiOf]) lies strictly before [boundary], order preserved. */
    fun <T> before(items: List<T>, boundary: String, cfiOf: (T) -> String?): List<T> {
        // The boundary is parsed once for all items; an invalid one keeps nothing.
        val stop = CfiOrder.parse(boundary) ?: return emptyList()
        return items.filter { item -> cfiOf(item)?.let { CfiOrder.isBefore(it, stop) } == true }
    }

    /**
     * RAG chunks that end before [boundary]. A chunk only knows where it starts, so it counts as
     * finished when the chunk after it ([nextStartOf], same book, ordinal + 1) starts at or
     * before the boundary. The last chunk of a book (no successor) is never safe; neither is the
     * chunk the reader is in the middle of.
     */
    fun <T> chunksBefore(chunks: List<T>, boundary: String, nextStartOf: (T) -> String?): List<T> {
        val stop = CfiOrder.parse(boundary) ?: return emptyList()
        return chunks.filter { chunk ->
            val next = nextStartOf(chunk) ?: return@filter false
            val order = CfiOrder.compare(next, stop) ?: return@filter false
            order <= 0
        }
    }
}
