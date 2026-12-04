package com.zenread.feature.settings.ai

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenread.data.ai.comments.ChapterStateEntity
import com.zenread.data.ai.comments.CommentJob
import com.zenread.data.ai.comments.CommentOptions
import com.zenread.data.ai.comments.FailureReason
import com.zenread.data.ai.comments.GenerationProgress
import com.zenread.data.ai.comments.GenerationStep
import com.zenread.feature.settings.R
import kotlinx.coroutines.flow.Flow

/** The row under the 书友圈 settings that opens [CommentProgressScreen], with a one-line summary. */
@Composable
internal fun CommentProgressEntry(items: List<CommentProgressItem>, onClick: () -> Unit) {
    val running = items.firstOrNull { it.progress.job is CommentJob.Running }
    val queued = items.count { it.progress.job is CommentJob.Queued }
    val failed = items.firstOrNull { it.progress.job is CommentJob.Failed }
    val summary = when {
        items.isEmpty() -> stringResource(R.string.comments_progress_none)
        running != null -> stringResource(R.string.comments_progress_summary_running, running.title)
        queued > 0 -> pluralStringResource(R.plurals.comments_progress_summary_queued, queued, queued)
        failed != null -> stringResource(R.string.comments_progress_summary_failed, failed.title)
        else -> pluralStringResource(R.plurals.comments_progress_summary_idle, items.size, items.size)
    }
    Surface(onClick = onClick, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        ListItem(
            headlineContent = { Text(stringResource(R.string.comments_progress)) },
            supportingContent = {
                Text(
                    summary,
                    color = if (running == null && queued == 0 && failed != null) MaterialTheme.colorScheme.error else Color.Unspecified,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}

/** Settings › AI › 书友圈 › 生成进度: what each book's generation is doing and what it produced. */
@Composable
internal fun CommentProgressScreen(
    items: List<CommentProgressItem>,
    usage: CommentUsage,
    options: CommentOptions,
    refused: Flow<Unit>,
    onRegenerate: (CommentProgressItem, section: Int) -> Unit,
    onBack: () -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    val refusedText = stringResource(R.string.comments_regenerate_refused)
    LaunchedEffect(refused) { refused.collect { snackbar.showSnackbar(refusedText) } }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.comments_progress_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.settings_back))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 4.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "today") { TodayCard(usage, options.dailyLimit) }
            if (items.isEmpty()) {
                item(key = "none") { Hint(stringResource(R.string.comments_progress_none)) }
            }
            items(items, key = { it.progress.fileHash }) { item ->
                BookProgressCard(item, wifiOnly = options.unmeteredOnly, onRegenerate = { onRegenerate(item, it) })
            }
        }
    }
}

@Composable
private fun TodayCard(usage: CommentUsage, dailyLimit: Int) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                stringResource(R.string.comments_progress_today, usage.commentsToday, dailyLimit, formatTokens(usage.tokensToday)),
                style = MaterialTheme.typography.bodyLarge,
            )
            LinearProgressIndicator(
                progress = { (usage.commentsToday.toFloat() / dailyLimit.coerceAtLeast(1)).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun BookProgressCard(item: CommentProgressItem, wifiOnly: Boolean, onRegenerate: (section: Int) -> Unit) {
    val progress = item.progress
    var expanded by rememberSaveable(progress.fileHash) { mutableStateOf(false) }
    var confirming by rememberSaveable(progress.fileHash) { mutableStateOf<Int?>(null) }
    confirming?.let { section ->
        val chapter = progress.chapters.firstOrNull { it.section == section }
        RegenerateDialog(
            title = chapter?.let { chapterTitle(it) } ?: stringResource(R.string.comments_progress_part_label, section + 1),
            onConfirm = {
                confirming = null
                onRegenerate(section)
            },
            onDismiss = { confirming = null },
        )
    }
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().animateContentSize()) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                JobStatus(progress.job, hasChapters = progress.chapters.isNotEmpty(), wifiOnly = wifiOnly)
                Text(
                    listOf(
                        pluralStringResource(R.plurals.comments_progress_chapters, progress.done, progress.done),
                        pluralStringResource(R.plurals.comments_progress_comments, progress.comments, progress.comments),
                        stringResource(R.string.comments_progress_tokens, formatTokens(progress.tokens)),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (progress.chapters.isEmpty()) {
                Spacer(Modifier.height(16.dp))
                return@Column
            }
            Surface(onClick = { expanded = !expanded }, color = Color.Transparent, modifier = Modifier.padding(top = 4.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(if (expanded) R.string.comments_progress_hide_chapters else R.string.comments_progress_show_chapters),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            if (expanded) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.padding(vertical = 4.dp)) {
                    progress.chapters.forEach { chapter ->
                        val activity = chapterActivity(progress.job, chapter.section)
                        ChapterRow(
                            chapter,
                            activity,
                            onRegenerate = if (canRegenerate(chapter, activity)) ({ confirming = chapter.section }) else null,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun JobStatus(job: CommentJob?, hasChapters: Boolean, wifiOnly: Boolean) {
    val variant = MaterialTheme.colorScheme.onSurfaceVariant
    when (job) {
        is CommentJob.Running -> {
            val p = job.progress
            Text(
                if (p == null) stringResource(R.string.comments_progress_starting) else runningLine(p),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            val fraction = p?.let(::fractionOf)
            if (fraction == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
            } else {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
        }
        is CommentJob.Queued -> {
            val count = job.sections.size.coerceAtLeast(1)
            Text(
                pluralStringResource(
                    if (job.retrying) R.plurals.comments_progress_retrying else R.plurals.comments_progress_queued,
                    count,
                    count,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (wifiOnly && !job.retrying) {
                Text(stringResource(R.string.comments_progress_wifi), style = MaterialTheme.typography.bodySmall, color = variant)
            }
        }
        is CommentJob.Failed -> {
            Text(
                stringResource(R.string.comments_progress_failed, stringResource(reasonText(job.reason))),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            if (job.message.isNotBlank()) {
                Text(job.message, style = MaterialTheme.typography.bodySmall, color = variant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Text(stringResource(R.string.comments_progress_retry_hint), style = MaterialTheme.typography.bodySmall, color = variant)
        }
        is CommentJob.BudgetSpent -> Text(stringResource(R.string.comments_progress_budget), style = MaterialTheme.typography.bodyMedium)
        null -> Text(
            stringResource(if (hasChapters) R.string.comments_progress_ready else R.string.comments_progress_not_started),
            style = MaterialTheme.typography.bodyMedium,
            color = variant,
        )
    }
}

@Composable
private fun runningLine(p: GenerationProgress): String {
    val chapter = p.title.ifBlank { stringResource(R.string.comments_progress_part_label, p.section + 1) }
    val step = stringResource(
        when (p.step) {
            GenerationStep.READING -> R.string.comments_progress_step_reading
            GenerationStep.CATCHING_UP -> R.string.comments_progress_step_catching_up
            GenerationStep.ANALYSING -> R.string.comments_progress_step_analysing
            GenerationStep.WRITING -> R.string.comments_progress_step_writing
        },
    )
    val details = buildList {
        add(step)
        if (p.windows > 1 && (p.step == GenerationStep.ANALYSING || p.step == GenerationStep.WRITING)) {
            add(stringResource(R.string.comments_progress_part, p.window, p.windows))
        }
        if (p.chapters > 1) add(stringResource(R.string.comments_progress_run_chapter, p.chapter, p.chapters))
    }
    return stringResource(R.string.comments_progress_running, chapter, details.joinToString("，"))
}

/** Share of this run done: each window of a chapter is two calls (§2). Null while reading the book. */
internal fun fractionOf(p: GenerationProgress): Float? {
    val inChapter = when (p.step) {
        GenerationStep.READING, GenerationStep.CATCHING_UP -> return null
        GenerationStep.ANALYSING -> (p.window - 1) * 2
        GenerationStep.WRITING -> (p.window - 1) * 2 + 1
    }.toFloat() / (p.windows.coerceAtLeast(1) * 2)
    return ((p.chapter - 1 + inChapter) / p.chapters.coerceAtLeast(1)).coerceIn(0f, 1f)
}

private fun reasonText(reason: FailureReason): Int = when (reason) {
    FailureReason.NOT_CONFIGURED -> R.string.comments_progress_reason_not_configured
    FailureReason.AUTH -> R.string.comments_progress_reason_auth
    FailureReason.RATE_LIMIT -> R.string.comments_progress_reason_rate_limit
    FailureReason.NETWORK -> R.string.comments_progress_reason_network
    FailureReason.SERVER -> R.string.comments_progress_reason_server
    FailureReason.BAD_REPLY -> R.string.comments_progress_reason_bad_reply
    FailureReason.BOOK -> R.string.comments_progress_reason_book
    FailureReason.OTHER -> R.string.comments_progress_reason_other
}

/** What the book's job is doing with one chapter. */
internal enum class ChapterActivity { IDLE, QUEUED, RUNNING }

internal fun chapterActivity(job: CommentJob?, section: Int): ChapterActivity = when (job) {
    is CommentJob.Running -> when {
        job.progress?.section == section -> ChapterActivity.RUNNING
        section in job.queued -> ChapterActivity.QUEUED
        else -> ChapterActivity.IDLE
    }
    is CommentJob.Queued -> if (section in job.sections) ChapterActivity.QUEUED else ChapterActivity.IDLE
    else -> ChapterActivity.IDLE
}

/** Not while it is queued or being written; a chapter too short to comment on stays skipped. */
internal fun canRegenerate(chapter: ChapterStateEntity, activity: ChapterActivity): Boolean =
    activity == ChapterActivity.IDLE && chapter.status != ChapterStateEntity.SKIPPED

@Composable
private fun chapterTitle(chapter: ChapterStateEntity): String =
    chapter.title.ifBlank { stringResource(R.string.comments_progress_part_label, chapter.section + 1) }

@Composable
private fun RegenerateDialog(title: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.comments_regenerate_title)) },
        text = { Text(stringResource(R.string.comments_regenerate_body, title)) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.comments_regenerate_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.comments_regenerate_cancel)) } },
    )
}

@Composable
private fun ChapterRow(chapter: ChapterStateEntity, activity: ChapterActivity, onRegenerate: (() -> Unit)?) {
    val status = when {
        activity == ChapterActivity.RUNNING -> stringResource(R.string.comments_progress_chapter_running)
        activity == ChapterActivity.QUEUED -> stringResource(R.string.comments_progress_chapter_queued)
        else -> chapterStatus(chapter)
    }
    val title = chapterTitle(chapter)
    ListItem(
        headlineContent = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = if (chapter.inputTokens + chapter.outputTokens > 0) {
            { Text(stringResource(R.string.comments_progress_tokens, formatTokens(chapter.inputTokens + chapter.outputTokens))) }
        } else {
            null
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    status,
                    style = MaterialTheme.typography.labelLarge,
                    color = when {
                        activity != ChapterActivity.IDLE -> MaterialTheme.colorScheme.primary
                        chapter.status == ChapterStateEntity.DONE -> MaterialTheme.colorScheme.onSurface
                        chapter.status == ChapterStateEntity.FAILED -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (onRegenerate != null) {
                    IconButton(onClick = onRegenerate) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.comments_regenerate_action, title))
                    }
                } else {
                    // Keeps the status column lined up with rows that have the button.
                    Spacer(Modifier.size(48.dp))
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
private fun chapterStatus(chapter: ChapterStateEntity): String {
    return when (chapter.status) {
        ChapterStateEntity.DONE -> pluralStringResource(R.plurals.comments_progress_chapter_done, chapter.comments, chapter.comments)
        ChapterStateEntity.FALLBACK -> pluralStringResource(R.plurals.comments_progress_chapter_fallback, chapter.comments, chapter.comments)
        ChapterStateEntity.SKIPPED -> stringResource(R.string.comments_progress_chapter_skipped)
        else -> stringResource(R.string.comments_progress_chapter_failed)
    }
}
