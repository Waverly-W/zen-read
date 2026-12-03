package com.zenread.core.model

/** Rules for annotation tag names. A tag is identified by its (normalized) name. */
object AnnotationTags {
    const val MAX_LENGTH = 40

    /** Display and storage order: case-insensitive, then exact. */
    val ORDER: Comparator<String> = compareBy<String> { it.lowercase() }.thenBy { it }

    /**
     * The canonical form of [raw]: surrounding `#` and whitespace removed, inner whitespace
     * collapsed to one space, at most [MAX_LENGTH] characters. Null when nothing is left.
     */
    fun normalize(raw: String): String? {
        val name = raw.trim().trimStart('#').replace(WHITESPACE, " ").trim()
        if (name.isEmpty()) return null
        return name.take(MAX_LENGTH).trim()
    }

    /**
     * Normalizes [tags], drops duplicates that differ only in case (the first spelling wins,
     * or the spelling already in [known]), and sorts them with [ORDER].
     */
    fun normalizeAll(tags: Iterable<String>, known: Iterable<String> = emptyList()): List<String> {
        val canonical = known.associateBy { it.lowercase() }
        val seen = LinkedHashMap<String, String>()
        for (raw in tags) {
            val name = normalize(raw) ?: continue
            val key = name.lowercase()
            if (key !in seen) seen[key] = canonical[key] ?: name
        }
        return seen.values.sortedWith(ORDER)
    }

    /** Splits typed input on commas (ASCII and full-width) and newlines. */
    fun split(input: String): List<String> = input.split(',', '，', '、', '\n').mapNotNull(::normalize)

    /**
     * Existing tags to offer while typing [input]: not yet [selected], those starting with the
     * input first, then those containing it, each group in [known] order (most used first).
     * With empty input, the most used ones.
     */
    fun suggest(input: String, known: List<String>, selected: Collection<String>, limit: Int = 8): List<String> {
        val taken = selected.mapTo(HashSet()) { it.lowercase() }
        val candidates = known.filter { it.lowercase() !in taken }
        val needle = normalize(input)?.lowercase() ?: return candidates.take(limit)
        val (prefix, rest) = candidates.partition { it.lowercase().startsWith(needle) }
        return (prefix + rest.filter { it.lowercase().contains(needle) }).take(limit)
    }

    private val WHITESPACE = Regex("\\s+")
}

/** A tag and how many annotations carry it. */
data class TagUsage(val name: String, val count: Int)

/**
 * Which annotations to show. Dimensions combine with AND; the values inside one dimension
 * combine with OR (any of the selected books / colors / tags). Empty sets mean "any".
 */
data class AnnotationFilter(
    /** Case-insensitive text matched against the marked text, note, book title and tags. */
    val query: String = "",
    val bookIds: Set<Long> = emptySet(),
    /** RRGGBB, compared case-insensitively. */
    val colors: Set<String> = emptySet(),
    /** Tag names, compared case-insensitively. */
    val tags: Set<String> = emptySet(),
    val notesOnly: Boolean = false,
    val includeBookmarks: Boolean = false,
) {
    /** True when anything besides bookmarks is restricted. */
    val isActive: Boolean
        get() = query.isNotBlank() || bookIds.isNotEmpty() || colors.isNotEmpty() || tags.isNotEmpty() || notesOnly

    private val needle = query.trim().lowercase()
    private val colorKeys = colors.mapTo(HashSet()) { it.uppercase() }
    private val tagKeys = tags.mapTo(HashSet()) { it.lowercase() }

    /** [bookTitle] is needed only for text queries. */
    fun matches(annotation: Annotation, bookTitle: String? = null): Boolean {
        if (!includeBookmarks && annotation.type == AnnotationType.BOOKMARK) return false
        if (bookIds.isNotEmpty() && annotation.bookId !in bookIds) return false
        if (colorKeys.isNotEmpty() && annotation.color.uppercase() !in colorKeys) return false
        if (tagKeys.isNotEmpty() && annotation.tags.none { it.lowercase() in tagKeys }) return false
        if (notesOnly && !annotation.hasNote) return false
        if (needle.isNotEmpty()) {
            // Case-insensitive without lowercasing a copy of every field on every call.
            val hit = annotation.text.contains(needle, ignoreCase = true) ||
                annotation.note.orEmpty().contains(needle, ignoreCase = true) ||
                bookTitle.orEmpty().contains(needle, ignoreCase = true) ||
                annotation.tags.any { it.contains(needle, ignoreCase = true) }
            if (!hit) return false
        }
        return true
    }
}
