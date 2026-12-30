package com.zenread.data.library.txt

import com.zenread.core.model.ChapterRule
import java.io.OutputStream

/** One line of the new contents, with the length of its text. */
data class PlannedChapter(
    /** Null for the text before the first chapter, which is not in the contents. */
    val title: String?,
    /** 1, or 2 for a chapter inside a volume. */
    val level: Int,
    val chars: Long,
)

/** What a rule makes of a book. */
class ChapterPlan internal constructor(
    val rule: ChapterRule,
    val chapters: List<PlannedChapter>,
    internal val layout: TxtLayout,
    /** The book is split exactly like this now. */
    val isCurrent: Boolean,
) {
    /** Entries in the contents. */
    val count get() = chapters.count { it.title != null }
}

/** Lengths of the lines of a text and how its EPUB is split now; enough to plan without the text. */
internal class TxtOutline(
    private val title: String,
    private val lengths: IntArray,
    val layout: TxtLayout,
) {
    /** The plan of [rule] for the [headings] it found; none: null, except for the rules that then cut by length. */
    fun plan(rule: ChapterRule, headings: List<Heading>): ChapterPlan? {
        if (headings.isEmpty() && rule != ChapterRule.Automatic && rule != ChapterRule.BySize) return null
        val cutter = DocumentCutter(headings, lengths.sumOf { it.toLong() })
        val documents = ArrayList<TxtLayout.Document>()
        val chapters = ArrayList<PlannedChapter>()
        var start: DocStart? = null
        var documentStart = 0
        var name: String? = null
        var level = 1
        var chars = 0L
        fun endChapter() {
            if (chars > 0 || name != null) chapters += PlannedChapter(name, level, chars)
            chars = 0
        }
        lengths.forEachIndexed { index, length ->
            val cut = cutter.cut(index, length)
            if (cut != null) {
                start?.let { documents += TxtLayout.Document(it, index - documentStart) }
                start = cut
                documentStart = index
                if (cut == DocStart.PART) {
                    endChapter()
                    name = if (cutter.single) title else (documents.size + 1).toString()
                } else if (cut != DocStart.PLAIN) {
                    endChapter()
                    name = cutter.heading.title
                    level = cutter.heading.level
                }
            }
            if (cut != DocStart.VOLUME && cut != DocStart.CHAPTER) chars += length
        }
        endChapter()
        documents += TxtLayout.Document(start!!, lengths.size - documentStart)
        val planned = TxtLayout(documents)
        return ChapterPlan(rule, chapters, planned, planned == layout)
    }
}

/** Splits the text of an EPUB made from a TXT anew. Pure file work; `BookRechapter` moves the book. */
internal object TxtRechapter {
    /**
     * Reads the text once and tries every rule in [rules] on it. A rule that finds nothing has no
     * plan. Custom rules can be slow: run them through [CustomRuleScan].
     */
    fun scan(epub: TxtEpub, rules: List<ChapterRule>, onLine: () -> Unit = {}): Pair<TxtOutline, Map<ChapterRule, ChapterPlan>> {
        val collectors = rules.associateWith { rule -> TxtRules.matcher(rule)?.let(::CandidateCollector) }
        var lengths = IntArray(4096)
        var count = 0
        val layout = epub.forEachLine { index, text, continued ->
            if (count == lengths.size) lengths = lengths.copyOf(count * 2)
            lengths[count++] = text.length
            collectors.values.forEach { it?.add(index, text, continued) }
            onLine()
        }
        val outline = TxtOutline(epub.title, lengths.copyOf(count), layout)
        val plans = LinkedHashMap<ChapterRule, ChapterPlan>()
        collectors.forEach { (rule, collector) ->
            // Someone who picks a rule wants what it finds, short chapters too.
            val headings = collector?.plan(checkAverage = rule == ChapterRule.Automatic).orEmpty()
            outline.plan(rule, headings)?.let { plans[rule] = it }
        }
        return outline to plans
    }

    /**
     * Writes the text of [epub] split as [layout] says. The bytes depend only on the text and the
     * layout, on every device; split the way 自动 does it, they are those of the import.
     */
    fun write(epub: TxtEpub, layout: TxtLayout, out: OutputStream) {
        val continuedLines = ArrayList<Int>()
        val automatic = CandidateCollector(HeadingMatcher::match)
        val lengths = ArrayList<Int>()
        val current = epub.forEachLine { index, text, continued ->
            if (continued) continuedLines += index
            lengths += text.length
            automatic.add(index, text, continued)
        }
        require(current.lineCount == layout.lineCount) { "Layout of another text" }
        val importLayout = TxtOutline(epub.title, lengths.toIntArray(), current)
            .plan(ChapterRule.Automatic, automatic.plan())!!.layout

        val book = TxtEpubWriter(out, epub.title, epub.language)
        var document = 0
        var inVolume = false
        epub.forEachLine { index, text, _ ->
            val start = if (document < layout.documents.size && index == layout.firstLine(document)) {
                layout.documents[document++].start
            } else {
                null
            }
            when (start) {
                DocStart.VOLUME -> {
                    inVolume = true
                    book.heading(text, HeadingKind.VOLUME, 1)
                }
                DocStart.CHAPTER -> book.heading(text, HeadingKind.CHAPTER, if (inVolume) 2 else 1)
                DocStart.PART -> book.part(only = layout.documents.size == 1)
                DocStart.PLAIN -> book.plain()
                null -> Unit
            }
            if (start != DocStart.VOLUME && start != DocStart.CHAPTER) book.paragraph(text)
        }
        val note = if (layout == importLayout) null else TxtEpub.note(layout, continuedLines)
        book.finish(epub.identifier, epub.author, note)
    }

    /** The heading each file of [layout] belongs to, for the chapter name kept with a highlight. */
    fun chapterTitles(epub: TxtEpub, layout: TxtLayout): List<String> {
        val titles = ArrayList<String>(layout.documents.size)
        epub.forEachLine { index, text, _ ->
            val document = titles.size
            if (document == layout.documents.size || index != layout.firstLine(document)) return@forEachLine
            titles += when (layout.documents[document].start) {
                DocStart.VOLUME, DocStart.CHAPTER -> TxtText.collapseSpaces(text)
                DocStart.PART -> if (layout.documents.size == 1) epub.title else (document + 1).toString()
                DocStart.PLAIN -> titles.lastOrNull().orEmpty()
            }
        }
        return titles
    }
}
