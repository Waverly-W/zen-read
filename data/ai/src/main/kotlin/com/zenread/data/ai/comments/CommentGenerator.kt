package com.zenread.data.ai.comments

import com.zenread.core.model.BookFormat
import com.zenread.data.ai.ChatClient
import com.zenread.data.ai.chat.ChatEvent
import com.zenread.data.ai.chat.ChatException
import com.zenread.data.ai.chat.ChatMessage
import com.zenread.data.ai.chat.ChatOptions
import com.zenread.data.ai.chat.ModelRef
import com.zenread.data.ai.lookup.TextSampler
import com.zenread.data.ai.rag.BookTextExtractor
import com.zenread.data.ai.rag.ExtractedSection
import com.zenread.data.ai.settings.AiSettingsRepository
import java.io.File
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The book a generation run is for. */
data class CommentTarget(
    val bookId: Long,
    val fileHash: String,
    val filePath: String,
    val format: BookFormat,
    val title: String,
    val author: String,
)

/**
 * Generates comments for chapters (docs/ai-comments.md §2): per chapter, call ① (hotspots,
 * summary, card delta), local planning, call ② (comments), polishing, storage and accounting.
 * One run at a time per process; chapters already generated are skipped.
 */
@Singleton
class CommentGenerator @Inject constructor(
    private val db: CommentsDatabase,
    private val chat: ChatClient,
    private val settings: AiSettingsRepository,
    private val extractor: BookTextExtractor,
    private val personas: PersonaRepository,
) {
    private val dao get() = db.dao()
    private val lock = Mutex()

    /** Result of one run, for logging and the worker's output. */
    data class Outcome(val generated: Int, val comments: Int, val stoppedByBudget: Boolean)

    /**
     * Generates [sections] (spine indexes) of [target] that are not done yet, in order; those in
     * [force] are written again even if done (the reader asked to regenerate them, §9.3).
     * [expectedChapters] feeds pacing (§9.2); null uses the default. [onProgress] hears each step.
     */
    suspend fun generate(
        target: CommentTarget,
        sections: List<Int>,
        expectedChapters: Double?,
        force: Set<Int> = emptySet(),
        onProgress: suspend (GenerationProgress) -> Unit = {},
    ): Outcome = lock.withLock {
        val ai = settings.current()
        val options = ai.comments.sanitized()
        val model = ai.resolvedCommentModel ?: throw ChatException(ChatException.Kind.NOT_CONFIGURED, "No AI model")
        val book = dao.book(target.fileHash)?.takeIf { it.enabled } ?: return Outcome(0, 0, false)
        val pending = sections.distinct().sorted().filter { section ->
            section in force || dao.chapter(target.fileHash, section)?.status !in FINISHED
        }
        if (pending.isEmpty()) return Outcome(0, 0, false)

        val memory = dao.memory(target.fileHash)
        val summarised = dao.chapters(target.fileHash).filter { it.summary.isNotBlank() }.maxOfOrNull { it.section }
        val first = pending.first()
        // Cold start (§4.1): nothing summarised close before the first chapter wanted.
        val coldStart = first > 0 && (summarised == null || first - summarised > COLD_GAP) &&
            (memory == null || memory.farUntil < first - COLD_GAP)
        val wanted = if (coldStart) (0..pending.last()).toList() else pending
        onProgress(GenerationProgress(first, "", 1, pending.size, GenerationStep.READING))
        val extracted = mutableMapOf<Int, ExtractedSection>()
        var sectionCount = 0
        extractor.extract(
            file = File(target.filePath),
            format = target.format,
            onProgress = { _, _ -> },
            onSection = { extracted[it.index] = it },
            sections = wanted,
            onMeta = { sectionCount = it },
        )
        if (coldStart) onProgress(GenerationProgress(first, extracted[first]?.title.orEmpty(), 1, pending.size, GenerationStep.CATCHING_UP))
        if (coldStart) coldStart(target, extracted.filterKeys { it < first }.toSortedMap().values.toList(), model, english(extracted.values))

        var generated = 0
        var comments = 0
        for ((index, section) in pending.withIndex()) {
            val content = extracted[section]
            val report: suspend (GenerationStep, Int, Int) -> Unit = { step, window, windows ->
                onProgress(GenerationProgress(section, content?.title.orEmpty(), index + 1, pending.size, step, window, windows))
            }
            val result = generateChapter(target, book, content, section, sectionCount, model, options, expectedChapters, section in force, report)
            if (result == null) return Outcome(generated, comments, stoppedByBudget = true)
            generated++
            comments += result
        }
        Outcome(generated, comments, false)
    }

    /** Returns comments written, or null when today's budget is spent. */
    private suspend fun generateChapter(
        target: CommentTarget,
        book: BookCommentsEntity,
        content: ExtractedSection?,
        section: Int,
        sectionCount: Int,
        model: ModelRef,
        options: CommentOptions,
        expectedChapters: Double?,
        /** Written again on request: reserve mode would swap a full chapter for a few comments, so it waits instead. */
        again: Boolean,
        report: suspend (step: GenerationStep, window: Int, windows: Int) -> Unit,
    ): Int? {
        val now = System.currentTimeMillis()
        val paragraphs = bodyOf(content?.blocks.orEmpty().map { Paragraph(it.text, it.cfi) }, content?.title.orEmpty())
        val chars = paragraphs.sumOf { it.text.length }
        if (chars < MIN_CHAPTER_CHARS) {
            // Text that could not be read this time does not wipe out a chapter written before.
            if (again && dao.chapter(target.fileHash, section)?.status in FINISHED) return 0
            dao.upsertChapter(ChapterStateEntity(target.fileHash, section, ChapterStateEntity.SKIPPED, content?.title.orEmpty(), chars = chars, updatedAt = now))
            return 0
        }
        val english = !SentenceSplitter.isCjk(paragraphs.take(20).joinToString("") { it.text })
        val sentences = SentenceSplitter.split(paragraphs)
        val day = LocalDate.now().toEpochDay()
        val ledger = dao.ledger(day)
        val plan = BudgetPacer.plan(
            dailyLimit = options.dailyLimit,
            usedToday = ledger?.comments ?: 0,
            tokensToday = BudgetPacer.weightedTokens(ledger?.inputTokens ?: 0, ledger?.cachedTokens ?: 0, ledger?.outputTokens ?: 0),
            expectedChapters = expectedChapters,
        )
        if (plan == BudgetPacer.Plan.Stop) return null
        if (again && plan == BudgetPacer.Plan.Fallback) return null

        val cast = castFor(target.fileHash, english)
        val memory = dao.memory(target.fileHash)
        var card = StoryCard.decode(memory?.card)
        val earlier = dao.chapters(target.fileHash).filter { it.section < section && it.summary.isNotBlank() }
        val near = earlier.takeLast(NEAR_CHAPTERS).map { "${it.title.ifBlank { "#${it.section + 1}" }}：${it.summary}" }
        val chapterNumber = section + 1
        val version = (dao.chapter(target.fileHash, section)?.version ?: -1) + 1
        val random = Random(CommentAllocator.seed(target.fileHash, section, version))
        val density = book.density?.let { runCatching { Density.valueOf(it) }.getOrNull() } ?: options.density
        val params = CommentAllocator.Params(gamma = density.gamma, perSentenceMax = options.sentenceMax)
        val chatOptions = ChatOptions(model = model)
        val usage = UsageTotal()
        val stored = mutableListOf<CommentEntity>()
        val summaries = mutableListOf<String>()
        val heats = mutableListOf<Double>()

        val windows = windows(sentences)
        // What the circle said lately in this book, newest first, so nobody says it the same way again (§6.4).
        val history = dao.generatedComments(target.fileHash, maxOf(0, section - HISTORY_CHAPTERS), section - 1)
            .sortedWith(compareByDescending<CommentEntity> { it.section }.thenByDescending { it.paragraph }.thenByDescending { it.start })
        val bookMedian = dao.chapters(target.fileHash).filter { it.topMean > 0 && it.section != section }
            .map { it.topMean }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
        for ((windowIndex, window) in windows.withIndex()) {
            val windowChars = window.sumOf { it.text.length }
            val prompt = ChapterPrompt(
                title = target.title,
                author = target.author,
                chapterTitle = content?.title.orEmpty(),
                card = card,
                farSummary = memory?.farSummary.orEmpty(),
                nearSummaries = near + summaries.map { "（本章前文）$it" },
                sentences = window,
                english = english,
            )
            val chapterPlan: ChapterPlanner.Plan = when (plan) {
                is BudgetPacer.Plan.Full -> {
                    report(GenerationStep.ANALYSING, windowIndex + 1, windows.size)
                    val reply = ask(CommentPrompts.hotspots(prompt), chatOptions.copy(temperature = 0.3, maxTokens = 1_500), usage)
                        ?.let { CommentPrompts.parseHotspots(it, window.size) }
                    if (reply != null) {
                        card = StoryCardMerger.merge(card, reply.delta, section)
                        if (reply.summary.isNotBlank()) summaries += reply.summary
                    }
                    val localTop = CommentAllocator.topMean(
                        CommentAllocator.mergeHeat(LocalHeat.score(window, paragraphs.size), reply?.hot.orEmpty().mapValues { it.value.first }, params),
                    )
                    heats += localTop
                    val heat = CommentAllocator.chapterHeat(localTop, bookMedian, reply?.chapterHeat)
                    val popularity = if (options.popularityCurve) CommentAllocator.popularity(chapterNumber) else 1.0
                    val chapterBudget = CommentAllocator.chapterBudget(density.base, heat, popularity, chars, options.chapterMax)
                    val budget = (minOf(chapterBudget, plan.cap) * windowChars.toDouble() / chars).toInt()
                    ChapterPlanner.plan(
                        sentences = window,
                        paragraphCount = paragraphs.size,
                        hot = reply?.hot.orEmpty(),
                        newNames = StoryCardMerger.newNames(card, section),
                        highlightedParagraphs = emptySet(),
                        genre = card.genre,
                        budget = budget,
                        cast = cast,
                        random = random,
                        params = params,
                    )
                }
                BudgetPacer.Plan.Fallback -> {
                    if (window !== windows.last()) continue
                    ChapterPlanner.fallback(window, paragraphs.size, BudgetPacer.FALLBACK_COMMENTS, cast, random)
                }
                BudgetPacer.Plan.Stop -> error("unreachable")
            }
            if (chapterPlan.slots.isEmpty()) continue
            report(GenerationStep.WRITING, windowIndex + 1, windows.size)
            val recent = (stored.asReversed() + history).groupBy({ it.authorId }, { it.text })
                .mapValues { it.value.take(SlotStyler.HISTORY) }
            val slots = SlotStyler.style(chapterPlan.slots, recent, random)
            val written = ask(
                CommentPrompts.comments(prompt, slots, recent),
                chatOptions.copy(temperature = 1.0, maxTokens = 300 + chapterPlan.slots.size * 90),
                usage,
            )?.let(CommentPrompts::parseComments).orEmpty()
            val drafts = slots.mapNotNull { slot -> written[slot.index]?.let { DraftComment(slot, it) } }
            val polished = CommentPolisher.polish(drafts, chapterPlan.heat, random, chapterPlan.spoilers, english, recent)
            stored += polished.map { comment ->
                val s = comment.slot.sentence
                val paragraph = paragraphs[s.paragraph]
                CommentEntity(
                    id = UUID.randomUUID().toString(),
                    fileHash = target.fileHash,
                    section = section,
                    paragraph = s.paragraph,
                    paragraphCfi = paragraph.cfi.orEmpty(),
                    start = s.start,
                    end = s.end,
                    sentence = s.text,
                    sentenceHash = hash(s.text),
                    authorId = comment.slot.persona.id,
                    nick = comment.slot.persona.nick,
                    level = comment.slot.persona.level,
                    avatarSeed = comment.slot.persona.avatarSeed,
                    text = comment.text,
                    type = comment.slot.type.key,
                    likes = comment.likes,
                    filler = comment.slot.filler,
                    fraction = fraction(section, sectionCount, s.paragraph, paragraphs.size),
                    version = version,
                    createdAt = now,
                )
            }
        }

        dao.deleteGenerated(target.fileHash, section)
        dao.insertComments(stored.filter { it.paragraphCfi.isNotEmpty() })
        dao.charge(day, stored.size, usage.input, usage.cached, usage.output)
        dao.upsertMemory(
            BookMemoryEntity(
                fileHash = target.fileHash,
                card = card.encode(),
                farSummary = memory?.farSummary.orEmpty(),
                farUntil = memory?.farUntil ?: -1,
                coarse = memory?.coarse ?: false,
                updatedAt = now,
            ),
        )
        dao.upsertChapter(
            ChapterStateEntity(
                fileHash = target.fileHash,
                section = section,
                status = if (plan == BudgetPacer.Plan.Fallback) ChapterStateEntity.FALLBACK else ChapterStateEntity.DONE,
                title = content?.title.orEmpty(),
                summary = summaries.joinToString(" ").take(CommentPrompts.MAX_SUMMARY),
                chars = chars,
                topMean = heats.maxOrNull() ?: 0.0,
                version = version,
                model = model.model,
                comments = stored.size,
                inputTokens = usage.input,
                cachedTokens = usage.cached,
                outputTokens = usage.output,
                updatedAt = now,
            ),
        )
        compressIfDue(target.fileHash, section, model, english)
        return stored.size
    }

    /** Folds summaries older than the near window into the far summary every [COMPRESS_EVERY] chapters. */
    private suspend fun compressIfDue(fileHash: String, section: Int, model: ModelRef, english: Boolean) {
        val memory = dao.memory(fileHash) ?: return
        val chapters = dao.chapters(fileHash).filter { it.summary.isNotBlank() && it.section > memory.farUntil && it.section < section - NEAR_CHAPTERS + 1 }
        if (chapters.size < COMPRESS_EVERY) return
        val usage = UsageTotal()
        val merged = ask(
            CommentPrompts.compress(memory.farSummary, chapters.map { "${it.title}：${it.summary}" }, english),
            ChatOptions(model = model, temperature = 0.3, maxTokens = 900),
            usage,
        )?.trim()?.takeIf { it.isNotEmpty() } ?: return
        dao.charge(LocalDate.now().toEpochDay(), 0, usage.input, usage.cached, usage.output)
        dao.upsertMemory(memory.copy(farSummary = merged, farUntil = chapters.maxOf { it.section }, coarse = false, updatedAt = System.currentTimeMillis(), remote = false))
    }

    private suspend fun coldStart(target: CommentTarget, before: List<ExtractedSection>, model: ModelRef, english: Boolean) {
        val texts = before.map { s -> s.blocks.joinToString("\n") { it.text } }
        if (texts.sumOf { it.length } < MIN_CHAPTER_CHARS) return
        val usage = UsageTotal()
        val reply = ask(
            CommentPrompts.coldStart(target.title, TextSampler.sample(texts, COLD_SAMPLE), english),
            ChatOptions(model = model, temperature = 0.3, maxTokens = 1_500),
            usage,
        )?.let(CommentPrompts::parseColdStart) ?: return
        dao.charge(LocalDate.now().toEpochDay(), 0, usage.input, usage.cached, usage.output)
        val old = dao.memory(target.fileHash)
        val card = StoryCardMerger.merge(StoryCard.decode(old?.card), reply.second, before.lastOrNull()?.index ?: 0)
        dao.upsertMemory(
            BookMemoryEntity(
                fileHash = target.fileHash,
                card = card.encode(),
                farSummary = reply.first,
                farUntil = before.lastOrNull()?.index ?: -1,
                coarse = true,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    /** The book's circle, drawn on first use (§6.2), with the reader's persona changes (§6.5). */
    private suspend fun castFor(fileHash: String, english: Boolean): List<CastMember> {
        val language = if (english) PersonaCatalog.EN else PersonaCatalog.ZH
        val seed = CommentAllocator.seed(fileHash, -1, dao.book(fileHash)?.castVersion ?: 0)
        val resolved = CastBuilder.resolve(dao.cast(fileHash), personas.all(), language, Random(seed))
        if (resolved.added.isNotEmpty()) dao.upsertCast(resolved.added.map { CastEntity(fileHash, it.persona.id, it.regular) })
        return resolved.cast
    }

    private class UsageTotal {
        var input = 0L
        var cached = 0L
        var output = 0L
    }

    /** Streams one call; null when the reply is empty. Retries once on an empty reply. */
    private suspend fun ask(messages: List<ChatMessage>, options: ChatOptions, usage: UsageTotal): String? {
        repeat(2) {
            val text = StringBuilder()
            chat.stream(messages, options).collect { event ->
                when (event) {
                    is ChatEvent.Delta -> text.append(event.text)
                    is ChatEvent.Done -> event.usage?.let { u ->
                        usage.input += (u.totalInputTokens ?: u.inputTokens ?: 0).toLong()
                        usage.cached += (u.cachedInputTokens ?: 0).toLong()
                        usage.output += (u.outputTokens ?: 0).toLong()
                    }
                    else -> Unit
                }
            }
            if (text.contains('{')) return text.toString()
        }
        return null
    }

    private fun english(sections: Collection<ExtractedSection>): Boolean =
        !SentenceSplitter.isCjk(sections.take(3).joinToString("") { s -> s.blocks.take(20).joinToString("") { it.text } })

    internal companion object {
        val FINISHED = setOf(ChapterStateEntity.DONE, ChapterStateEntity.FALLBACK, ChapterStateEntity.SKIPPED)
        const val MIN_CHAPTER_CHARS = 200
        const val WINDOW_CHARS = 6_000
        const val LONG_CHAPTER = 8_000
        const val NEAR_CHAPTERS = 3

        /** Chapters back to look for what the circle said lately (§6.4). */
        const val HISTORY_CHAPTERS = 8
        const val COMPRESS_EVERY = 10
        const val COLD_GAP = 10
        const val COLD_SAMPLE = 30_000

        private val HEADING = Regex(
            "^(第[0-9０-９零〇一二三四五六七八九十百千万两]+[章节回卷集部篇幕话]|(chapter|part|book)\\s*[0-9ivxlc]+\\b|序章|序言|楔子|引子|尾声|后记|番外)",
            RegexOption.IGNORE_CASE,
        )
        private const val HEADING_LOOKAHEAD = 3
        private const val HEADING_MAX = 40

        /**
         * Drops the chapter's own heading lines (the `<h2>第一章 …</h2>` the book repeats at the top of
         * the section): a reader does not comment on a title, and its bubble would sit on a big
         * heading. A heading is one of the first few paragraphs, short, without sentence-ending
         * punctuation, and either the section's title or shaped like one (第…章, Chapter 3, 楔子).
         */
        fun bodyOf(paragraphs: List<Paragraph>, title: String): List<Paragraph> {
            val key = normalize(title)
            var leading = 0
            while (leading < paragraphs.size && leading < HEADING_LOOKAHEAD) {
                val text = paragraphs[leading].text.trim()
                if (text.isEmpty()) { leading++; continue }
                val norm = normalize(text)
                val short = text.length <= HEADING_MAX && text.last() !in "。！？!?….」”"
                val isTitle = key.isNotEmpty() && (norm == key || (short && (key.contains(norm) || norm.contains(key))))
                if (short && (isTitle || HEADING.containsMatchIn(text))) leading++ else break
            }
            return if (leading == 0) paragraphs else paragraphs.drop(leading)
        }

        private fun normalize(text: String) = text.filterNot { it.isWhitespace() || it in "·・:：-—_.、" }.lowercase()

        /** Long chapters are cut at paragraph ends into windows of about [WINDOW_CHARS] (§4.4), renumbered from 0. */
        fun windows(sentences: List<Sentence>): List<List<Sentence>> {
            if (sentences.sumOf { it.text.length } <= LONG_CHAPTER) return listOf(sentences)
            val out = mutableListOf<List<Sentence>>()
            var current = mutableListOf<Sentence>()
            var size = 0
            for ((i, s) in sentences.withIndex()) {
                current += s
                size += s.text.length
                val paragraphEnds = sentences.getOrNull(i + 1)?.paragraph != s.paragraph
                if (size >= WINDOW_CHARS && paragraphEnds) {
                    out += current
                    current = mutableListOf()
                    size = 0
                }
            }
            if (current.isNotEmpty()) {
                // A short tail joins the previous window.
                if (out.isNotEmpty() && size < WINDOW_CHARS / 3) out[out.lastIndex] = out.last() + current else out += current
            }
            return out.map { window -> window.mapIndexed { i, s -> s.copy(sid = i) } }
        }

        fun fraction(section: Int, sectionCount: Int, paragraph: Int, paragraphCount: Int): Float {
            if (sectionCount <= 0) return 0f
            val within = if (paragraphCount <= 0) 0.0 else paragraph.toDouble() / paragraphCount
            return ((section + within) / sectionCount).toFloat().coerceIn(0f, 1f)
        }

        /** FNV-1a 64-bit of the sentence text (§3.2). */
        fun hash(text: String): Long {
            var h = -0x340d631b7bdddcdbL
            for (c in text) {
                h = h xor c.code.toLong()
                h *= 0x100000001b3L
            }
            return h
        }
    }
}
