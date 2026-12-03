package com.zenread.feature.highlightchat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.zenread.core.designsystem.component.EmptyState
import com.zenread.data.ai.highlights.HighlightIndexState
import kotlinx.serialization.Serializable

/** "Chat with my highlights" (docs/highlight-chat.md), opened from the Notes page. */
@Serializable
data object HighlightChatKey : NavKey

/**
 * AI chat over every non-private book's highlights and notes. [onOpen] opens a cited highlight
 * in the reader; [onOpenAiSettings] leads to Settings › AI when no chat model is set up.
 */
@Composable
fun HighlightChatScreen(
    onBack: () -> Unit,
    onOpen: (bookId: Long, cfi: String) -> Unit,
    onOpenAiSettings: () -> Unit,
    viewModel: HighlightChatViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Scaffold(
        topBar = { ChatTopBar(state, viewModel, onBack) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            val count = state.highlightCount
            when {
                !state.configured -> EmptyState(
                    icon = Icons.Rounded.AutoAwesome,
                    title = stringResource(R.string.hc_not_configured_title),
                    body = stringResource(R.string.hc_not_configured_body),
                    action = { Button(onClick = onOpenAiSettings) { Text(stringResource(R.string.hc_open_settings)) } },
                )
                count == null -> Box(Modifier.fillMaxSize(), Alignment.Center) { LoadingIndicator() }
                count == 0 && state.messages.isEmpty() -> EmptyState(
                    icon = Icons.Rounded.EditNote,
                    title = stringResource(R.string.hc_no_highlights_title),
                    body = stringResource(R.string.hc_no_highlights_body),
                )
                else -> {
                    IndexBar(state.index, onCancel = viewModel::cancelEmbedding, onRetry = viewModel::retryEmbedding)
                    HorizontalDivider()
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        if (state.messages.isEmpty() && state.live == null) {
                            Intro(embedding = state.index.embeddingConfigured, onAsk = viewModel::ask)
                        } else {
                            HighlightMessageList(
                                messages = state.messages,
                                live = state.live,
                                generating = state.generating,
                                hiddenBookIds = state.hiddenBookIds,
                                onOpen = onOpen,
                                onRegenerate = viewModel::regenerate,
                            )
                        }
                    }
                    Composer(
                        generating = state.generating,
                        enabled = count > 0,
                        onSend = viewModel::ask,
                        onStop = viewModel::stop,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatTopBar(state: HighlightChatState, viewModel: HighlightChatViewModel, onBack: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    TopAppBar(
        title = {
            Column {
                Text(stringResource(R.string.hc_title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                state.modelName?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.hc_back)) }
        },
        actions = {
            if (state.configured) {
                IconButton(onClick = viewModel::newConversation, enabled = !state.generating && state.conversationId != null) {
                    Icon(Icons.Rounded.Add, stringResource(R.string.hc_new_chat))
                }
                Box {
                    IconButton(onClick = { menu = true }, enabled = state.conversations.isNotEmpty() && !state.generating) {
                        Icon(Icons.Rounded.History, stringResource(R.string.hc_history))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        state.conversations.forEach { conversation ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        conversation.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = if (conversation.id == state.conversationId) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        modifier = Modifier.widthIn(max = 240.dp),
                                    )
                                },
                                onClick = {
                                    menu = false
                                    viewModel.openConversation(conversation.id)
                                },
                                trailingIcon = {
                                    IconButton(onClick = { viewModel.deleteConversation(conversation.id) }) {
                                        Icon(Icons.Rounded.Delete, stringResource(R.string.hc_delete_chat))
                                    }
                                },
                            )
                        }
                    }
                }
            }
        },
    )
}

/** Which search the next question gets, and the semantic index's progress. */
@Composable
private fun IndexBar(index: HighlightIndexState, onCancel: () -> Unit, onRetry: () -> Unit) {
    val label: String
    var action: Pair<String, () -> Unit>? = null
    when {
        !index.embeddingConfigured -> label = pluralStringResource(R.plurals.hc_index_keywords, index.total, index.total)
        index.semanticReady -> label = pluralStringResource(R.plurals.hc_index_semantic, index.total, index.total)
        index.embedding -> {
            label = stringResource(R.string.hc_index_embedding, index.embedded, index.total)
            action = stringResource(R.string.hc_index_cancel) to onCancel
        }
        index.error != null -> {
            label = stringResource(R.string.hc_index_failed, index.error.orEmpty())
            action = stringResource(R.string.hc_index_retry) to onRetry
        }
        else -> {
            label = stringResource(R.string.hc_index_paused, index.embedded, index.total)
            action = stringResource(R.string.hc_index_resume) to onRetry
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = if (index.error != null && !index.embedding) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            action?.let { (text, onClick) -> TextButton(onClick = onClick) { Text(text) } }
        }
        if (index.embedding && index.total > 0) {
            LinearWavyProgressIndicator(
                progress = { index.embedded.toFloat() / index.total },
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
            )
        }
    }
}

/** Empty conversation: what this page does, and example questions to start with. */
@Composable
private fun Intro(embedding: Boolean, onAsk: (String) -> Unit) {
    val examples = listOf(
        stringResource(R.string.hc_example_1),
        stringResource(R.string.hc_example_2),
        stringResource(R.string.hc_example_3),
        stringResource(R.string.hc_example_4),
    )
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            Modifier.size(96.dp).clip(MaterialShapes.Cookie9Sided.toShape()).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.AutoAwesome, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(40.dp))
        }
        Text(stringResource(R.string.hc_empty_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(
            stringResource(R.string.hc_empty_body) + if (embedding) "\n" + stringResource(R.string.hc_embedding_privacy) else "",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.size(4.dp))
        examples.forEach { example ->
            SuggestionChip(
                onClick = { onAsk(example) },
                label = { Text(example, modifier = Modifier.padding(vertical = 8.dp)) },
                modifier = Modifier.widthIn(max = 420.dp),
            )
        }
    }
}

@Composable
private fun Composer(generating: Boolean, enabled: Boolean, onSend: (String) -> Unit, onStop: () -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            placeholder = { Text(stringResource(R.string.hc_input_hint)) },
            enabled = enabled,
            maxLines = 5,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        if (generating) {
            FilledIconButton(onClick = onStop) { Icon(Icons.Rounded.Stop, stringResource(R.string.hc_stop)) }
        } else {
            FilledIconButton(
                onClick = {
                    onSend(input)
                    input = ""
                },
                enabled = enabled && input.isNotBlank(),
            ) { Icon(Icons.AutoMirrored.Rounded.Send, stringResource(R.string.hc_send)) }
        }
    }
}
