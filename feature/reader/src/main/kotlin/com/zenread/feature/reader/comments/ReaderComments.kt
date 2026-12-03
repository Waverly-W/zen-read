package com.zenread.feature.reader.comments

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.model.Book
import com.zenread.data.ai.comments.CommentEntity
import com.zenread.feature.reader.R
import com.zenread.reader.engine.CommentsScript
import com.zenread.reader.engine.ReaderController
import com.zenread.reader.engine.ReaderEvent
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * AI reader comments on the WebView reader (docs/ai-comments.md §12): keeps the page's bubbles in
 * sync and asks for generation as the reader moves. Returns the view model; taps on bubbles go
 * to [ReaderCommentsViewModel.open], and [ReaderCommentsHost] shows the sheet.
 */
@Composable
internal fun rememberReaderComments(
    book: Book?,
    controller: ReaderController?,
    ready: Boolean,
    location: ReaderEvent.Relocated?,
): ReaderCommentsViewModel {
    val viewModel: ReaderCommentsViewModel = hiltViewModel()
    LaunchedEffect(viewModel, book) { book?.let(viewModel::bind) }
    val active by viewModel.active.collectAsStateWithLifecycle()
    // `section` is 1-based (book.js `currentChapter`).
    val spine = location?.section?.minus(1)
    LaunchedEffect(viewModel, ready, active, spine, location?.sections) {
        if (ready && active && spine != null) viewModel.onLocation(spine, location.sections)
    }
    val bubbles by viewModel.bubbles.collectAsStateWithLifecycle()
    LaunchedEffect(controller, ready, bubbles) {
        val page = controller ?: return@LaunchedEffect
        val current = bubbles ?: return@LaunchedEffect
        if (ready) CommentsScript.setCounts(page, current.section, current.bubbles)
    }
    LaunchedEffect(controller, ready, active) {
        val page = controller ?: return@LaunchedEffect
        if (ready && !active) CommentsScript.clear(page)
    }
    return viewModel
}

/** The comment sheet of the tapped paragraph. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderCommentsHost(viewModel: ReaderCommentsViewModel) {
    val sheet by viewModel.sheet.collectAsStateWithLifecycle()
    val current = sheet ?: return
    ModalBottomSheet(
        onDismissRequest = viewModel::close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
    ) {
        val total = current.threads.sumOf { it.comments.size }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
        ) {
            Text(
                stringResource(R.string.comments_sheet_title, total),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                Text(
                    stringResource(R.string.comments_ai_badge),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        if (current.threads.isEmpty()) {
            Text(
                stringResource(R.string.comments_sheet_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(20.dp),
            )
        }
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding()) {
            current.threads.forEachIndexed { index, thread ->
                item(key = "s-$index-${thread.sentence.hashCode()}") {
                    if (index > 0) HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    QuotedSentence(thread.sentence)
                }
                items(thread.comments, key = { it.id }) { comment ->
                    CommentRow(
                        comment = comment,
                        onLike = { viewModel.toggleLike(comment) },
                        onHide = { viewModel.hide(comment) },
                    )
                }
            }
            item { Spacer(Modifier.padding(bottom = 16.dp)) }
        }
    }
}

@Composable
private fun QuotedSentence(text: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        Box(
            Modifier
                .width(3.dp)
                .size(width = 3.dp, height = 20.dp)
                .background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp)),
        )
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            fontStyle = FontStyle.Italic,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 10.dp),
        )
    }
}

@Composable
private fun CommentRow(comment: CommentEntity, onLike: () -> Unit, onHide: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = {}, onLongClick = { menu = true })
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Avatar(comment.nick, comment.avatarSeed)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        comment.nick,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (comment.authorId != CommentEntity.ME) {
                        Text(
                            "Lv${comment.level}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Text(comment.text, style = MaterialTheme.typography.bodyLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.comments_read_at, (comment.fraction * 100).roundToInt()),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onLike) {
                        Icon(
                            if (comment.liked) Icons.Rounded.ThumbUp else Icons.Outlined.ThumbUp,
                            contentDescription = stringResource(R.string.comments_like),
                            modifier = Modifier.size(16.dp),
                        )
                        if (comment.likes > 0) {
                            Text(likes(comment.likes), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 4.dp))
                        }
                    }
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.comments_hide)) },
                onClick = { menu = false; onHide() },
            )
        }
    }
}

@Composable
private fun Avatar(nick: String, seed: Int) {
    val hue = (abs(seed) % 360).toFloat()
    val background = Color.hsl(hue, 0.45f, 0.62f)
    // 书友12345678 → 书; otherwise the first character (emoji included).
    val initial = nick.codePoints().findFirst().orElse('?'.code).let { String(Character.toChars(it)) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(36.dp).background(background, CircleShape),
    ) {
        Text(initial, color = Color.White, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
    }
}

private fun likes(count: Int): String = when {
    count >= 10_000 -> "%.1fw".format(count / 10_000.0)
    else -> count.toString()
}
