package com.zenread.data.ai.comments

import com.zenread.data.ai.chat.ModelRef
import kotlinx.serialization.Serializable

/** How lively a book's comment section is (§11): base budget B0 and concentration γ. */
@Serializable
enum class Density(val base: Int, val gamma: Double) {
    QUIET(12, 2.0),
    NORMAL(30, 1.6),
    LIVELY(60, 1.3),
}

/** Global reader-comment preferences (docs/ai-comments.md §11.1), stored inside `AiSettings`. */
@Serializable
data class CommentOptions(
    val enabled: Boolean = false,
    /** Null: the default chat model. */
    val model: ModelRef? = null,
    val dailyLimit: Int = 300,
    val chapterMax: Int = 60,
    val sentenceMax: Int = 8,
    val density: Density = Density.NORMAL,
    val popularityCurve: Boolean = true,
    /** Chapters generated ahead of the reader by default. */
    val lookahead: Int = 2,
    val unmeteredOnly: Boolean = false,
) {
    fun sanitized() = copy(
        dailyLimit = dailyLimit.coerceIn(DAILY_RANGE),
        chapterMax = chapterMax.coerceIn(CHAPTER_RANGE),
        sentenceMax = sentenceMax.coerceIn(SENTENCE_RANGE),
        lookahead = lookahead.coerceIn(LOOKAHEAD_RANGE),
    )

    companion object {
        val DAILY_RANGE = 20..5_000
        val CHAPTER_RANGE = 5..200
        val SENTENCE_RANGE = 1..30
        val LOOKAHEAD_RANGE = 0..10
    }
}
