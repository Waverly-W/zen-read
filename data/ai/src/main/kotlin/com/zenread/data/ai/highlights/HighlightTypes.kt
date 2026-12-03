package com.zenread.data.ai.highlights

import java.security.MessageDigest

/**
 * One highlight or note as the highlight chat sees it. Built by the feature layer from the
 * library's annotations; private books never become documents (ARCHITECTURE §21).
 */
data class HighlightDoc(
    val annotationId: Long,
    val bookId: Long,
    val bookTitle: String,
    val bookAuthor: String,
    val chapter: String,
    val cfi: String,
    /** The highlighted text. */
    val text: String,
    /** The reader's own note, if any. */
    val note: String?,
    /** RRGGBB without `#`. */
    val color: String,
    /** The annotation's tags (docs/annotation-library.md). */
    val tags: List<String> = emptyList(),
    /** Book fraction (0–1), orders a book's entries by reading position. */
    val position: Float,
    val createdAt: Long,
) {
    // Computed once per instance (sync diffs and writes read them repeatedly). Properties in the
    // class body are not part of equals/hashCode/toString/copy, so data-class semantics stay as is.

    /** What is keyword-searched and embedded: the highlight, the note and the tags. */
    val body: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        buildString {
            append(text.trim())
            note?.trim()?.takeIf { it.isNotEmpty() }?.let { append("\n").append(it) }
            if (tags.isNotEmpty()) append("\n").append(tags.joinToString(" "))
        }
    }

    /** Changes when anything stored in the index changes. */
    val signature: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        HighlightHashing.hash(
            listOf(bookId, bookTitle, bookAuthor, chapter, cfi, text, note.orEmpty(), color, tags.joinToString("\u001F"), position, createdAt)
                .joinToString("\u001E"),
        )
    }

    /** Changes only when the embedded text changes (a new color keeps the vector). */
    val contentHash: String by lazy(LazyThreadSafetyMode.PUBLICATION) { HighlightHashing.hash(body) }
}

internal object HighlightHashing {
    private val HEX = "0123456789abcdef".toCharArray()

    fun hash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        // 16 bytes are plenty to tell versions of one row apart.
        return hex(digest, HASH_BYTES)
    }

    /** Lowercase hex of the first [count] bytes; the same string as `"%02x".format` per byte. */
    fun hex(bytes: ByteArray, count: Int = bytes.size): String {
        val out = CharArray(count * 2)
        for (i in 0 until count) {
            val b = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX[b ushr 4]
            out[i * 2 + 1] = HEX[b and 0x0F]
        }
        return String(out)
    }

    private const val HASH_BYTES = 16
}

/**
 * Narrows which highlights a question may draw from. Null means "no restriction".
 * Tags match against [HighlightDoc.tags].
 */
data class HighlightFilter(
    val bookIds: Set<Long>? = null,
    /** RRGGBB without `#`, compared case-insensitively. */
    val colors: Set<String>? = null,
    /** Matches highlights carrying at least one of these tags. */
    val tags: Set<String>? = null,
) {
    val isEmpty: Boolean get() = bookIds == null && colors == null && tags == null

    fun matches(bookId: Long, color: String, tags: Collection<String>): Boolean =
        (bookIds == null || bookId in bookIds) &&
            (colors == null || colors.any { it.equals(color, ignoreCase = true) }) &&
            (this.tags == null || tags.any { it in this.tags })

    companion object {
        val NONE = HighlightFilter()
    }
}

/** A highlight chosen for a question. [score] is 0 outside ranked search. */
data class HighlightHit(
    val annotationId: Long,
    val bookId: Long,
    val bookTitle: String,
    val bookAuthor: String,
    val chapter: String,
    val cfi: String,
    val text: String,
    val note: String?,
    val color: String,
    val createdAt: Long,
    val score: Double = 0.0,
    /** The annotation's tags, shown to the model so it can answer questions about them. */
    val tags: List<String> = emptyList(),
)

/** How the entries of a question were chosen; the prompt tells the model which one. */
enum class RetrievalMode {
    /** Few enough highlights that all of them (after the filter) are attached. */
    ALL,

    /** Keyword (and vector, when available) search hits, best first. */
    SEARCH,

    /** Nothing matched; the most recent highlights instead. */
    RECENT,
}

data class HighlightRetrieval(
    val mode: RetrievalMode,
    val hits: List<HighlightHit>,
    /** Highlights that passed the filter (the pool the hits came from). */
    val poolSize: Int,
)

/** Index progress for the chat page. */
data class HighlightIndexState(
    val total: Int = 0,
    /** Entries with a vector from the current embedding model. */
    val embedded: Int = 0,
    val embeddingConfigured: Boolean = false,
    val embedding: Boolean = false,
    /** Last embedding failure, safe to show. */
    val error: String? = null,
) {
    val semanticReady: Boolean get() = embeddingConfigured && total > 0 && embedded >= total
}
