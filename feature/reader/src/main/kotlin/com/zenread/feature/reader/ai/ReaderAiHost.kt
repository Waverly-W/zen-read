package com.zenread.feature.reader.ai

import com.zenread.data.ai.prompt.PromptAssembler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.zenread.reader.engine.ReaderController

/**
 * Opens the AI panel, optionally with a [quote] attached or a skill ([skillId]) run right away.
 * [token] tells requests apart, so a skill runs once per request.
 */
data class AiPanelRequest(
    val quote: String? = null,
    val skillId: String? = null,
    val token: Long = System.nanoTime(),
)

/**
 * Glue between the reader screen and [AiPanelSheet]: reads the on-screen chapter through
 * the live [controller] only when a request needs it.
 */
@Composable
internal fun ReaderAiHost(
    bookId: Long,
    request: AiPanelRequest,
    controller: ReaderController?,
    chapterTitle: String?,
    onJump: (cfi: String) -> Unit,
    onDismiss: () -> Unit,
    /** Opens the cast and glossary; hidden when null (e.g. comics). */
    onOpenGlossary: (() -> Unit)? = null,
) {
    val currentController by rememberUpdatedState(controller)
    val currentTitle by rememberUpdatedState(chapterTitle)
    val source = remember {
        ChapterSource { ChapterSnapshot(currentTitle, currentController?.chapterText()) }
    }
    val readSoFar = remember {
        ChapterSource {
            val read = currentController?.textReadSoFar()
            ChapterSnapshot(currentTitle, read?.let(::recapText))
        }
    }
    AiPanelSheet(
        bookId = bookId,
        quote = request.quote,
        chapterSource = source,
        onJump = onJump,
        onDismiss = onDismiss,
        readSoFarSource = readSoFar,
        autoSkillId = request.skillId,
        autoSkillToken = request.token,
        onOpenGlossary = onOpenGlossary,
    )
}

/**
 * The most recent [PromptAssembler.CHAPTER_BUDGET] characters read: the previous section's end
 * (marked off) and the current section up to the page. Null when there is nothing.
 */
internal fun recapText(read: ReaderController.ReadSoFar): String? {
    val joined = listOf(read.previous, read.current).filter { it.isNotBlank() }.joinToString("\n\n…\n\n")
    return joined.takeLast(PromptAssembler.CHAPTER_BUDGET).trim().takeIf { it.isNotEmpty() }
}
