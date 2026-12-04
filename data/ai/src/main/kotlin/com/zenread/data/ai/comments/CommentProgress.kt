package com.zenread.data.ai.comments

import androidx.work.Data
import androidx.work.WorkInfo
import androidx.work.workDataOf
import com.zenread.data.ai.chat.ChatException

/** What a generation run is doing right now. */
enum class GenerationStep {
    /** Reading the chapters' text from the book file. */
    READING,

    /** Summarising the chapters before the first one wanted (cold start, §4.1). */
    CATCHING_UP,

    /** Call ①: finding the chapter's hot spots and summary. */
    ANALYSING,

    /** Call ②: writing the comments. */
    WRITING,
}

/**
 * Progress of a run: chapter [chapter] of [chapters] in this run is spine section [section];
 * [window] of [windows] when a long chapter is split (§4.4).
 */
data class GenerationProgress(
    val section: Int,
    val title: String,
    val chapter: Int,
    val chapters: Int,
    val step: GenerationStep,
    val window: Int = 1,
    val windows: Int = 1,
) {
    internal fun toData(): Data = workDataOf(
        P_SECTION to section,
        P_TITLE to title,
        P_CHAPTER to chapter,
        P_CHAPTERS to chapters,
        P_STEP to step.name,
        P_WINDOW to window,
        P_WINDOWS to windows,
    )

    internal companion object {
        private const val P_SECTION = "p.section"
        private const val P_TITLE = "p.title"
        private const val P_CHAPTER = "p.chapter"
        private const val P_CHAPTERS = "p.chapters"
        private const val P_STEP = "p.step"
        private const val P_WINDOW = "p.window"
        private const val P_WINDOWS = "p.windows"

        fun of(data: Data): GenerationProgress? {
            val step = data.getString(P_STEP)?.let { runCatching { GenerationStep.valueOf(it) }.getOrNull() } ?: return null
            return GenerationProgress(
                section = data.getInt(P_SECTION, 0),
                title = data.getString(P_TITLE).orEmpty(),
                chapter = data.getInt(P_CHAPTER, 1),
                chapters = data.getInt(P_CHAPTERS, 1),
                step = step,
                window = data.getInt(P_WINDOW, 1),
                windows = data.getInt(P_WINDOWS, 1),
            )
        }
    }
}

/** Why the last run of a book stopped early. */
enum class FailureReason {
    NOT_CONFIGURED,
    AUTH,
    RATE_LIMIT,
    NETWORK,
    SERVER,

    /** The provider refused the request or its reply could not be understood. */
    BAD_REPLY,

    /** The book file could not be read. */
    BOOK,
    OTHER,
    ;

    internal companion object {
        fun of(kind: ChatException.Kind): FailureReason = when (kind) {
            ChatException.Kind.NOT_CONFIGURED -> NOT_CONFIGURED
            ChatException.Kind.AUTH -> AUTH
            ChatException.Kind.RATE_LIMIT -> RATE_LIMIT
            ChatException.Kind.NETWORK -> NETWORK
            ChatException.Kind.SERVER -> SERVER
            ChatException.Kind.BAD_REQUEST, ChatException.Kind.PROTOCOL, ChatException.Kind.UNSUPPORTED -> BAD_REPLY
        }
    }
}

/** The generation job of one book, as WorkManager sees it. */
sealed interface CommentJob {
    /** Running; [progress] is null until the run reports its first step. [queued]: chapters waiting behind it. */
    data class Running(val progress: GenerationProgress?, val queued: List<Int> = emptyList()) : CommentJob

    /** Waiting to run (behind another book, for the network, or to retry after an error). */
    data class Queued(val sections: List<Int>, val retrying: Boolean) : CommentJob

    /** The last run stopped on an error. [message] is the provider's or the reader's. */
    data class Failed(val reason: FailureReason, val message: String, val at: Long) : CommentJob

    /** The last run stopped because today's comment limit was reached. */
    data class BudgetSpent(val at: Long) : CommentJob
}

/** Generation progress of one book that has comments on (Settings › AI › 书友圈 › progress). */
data class BookCommentProgress(
    val bookId: Long,
    val fileHash: String,
    val job: CommentJob?,
    /** Chapters generated so far (any status), by section. */
    val chapters: List<ChapterStateEntity>,
    val updatedAt: Long,
) {
    val comments: Int get() = chapters.sumOf { it.comments }
    val tokens: Long get() = chapters.sumOf { it.inputTokens + it.outputTokens }
    val done: Int get() = chapters.count { it.status in CommentGenerator.FINISHED }
}

/** Work tags and output keys of [CommentWorker], and reading them back. */
internal object CommentWork {
    const val TAG = "ai-comments"
    private const val BOOK_PREFIX = "ai-comments-book:"
    private const val SECTIONS_PREFIX = "ai-comments-sections:"
    private const val OUT_AT = "out.at"
    private const val OUT_BUDGET = "out.budget"
    private const val OUT_REASON = "out.reason"
    private const val OUT_MESSAGE = "out.message"

    fun bookTag(fileHash: String) = BOOK_PREFIX + fileHash

    fun sectionsTag(sections: List<Int>) = SECTIONS_PREFIX + sections.joinToString(",")

    fun succeeded(budgetSpent: Boolean, at: Long = System.currentTimeMillis()): Data =
        workDataOf(OUT_AT to at, OUT_BUDGET to budgetSpent)

    fun failed(reason: FailureReason, message: String, at: Long = System.currentTimeMillis()): Data =
        workDataOf(OUT_AT to at, OUT_REASON to reason.name, OUT_MESSAGE to message.take(MAX_MESSAGE))

    private const val MAX_MESSAGE = 300

    /** The file hash of each book that has work, mapped to its [CommentJob] (null when idle). */
    fun jobs(infos: List<WorkInfo>): Map<String, CommentJob?> = infos
        .mapNotNull { info -> info.tags.firstOrNull { it.startsWith(BOOK_PREFIX) }?.removePrefix(BOOK_PREFIX)?.let { it to info } }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, list) -> jobOf(list) }

    fun jobOf(infos: List<WorkInfo>): CommentJob? {
        val waiting = infos.filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
        val sections = waiting.flatMap { info ->
            info.tags.firstOrNull { it.startsWith(SECTIONS_PREFIX) }?.removePrefix(SECTIONS_PREFIX)
                ?.split(',')?.mapNotNull { it.toIntOrNull() }.orEmpty()
        }.distinct().sorted()
        infos.firstOrNull { it.state == WorkInfo.State.RUNNING }?.let { return CommentJob.Running(GenerationProgress.of(it.progress), sections) }
        if (waiting.isNotEmpty()) return CommentJob.Queued(sections, retrying = waiting.any { it.runAttemptCount > 0 })
        val last = infos
            .filter { it.state == WorkInfo.State.SUCCEEDED || it.state == WorkInfo.State.FAILED }
            .maxByOrNull { it.outputData.getLong(OUT_AT, 0) } ?: return null
        val at = last.outputData.getLong(OUT_AT, 0)
        return when {
            last.state == WorkInfo.State.FAILED -> CommentJob.Failed(
                reason = last.outputData.getString(OUT_REASON)?.let { runCatching { FailureReason.valueOf(it) }.getOrNull() }
                    ?: FailureReason.OTHER,
                message = last.outputData.getString(OUT_MESSAGE).orEmpty(),
                at = at,
            )
            last.outputData.getBoolean(OUT_BUDGET, false) -> CommentJob.BudgetSpent(at)
            else -> null
        }
    }
}
