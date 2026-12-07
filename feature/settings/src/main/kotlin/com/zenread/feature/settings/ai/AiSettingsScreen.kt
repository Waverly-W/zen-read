package com.zenread.feature.settings.ai

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.designsystem.component.ZenSlider
import com.zenread.data.ai.chat.ModelRef
import com.zenread.data.ai.provider.ProviderConfig
import com.zenread.data.ai.provider.ProviderPreset
import com.zenread.data.ai.rag.IndexStatus
import com.zenread.data.ai.rag.IndexedBook
import com.zenread.data.ai.settings.AiSettings
import com.zenread.data.ai.settings.IndexOptions
import com.zenread.data.ai.settings.ModelRole
import com.zenread.feature.settings.R
import kotlin.math.roundToInt

/** Settings › AI: providers, default models, book index options. */
@Composable
fun AiSettingsScreen(
    onBack: () -> Unit,
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val editor by viewModel.editor.collectAsStateWithLifecycle()
    val indexed by viewModel.indexedBooks.collectAsStateWithLifecycle()
    val commentUsage by viewModel.commentUsage.collectAsStateWithLifecycle()
    val commentProgress by viewModel.commentProgress.collectAsStateWithLifecycle()
    var progressOpen by rememberSaveable { mutableStateOf(false) }
    var personasOpen by rememberSaveable { mutableStateOf(false) }

    editor?.let { state ->
        BackHandler(onBack = viewModel::closeEditor)
        ProviderEditorScreen(state, viewModel)
        return
    }
    if (personasOpen) {
        BackHandler { personasOpen = false }
        PersonaScreen(onBack = { personasOpen = false })
        return
    }
    if (progressOpen) {
        BackHandler { progressOpen = false }
        settings?.let {
            CommentProgressScreen(
                commentProgress,
                commentUsage,
                it.comments.sanitized(),
                refused = viewModel.regenerateRefused,
                onRegenerate = viewModel::regenerateChapter,
                onBack = { progressOpen = false },
            )
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_ai)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.settings_back))
                    }
                },
            )
        },
    ) { padding ->
        val current = settings ?: return@Scaffold
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item { SectionTitle(stringResource(R.string.ai_settings_providers)) }
            if (current.providers.isEmpty()) {
                item { Hint(stringResource(R.string.ai_settings_no_providers)) }
            }
            itemsIndexed(current.providers, key = { _, it -> it.id }) { index, provider ->
                ProviderRow(provider, current, index, current.providers.size, onClick = { viewModel.startEdit(provider.id) })
            }
            item { AddProviderButton(onPick = viewModel::startAdd) }

            item { SectionTitle(stringResource(R.string.ai_settings_chat_model)) }
            item { ModelPicker(current, ModelRole.CHAT, onPick = { viewModel.setModel(ModelRole.CHAT, it) }) }

            item { SectionTitle(stringResource(R.string.ai_settings_embedding_model)) }
            item { ModelPicker(current, ModelRole.EMBEDDING, onPick = { viewModel.setModel(ModelRole.EMBEDDING, it) }) }
            item { Hint(stringResource(R.string.ai_settings_embedding_help)) }
            val stale = staleIndexCount(current, indexed)
            if (stale > 0) {
                item { Hint(pluralStringResource(R.plurals.ai_settings_index_stale, stale, stale)) }
            }

            item { SectionTitle(stringResource(R.string.ai_settings_index)) }
            item { IndexOptionsCard(current.index, onChange = viewModel::updateIndexOptions) }
            item { Hint(stringResource(R.string.ai_settings_privacy)) }

            item { SectionTitle(stringResource(R.string.comments_section)) }
            item { CommentSettingsCard(current, commentUsage, onChange = viewModel::updateCommentOptions) }
            if (current.comments.enabled || commentProgress.isNotEmpty()) {
                item { Box(Modifier.padding(top = 8.dp)) { CommentProgressEntry(commentProgress, onClick = { progressOpen = true }) } }
            }
            if (current.comments.enabled) {
                item { Box(Modifier.padding(top = 8.dp)) { PersonaEntry(onClick = { personasOpen = true }) } }
            }

            if (indexed.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.ai_settings_indexed_books)) }
                items(indexed, key = { "index-${it.bookId}" }) { book ->
                    IndexedBookRow(book, onDelete = { viewModel.deleteIndex(book.bookId) })
                }
            }
        }
    }
}

@Composable
private fun ProviderRow(provider: ProviderConfig, settings: AiSettings, index: Int, count: Int, onClick: () -> Unit) {
    // What this provider is used for, so a split setup (chat here, embeddings there) is visible at a glance.
    val roles = listOfNotNull(
        stringResource(R.string.ai_settings_role_chat).takeIf { settings.resolvedChatModel?.providerId == provider.id },
        stringResource(R.string.ai_settings_role_embedding).takeIf { settings.resolvedEmbeddingModel?.providerId == provider.id },
    )
    Surface(onClick = onClick, shape = segmentShape(index, count), color = MaterialTheme.colorScheme.surfaceContainer) {
        ListItem(
            supportingContent = {
                Text(
                    (roles + provider.baseUrl).joinToString(" · "),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingContent = {
                Icon(
                    Icons.Rounded.Cloud,
                    null,
                    tint = if (provider.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                )
            },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Text(provider.name)
        }
    }
}

private fun segmentShape(index: Int, count: Int): RoundedCornerShape {
    val outer = 24.dp
    val inner = 4.dp
    return RoundedCornerShape(
        topStart = if (index == 0) outer else inner,
        topEnd = if (index == 0) outer else inner,
        bottomStart = if (index == count - 1) outer else inner,
        bottomEnd = if (index == count - 1) outer else inner,
    )
}

@Composable
internal fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 8.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
internal fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
    )
}

@Composable
private fun AddProviderButton(onPick: (ProviderPreset) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(top = 8.dp)) {
        TextButton(onClick = { open = true }) {
            Icon(Icons.Rounded.Add, null)
            Text(stringResource(R.string.ai_settings_add_provider), modifier = Modifier.padding(start = 8.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            ProviderPreset.entries.forEach { preset ->
                DropdownMenuItem(
                    text = { Text(if (preset == ProviderPreset.CUSTOM) stringResource(R.string.ai_provider_openai) else preset.displayName) },
                    onClick = {
                        open = false
                        onPick(preset)
                    },
                )
            }
        }
    }
}

@Composable
private fun PickerRow(
    title: String,
    value: String,
    index: Int,
    count: Int,
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Surface(
            onClick = { open = true },
            shape = segmentShape(index, count),
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            ListItem(
                supportingContent = { Text(value, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Text(title)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            content { open = false }
        }
    }
}

@Composable
private fun PickerItem(label: String, selected: Boolean, supporting: String? = null, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Column {
                Text(label)
                supporting?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        trailingIcon = if (selected) ({ Icon(Icons.Rounded.Check, null) }) else null,
        onClick = onClick,
    )
}

/**
 * Provider first, then one of its models. Chat and embedding each get their own pair, so the
 * embedding model can come from a different provider than the chat model.
 */
@Composable
private fun ModelPicker(settings: AiSettings, role: ModelRole, onPick: (ModelRef?) -> Unit) {
    val embedding = role == ModelRole.EMBEDDING
    val providers = if (embedding) settings.embeddingProviders else settings.chatProviders
    val current = if (embedding) settings.resolvedEmbeddingModel else settings.resolvedChatModel
    val currentProvider = current?.let { settings.provider(it.providerId) }
    fun modelsOf(provider: ProviderConfig) = if (embedding) provider.embeddingModels else provider.models
    // Set while asking for a model name the provider has not listed.
    var typingFor by remember { mutableStateOf<ProviderConfig?>(null) }

    val none = stringResource(if (embedding) R.string.ai_settings_none else R.string.ai_settings_not_set)
    // One lazy item: without the Column the two rows would be drawn on top of each other.
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        PickerRow(
            title = stringResource(R.string.ai_settings_provider),
            value = currentProvider?.name ?: none,
            index = 0,
            count = if (currentProvider != null) 2 else 1,
        ) { close ->
            if (embedding) {
                PickerItem(none, selected = current == null) { close(); onPick(null) }
            }
            if (providers.isEmpty()) {
                PickerItem(stringResource(R.string.ai_settings_no_usable_provider), selected = false) { close() }
            }
            providers.forEach { provider ->
                val models = modelsOf(provider)
                PickerItem(
                    label = provider.name,
                    selected = provider.id == currentProvider?.id,
                    supporting = if (models.isEmpty()) stringResource(R.string.ai_settings_provider_no_models) else null,
                ) {
                    close()
                    when {
                        provider.id == currentProvider?.id -> Unit
                        models.isEmpty() -> typingFor = provider
                        else -> onPick(ModelRef(provider.id, models.first()))
                    }
                }
            }
        }
        if (currentProvider != null && current != null) {
            PickerRow(
                title = stringResource(R.string.ai_settings_model),
                value = current.model,
                index = 1,
                count = 2,
            ) { close ->
                // The saved model may have been removed from the provider's list; keep it pickable.
                (modelsOf(currentProvider) + current.model).distinct().forEach { model ->
                    PickerItem(model, selected = model == current.model) { close(); onPick(ModelRef(currentProvider.id, model)) }
                }
                PickerItem(stringResource(R.string.ai_settings_type_model), selected = false) { close(); typingFor = currentProvider }
            }
        }
    }

    typingFor?.let { provider ->
        ModelNameDialog(
            provider = provider.name,
            embedding = embedding,
            onDismiss = { typingFor = null },
            onDone = { name ->
                typingFor = null
                onPick(ModelRef(provider.id, name))
            },
        )
    }
}

@Composable
private fun ModelNameDialog(provider: String, embedding: Boolean, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (embedding) R.string.ai_settings_type_embedding_title else R.string.ai_settings_type_chat_title,
                    provider,
                ),
            )
        },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.ai_provider_model_name)) },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = { onDone(name.trim()) }, enabled = name.isNotBlank()) {
                Text(stringResource(R.string.ai_provider_done))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ai_provider_cancel)) } },
    )
}

/** Indexed books whose vectors are not from the current embedding model, so semantic search skips them. */
private fun staleIndexCount(settings: AiSettings, indexed: List<IndexedBook>): Int {
    val current = settings.resolvedEmbeddingModel ?: return 0
    return indexed.count { book ->
        val model = book.embeddingModel
        val provider = book.embeddingProviderId
        model == null || provider == null || ModelRef(provider, model) != current
    }
}

@Composable
private fun IndexOptionsCard(options: IndexOptions, onChange: ((IndexOptions) -> IndexOptions) -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            var chunk by remember(options.chunkSize) { mutableFloatStateOf(options.chunkSize.toFloat()) }
            Text(stringResource(R.string.ai_settings_chunk_size, chunk.roundToInt()), style = MaterialTheme.typography.bodyMedium)
            ZenSlider(
                value = chunk,
                onValueChange = { chunk = it },
                valueRange = 300f..2000f,
                steps = 16,
                onValueChangeFinished = { onChange { it.copy(chunkSize = (chunk / 100).roundToInt() * 100) } },
            )
            var overlap by remember(options.chunkOverlap) { mutableFloatStateOf(options.chunkOverlap.toFloat()) }
            Text(stringResource(R.string.ai_settings_chunk_overlap, overlap.roundToInt()), style = MaterialTheme.typography.bodyMedium)
            ZenSlider(
                value = overlap,
                onValueChange = { overlap = it },
                valueRange = 0f..400f,
                steps = 7,
                onValueChangeFinished = { onChange { it.copy(chunkOverlap = (overlap / 50).roundToInt() * 50) } },
            )
            var topK by remember(options.topK) { mutableFloatStateOf(options.topK.toFloat()) }
            Text(stringResource(R.string.ai_settings_top_k, topK.roundToInt()), style = MaterialTheme.typography.bodyMedium)
            ZenSlider(
                value = topK,
                onValueChange = { topK = it },
                valueRange = 2f..12f,
                steps = 9,
                onValueChangeFinished = { onChange { it.copy(topK = topK.roundToInt()) } },
            )
            Hint(stringResource(R.string.ai_settings_index_note))
            SwitchRow(stringResource(R.string.ai_settings_use_index), options.useForQuestions) { checked ->
                onChange { it.copy(useForQuestions = checked) }
            }
            SwitchRow(stringResource(R.string.ai_settings_unmetered), options.unmeteredOnly) { checked ->
                onChange { it.copy(unmeteredOnly = checked) }
            }
        }
    }
}

@Composable
internal fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Text(label)
    }
}

@Composable
private fun IndexedBookRow(book: IndexedBook, onDelete: () -> Unit) {
    val status = stringResource(
        when (book.status) {
            IndexStatus.READY -> R.string.ai_settings_status_ready
            IndexStatus.EXTRACTING, IndexStatus.EMBEDDING -> R.string.ai_settings_status_working
            IndexStatus.PAUSED -> R.string.ai_settings_status_paused
            IndexStatus.FAILED -> R.string.ai_settings_status_failed
        },
    )
    val model = book.embeddingModel ?: stringResource(R.string.ai_settings_keyword_only)
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        ListItem(
            supportingContent = {
                Text(pluralStringResource(R.plurals.ai_settings_indexed_summary, book.chunkCount, book.chunkCount, "$model · $status"))
            },
            trailingContent = {
                IconButton(onClick = onDelete) { Icon(Icons.Rounded.Delete, stringResource(R.string.ai_settings_delete_index)) }
            },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Text(book.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
