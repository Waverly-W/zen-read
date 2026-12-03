package com.zenread.data.ai.highlights

/** Pure pieces of the highlight index and retrieval, kept apart for unit tests. */

/** Rows to write and ids to drop so the index matches the current documents. */
data class IndexDiff(val upserts: List<HighlightDoc>, val deletes: List<Long>) {
    val isEmpty: Boolean get() = upserts.isEmpty() && deletes.isEmpty()

    companion object {
        /** [existing] maps annotation id → stored signature. */
        fun of(existing: Map<Long, String>, docs: List<HighlightDoc>): IndexDiff {
            val current = docs.associateBy { it.annotationId }
            val upserts = current.values.filter { existing[it.annotationId] != it.signature }
            val deletes = existing.keys.filter { it !in current }
            return IndexDiff(upserts, deletes.sorted())
        }
    }
}

/** Tags are stored as `␟a␟b␟` so one `instr` finds a whole tag. */
object TagCodec {
    private const val SEP = '\u001F'

    fun encode(tags: Collection<String>): String =
        if (tags.isEmpty()) "" else tags.joinToString(separator = SEP.toString(), prefix = SEP.toString(), postfix = SEP.toString())

    fun decode(value: String): List<String> = value.split(SEP).filter { it.isNotEmpty() }

    fun needle(tag: String): String = "$SEP$tag$SEP"
}

/** A WHERE fragment (starting with ` AND`, or empty) and its arguments, in order. */
data class SqlClause(val sql: String, val args: List<Any>)

object HighlightSql {
    /** Conditions for [filter] on the `highlights` table aliased as [alias]. */
    fun filterClause(filter: HighlightFilter, alias: String = "h"): SqlClause {
        val sql = StringBuilder()
        val args = mutableListOf<Any>()
        filter.bookIds?.let { ids ->
            if (ids.isEmpty()) {
                sql.append(" AND 0")
            } else {
                sql.append(" AND $alias.bookId IN (").append(ids.joinToString(",") { "?" }).append(")")
                args.addAll(ids.sorted())
            }
        }
        filter.colors?.let { colors ->
            if (colors.isEmpty()) {
                sql.append(" AND 0")
            } else {
                sql.append(" AND upper($alias.color) IN (").append(colors.joinToString(",") { "?" }).append(")")
                args.addAll(colors.map { it.uppercase() }.sorted())
            }
        }
        filter.tags?.let { tags ->
            if (tags.isEmpty()) {
                sql.append(" AND 0")
            } else {
                sql.append(" AND (").append(tags.joinToString(" OR ") { "instr($alias.tags, ?) > 0" }).append(")")
                args.addAll(tags.sorted().map(TagCodec::needle))
            }
        }
        return SqlClause(sql.toString(), args)
    }
}

object HighlightQuery {
    /**
     * Words that describe the request rather than its topic ("which highlights did I make
     * about …"). Removing them keeps keyword search on the topic; it is skipped when nothing
     * would be left.
     */
    private val ZH_META = listOf(
        "我划过的", "我划过", "划过的", "划过", "划线", "高亮", "标注", "摘录", "书摘", "笔记",
        "哪些", "什么", "关于", "有关", "相关", "内容", "这几本书", "这些书", "几本书", "这本书",
        "整理成", "整理", "提纲", "大纲", "总结", "归纳", "列出", "列举", "有没有", "是否", "看法",
        "观点", "有什么不同", "有什么", "不同之处", "区别", "一下", "帮我",
    ).sortedByDescending { it.length } // longest first, so "有什么不同" wins over "什么"

    private val EN_STOP = setOf(
        "a", "an", "the", "i", "me", "my", "mine", "we", "our", "you", "your", "it", "its", "of", "on", "in",
        "to", "for", "from", "with", "about", "and", "or", "is", "are", "was", "were", "be", "do", "did",
        "does", "have", "has", "had", "what", "which", "who", "how", "why", "when", "where", "that", "this",
        "these", "those", "any", "all", "some", "into", "as", "by", "at", "please", "can", "could", "would",
        "highlight", "highlights", "highlighted", "note", "notes", "book", "books", "say", "says", "said",
        "summarize", "summarise", "summary", "outline", "list", "between", "different", "differ", "compare",
        "view", "views", "think", "thought", "thoughts", "made", "make",
    )

    private val WORD = Regex("""[A-Za-z][A-Za-z'’-]*""")
    private val PUNCT_SPACE = Regex("""[\p{P}\p{S}\s]+""")

    /** The topic part of [question] for keyword search; [question] itself if nothing is left. */
    fun keywords(question: String): String {
        var text = question
        ZH_META.forEach { text = text.replace(it, " ") }
        text = WORD.replace(text) { match -> if (match.value.lowercase() in EN_STOP) " " else match.value }
        val cleaned = text.replace(PUNCT_SPACE, " ").trim()
        return cleaned.ifEmpty { question.trim() }
    }

    /**
     * Text to retrieve with. A short follow-up ("那第二本呢？") borrows the previous question so
     * it still finds the topic being discussed.
     */
    fun retrievalQuery(question: String, previousQuestions: List<String>): String {
        val q = question.trim()
        val previous = previousQuestions.lastOrNull { it.isNotBlank() }?.trim()
        return if (previous != null && keywords(q).length < FOLLOW_UP_CHARS) "$previous\n$q" else q
    }

    private const val FOLLOW_UP_CHARS = 6
}

object HighlightSelection {
    /** Whether [hits] are few and short enough to attach all of them. */
    fun fitsWhole(hits: List<HighlightHit>, maxCount: Int, maxChars: Int): Boolean =
        hits.size <= maxCount && hits.sumOf { it.text.length + (it.note?.length ?: 0) } <= maxChars

    /**
     * Prompt order for a whole pool: books by their latest highlight, then reading position
     * inside a book (so the model sees each book's highlights together and in order).
     */
    fun bookOrder(hits: List<HighlightHit>, positions: Map<Long, Float>): List<HighlightHit> {
        val latest = hits.groupBy { it.bookId }.mapValues { (_, list) -> list.maxOf { it.createdAt } }
        return hits.sortedWith(
            compareByDescending<HighlightHit> { latest[it.bookId] ?: 0L }
                .thenBy { it.bookId }
                .thenBy { positions[it.annotationId] ?: 0f }
                .thenBy { it.annotationId },
        )
    }
}
