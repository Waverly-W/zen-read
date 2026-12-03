package com.zenread.feature.highlightchat

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.rememberMarkdownState
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.data.ai.chat.ChatRole
import com.zenread.data.ai.highlights.HighlightRef
import com.zenread.data.ai.history.Citation
import com.zenread.data.ai.history.LiveAnswer
import com.zenread.data.ai.history.MessageStatus
import com.zenread.data.ai.history.StoredMessage
import com.zenread.data.ai.prompt.PromptAssembler

/** A cited highlight that may still be shown: its book has not become private since. */
private fun List<Citation>.visible(hiddenBooks: Set<Long>): List<Pair<Citation, HighlightRef>> = mapNotNull { citation ->
    HighlightRef.decode(citation.cfi)?.takeIf { it.bookId !in hiddenBooks }?.let { citation to it }
}

@Composable
internal fun HighlightMessageList(
    messages: List<StoredMessage>,
    live: LiveAnswer?,
    generating: Boolean,
    hiddenBookIds: Set<Long>,
    onOpen: (Long, String) -> Unit,
    onRegenerate: () -> Unit,
) {
    val listState = rememberLazyListState()
    val liveLength = live?.text?.length ?: 0
    // Follow the answer while it streams unless the user scrolled up to read.
    LaunchedEffect(messages.size, liveLength) {
        if (messages.isNotEmpty() && (!listState.canScrollForward || liveLength < 200)) listState.scrollBy(100_000f)
    }
    val lastAssistantId = remember(messages) { messages.lastOrNull { it.role == ChatRole.ASSISTANT }?.id }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        items(messages, key = { it.id }) { message ->
            if (message.role == ChatRole.USER) {
                UserBubble(message.content)
            } else {
                val current = live?.takeIf { it.messageId == message.id }
                AssistantMessage(
                    message = message,
                    sources = remember(message.citations, hiddenBookIds) { message.citations.visible(hiddenBookIds) },
                    liveText = current?.text,
                    liveReasoning = current?.reasoning,
                    canRegenerate = message.id == lastAssistantId && !generating,
                    onOpen = onOpen,
                    onRegenerate = onRegenerate,
                )
            }
        }
    }
}

@Composable
private fun UserBubble(text: String) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Surface(
            shape = RoundedCornerShape(20.dp, 20.dp, 4.dp, 20.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.padding(start = 48.dp),
        ) {
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun AssistantMessage(
    message: StoredMessage,
    sources: List<Pair<Citation, HighlightRef>>,
    liveText: String?,
    liveReasoning: String?,
    canRegenerate: Boolean,
    onOpen: (Long, String) -> Unit,
    onRegenerate: () -> Unit,
) {
    val text = liveText ?: message.content
    val reasoning = liveReasoning ?: message.reasoning.orEmpty()
    val streaming = liveText != null
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth()) {
        if (reasoning.isNotBlank()) Reasoning(reasoning, initiallyOpen = streaming && text.isEmpty())
        if (text.isNotEmpty()) {
            CitationMarkdown(text, sources, onOpen)
        } else if (streaming) {
            LoadingIndicator(Modifier.size(32.dp))
        }
        when (message.status) {
            MessageStatus.ERROR -> if (!streaming) ErrorLine(message.error)
            MessageStatus.STOPPED -> if (!streaming) {
                Text(stringResource(R.string.hc_stopped), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> Unit
        }
        if (!streaming && sources.isNotEmpty()) Sources(sources, onOpen)
        if (!streaming && (text.isNotEmpty() || canRegenerate)) {
            Row {
                if (text.isNotEmpty()) {
                    IconButton(onClick = {
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("AI", text))
                    }) { Icon(Icons.Rounded.ContentCopy, stringResource(R.string.hc_copy), modifier = Modifier.size(20.dp)) }
                }
                if (canRegenerate) {
                    IconButton(onClick = onRegenerate) { Icon(Icons.Rounded.Refresh, stringResource(R.string.hc_regenerate), modifier = Modifier.size(20.dp)) }
                }
            }
        }
    }
}

@Composable
private fun Reasoning(text: String, initiallyOpen: Boolean) {
    var open by rememberSaveable { mutableStateOf(initiallyOpen) }
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Row(Modifier.clickable { open = !open }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.hc_thinking), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedVisibility(open, enter = ZenMotion.expand, exit = ZenMotion.collapse) {
            Text(
                text.trim(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.heightIn(max = 240.dp),
            )
        }
    }
}

/** Markdown where `[n]` citations are links that open the cited highlight (same scheme as the reader's AI panel). */
@Composable
private fun CitationMarkdown(text: String, sources: List<Pair<Citation, HighlightRef>>, onOpen: (Long, String) -> Unit) {
    val parent = LocalUriHandler.current
    val handler = remember(sources, parent) {
        object : UriHandler {
            override fun openUri(uri: String) {
                if (uri.startsWith(PromptAssembler.CITATION_SCHEME + ":")) {
                    val number = uri.substringAfter(':').toIntOrNull()
                    sources.firstOrNull { it.first.number == number }?.second?.let { onOpen(it.bookId, it.cfi) }
                } else {
                    runCatching { parent.openUri(uri) }
                }
            }
        }
    }
    val content = remember(text, sources) { PromptAssembler.linkCitations(text, sources.map { it.first }) }
    val markdownState = rememberMarkdownState(content, retainState = true)
    val type = MaterialTheme.typography
    CompositionLocalProvider(LocalUriHandler provides handler) {
        Markdown(
            markdownState = markdownState,
            typography = markdownTypography(
                h1 = type.titleLarge,
                h2 = type.titleMedium,
                h3 = type.titleSmall,
                h4 = type.labelLarge,
                h5 = type.labelLarge,
                h6 = type.labelLarge,
                text = type.bodyLarge,
                paragraph = type.bodyLarge,
                ordered = type.bodyLarge,
                bullet = type.bodyLarge,
                list = type.bodyLarge,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** The cited highlights: number, the highlighted text and its book. Tapping opens the passage. */
@Composable
private fun Sources(sources: List<Pair<Citation, HighlightRef>>, onOpen: (Long, String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.hc_sources), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        sources.sortedBy { it.first.number }.forEach { (citation, ref) ->
            Surface(
                onClick = { onOpen(ref.bookId, ref.cfi) },
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
                    Text(
                        "[${citation.number}]",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            citation.excerpt,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            citation.chapter,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorLine(error: String?) {
    val kind = error?.substringBefore('\n').orEmpty()
    val detail = error?.substringAfter('\n', "").orEmpty()
    val summary = stringResource(
        when (kind) {
            "AUTH" -> R.string.hc_error_auth
            "RATE_LIMIT" -> R.string.hc_error_rate_limit
            "NETWORK" -> R.string.hc_error_network
            "SERVER" -> R.string.hc_error_server
            "BAD_REQUEST", "PROTOCOL", "UNSUPPORTED" -> R.string.hc_error_bad_request
            "FILTERED" -> R.string.hc_error_filtered
            "NOT_CONFIGURED" -> R.string.hc_error_not_configured
            else -> R.string.hc_error_other
        },
    )
    Column {
        Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        if (detail.isNotBlank()) {
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}
