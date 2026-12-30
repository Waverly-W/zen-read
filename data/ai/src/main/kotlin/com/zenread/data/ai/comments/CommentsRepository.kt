package com.zenread.data.ai.comments

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.zenread.core.common.BookMove
import com.zenread.core.model.BookFormat
import com.zenread.data.ai.chat.ChatException
import com.zenread.data.ai.rag.BookExtractionException
import com.zenread.data.ai.settings.AiSettingsRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** What the reader page needs to know about one book's comments. */
data class BookCommentsState(
    val enabled: Boolean,
    /** Effective lookahead (book override or global default). */
    val lookahead: Int,
    val lookaheadOverride: Int?,
)

/**
 * Reader comments for the UI and the scheduling of their generation (docs/ai-comments.md §9, §11).
 */
@Singleton
class CommentsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: CommentsDatabase,
    private val settings: AiSettingsRepository,
    private val personas: PersonaRepository,
) {
    private val dao get() = db.dao()
    private val workManager get() = WorkManager.getInstance(context)

    fun observeBook(fileHash: String): Flow<BookCommentsEntity?> = dao.observeBook(fileHash)

    suspend fun setEnabled(bookId: Long, fileHash: String, enabled: Boolean) {
        val old = dao.book(fileHash)
        dao.upsertBook(
            (old ?: BookCommentsEntity(fileHash = fileHash, bookId = bookId, enabled = enabled, updatedAt = 0))
                .copy(bookId = bookId, enabled = enabled, updatedAt = System.currentTimeMillis()),
        )
        if (!enabled) workManager.cancelUniqueWork(workName(fileHash))
    }

    /** Null restores the global default. */
    suspend fun setLookahead(fileHash: String, lookahead: Int?) {
        val old = dao.book(fileHash) ?: return
        dao.upsertBook(old.copy(lookahead = lookahead?.coerceIn(CommentOptions.LOOKAHEAD_RANGE), updatedAt = System.currentTimeMillis()))
    }

    /** Drops this book's generated comments, memory and circle; the reader's own comments stay. */
    suspend fun clearGenerated(fileHash: String) {
        workManager.cancelUniqueWork(workName(fileHash))
        dao.resetBook(fileHash)
        dao.book(fileHash)?.let { dao.upsertBook(it.copy(castVersion = it.castVersion + 1, updatedAt = System.currentTimeMillis())) }
    }

    /** The book got a new file with other chapters ([moveComments]). */
    internal suspend fun moveBook(move: BookMove) {
        workManager.cancelUniqueWork(workName(move.oldHash))
        moveComments(db, move)
    }

    fun observeCounts(fileHash: String, section: Int): Flow<List<ParagraphCount>> = dao.observeCounts(fileHash, section)

    /**
     * A chapter's visible comments. Authors show with their current nick, level and avatar, so
     * renaming a persona renames it in comments already written; removed personas keep theirs.
     */
    fun observeSection(fileHash: String, section: Int): Flow<List<CommentEntity>> = combine(
        dao.observeSection(fileHash, section),
        personas.observe().map { list -> list.associate { it.persona.id to it.persona } }.distinctUntilChanged(),
    ) { rows, byId ->
        rows.map { row ->
            val p = byId[row.authorId] ?: return@map row
            if (p.nick == row.nick && p.level == row.level && p.avatarSeed == row.avatarSeed) row
            else row.copy(nick = p.nick, level = p.level, avatarSeed = p.avatarSeed)
        }
    }

    suspend fun setLiked(id: String, liked: Boolean) = dao.setLiked(id, liked)

    suspend fun hide(id: String) = dao.hide(id)

    fun observeToday(): Flow<LedgerEntity?> = dao.observeLedger(LocalDate.now().toEpochDay())

    /** Average total tokens per comment over the last week, for the settings estimate; null without data. */
    suspend fun tokensPerComment(): Double? {
        val rows = dao.ledgerSince(LocalDate.now().toEpochDay() - 7).filter { it.comments > 0 }
        if (rows.isEmpty()) return null
        return rows.sumOf { it.inputTokens + it.outputTokens }.toDouble() / rows.sumOf { it.comments }
    }

    /** Average characters per generated chapter of this book; null before the first one. */
    suspend fun averageChapterChars(fileHash: String): Double? =
        dao.chapters(fileHash).filter { it.chars > 0 }.map { it.chars }.takeIf { it.isNotEmpty() }?.average()

    /** True while a generation job for this book is queued or running. */
    fun observeWorking(fileHash: String): Flow<Boolean> =
        workManager.getWorkInfosForUniqueWorkFlow(workName(fileHash)).map { infos -> infos.any { !it.state.isFinished } }

    /**
     * Generation progress of every book with comments on: its job (running, queued, or how the
     * last run ended) and its generated chapters. Most recently active first.
     */
    fun observeProgress(): Flow<List<BookCommentProgress>> = combine(
        dao.observeEnabledBooks(),
        dao.observeEnabledChapters(),
        workManager.getWorkInfosByTagFlow(CommentWork.TAG),
    ) { books, chapters, infos ->
        val jobs = CommentWork.jobs(infos)
        val byBook = chapters.groupBy { it.fileHash }
        books.map { book ->
            val list = byBook[book.fileHash].orEmpty()
            BookCommentProgress(
                bookId = book.bookId,
                fileHash = book.fileHash,
                job = jobs[book.fileHash],
                chapters = list,
                updatedAt = maxOf(book.updatedAt, list.maxOfOrNull { it.updatedAt } ?: 0L),
            )
        }.sortedWith(compareBy<BookCommentProgress> { rank(it.job) }.thenByDescending { it.updatedAt })
    }

    private fun rank(job: CommentJob?): Int = when (job) {
        is CommentJob.Running -> 0
        is CommentJob.Queued -> 1
        is CommentJob.Failed -> 2
        is CommentJob.BudgetSpent -> 3
        null -> 4
    }

    fun observeState(fileHash: String): Flow<Map<Int, String>> =
        dao.observeChapters(fileHash).map { list -> list.associate { it.section to it.status } }

    /**
     * Called when the reader is on [section]: queues the chapters from there up to the lookahead
     * that are not generated yet (§9). No-op unless comments are on globally and for the book and a
     * model is configured.
     */
    suspend fun onReading(target: CommentTarget, section: Int, sectionCount: Int, expectedChapters: Double?) {
        val ai = settings.current()
        val options = ai.comments.sanitized()
        if (!options.enabled || ai.resolvedCommentModel == null) return
        val book = dao.book(target.fileHash)?.takeIf { it.enabled } ?: return
        val lookahead = book.lookahead ?: options.lookahead
        val last = if (sectionCount > 0) minOf(sectionCount - 1, section + lookahead) else section + lookahead
        val wanted = (section..last).filter { dao.chapter(target.fileHash, it)?.status !in CommentGenerator.FINISHED }
        if (wanted.isEmpty()) return
        enqueue(target, wanted, force = emptyList(), expectedChapters, options.unmeteredOnly)
    }

    /**
     * Writes one chapter's comments again (§9.3): the new ones replace the old when the run
     * finishes; liked comments and the reader's own stay. Queued behind the book's running job.
     * False when comments are off, for the book or globally, or no model is set.
     */
    suspend fun regenerate(target: CommentTarget, section: Int): Boolean {
        val ai = settings.current()
        val options = ai.comments.sanitized()
        if (!options.enabled || ai.resolvedCommentModel == null) return false
        if (dao.book(target.fileHash)?.enabled != true) return false
        enqueue(target, listOf(section), force = listOf(section), expectedChapters = null, options.unmeteredOnly)
        return true
    }

    private fun enqueue(target: CommentTarget, wanted: List<Int>, force: List<Int>, expectedChapters: Double?, unmeteredOnly: Boolean) {
        val request = OneTimeWorkRequestBuilder<CommentWorker>()
            .setInputData(
                workDataOf(
                    KEY_BOOK_ID to target.bookId,
                    KEY_HASH to target.fileHash,
                    KEY_PATH to target.filePath,
                    KEY_FORMAT to target.format.name,
                    KEY_TITLE to target.title,
                    KEY_AUTHOR to target.author,
                    KEY_SECTIONS to wanted.toIntArray(),
                    KEY_FORCE to force.toIntArray(),
                    KEY_EXPECTED to (expectedChapters ?: -1.0),
                ),
            )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(if (unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build(),
            )
            .addTag(TAG)
            .addTag(CommentWork.bookTag(target.fileHash))
            .addTag(CommentWork.sectionsTag(wanted))
            .build()
        // Jobs for one book run one after another; each skips chapters an earlier one finished.
        workManager.enqueueUniqueWork(workName(target.fileHash), ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    internal companion object {
        const val TAG = CommentWork.TAG
        const val KEY_BOOK_ID = "bookId"
        const val KEY_HASH = "hash"
        const val KEY_PATH = "path"
        const val KEY_FORMAT = "format"
        const val KEY_TITLE = "title"
        const val KEY_AUTHOR = "author"
        const val KEY_SECTIONS = "sections"
        const val KEY_EXPECTED = "expected"
        const val KEY_FORCE = "force"

        fun workName(fileHash: String) = "ai-comments-$fileHash"
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface CommentWorkerEntryPoint {
    fun generator(): CommentGenerator
}

/** Runs [CommentGenerator] for some chapters of one book (Hilt entry point, like `IndexWorker`). */
internal class CommentWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val input = inputData
        val format = input.getString(CommentsRepository.KEY_FORMAT)?.let { runCatching { BookFormat.valueOf(it) }.getOrNull() }
            ?: return Result.failure()
        val target = CommentTarget(
            bookId = input.getLong(CommentsRepository.KEY_BOOK_ID, -1),
            fileHash = input.getString(CommentsRepository.KEY_HASH) ?: return Result.failure(),
            filePath = input.getString(CommentsRepository.KEY_PATH) ?: return Result.failure(),
            format = format,
            title = input.getString(CommentsRepository.KEY_TITLE).orEmpty(),
            author = input.getString(CommentsRepository.KEY_AUTHOR).orEmpty(),
        )
        val sections = input.getIntArray(CommentsRepository.KEY_SECTIONS)?.toList().orEmpty()
        val expected = input.getDouble(CommentsRepository.KEY_EXPECTED, -1.0).takeIf { it > 0 }
        val generator = EntryPointAccessors.fromApplication(applicationContext, CommentWorkerEntryPoint::class.java).generator()
        return try {
            val force = input.getIntArray(CommentsRepository.KEY_FORCE)?.toSet().orEmpty()
            val outcome = generator.generate(target, sections, expected, force) { progress -> setProgress(progress.toData()) }
            Log.i(TAG, "generated ${outcome.generated} chapters, ${outcome.comments} comments, budget stop=${outcome.stoppedByBudget}")
            Result.success(CommentWork.succeeded(budgetSpent = outcome.stoppedByBudget))
        } catch (e: ChatException) {
            val transient = e.kind == ChatException.Kind.NETWORK || e.kind == ChatException.Kind.SERVER ||
                e.kind == ChatException.Kind.RATE_LIMIT
            Log.w(TAG, "comment generation failed: ${e.kind}")
            if (transient && runAttemptCount < 3) {
                Result.retry()
            } else {
                Result.failure(CommentWork.failed(FailureReason.of(e.kind), e.message.orEmpty()))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: BookExtractionException) {
            Log.w(TAG, "comment generation could not read the book: ${e.message}")
            Result.failure(CommentWork.failed(FailureReason.BOOK, e.message.orEmpty()))
        } catch (e: Exception) {
            Log.w(TAG, "comment generation failed", e)
            Result.failure(CommentWork.failed(FailureReason.OTHER, e.message ?: e.javaClass.simpleName))
        }
    }

    private companion object {
        const val TAG = "AiComments"
    }
}
