package com.zenread.feature.reader.lookup

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ManageSearch
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import com.mikepenz.markdown.model.rememberMarkdownState
import com.zenread.data.ai.lookup.GlossaryEntry
import com.zenread.data.ai.lookup.GlossaryKind
import com.zenread.data.ai.lookup.Occurrence
import com.zenread.feature.reader.R
import kotlin.math.roundToInt

/** Quick lookup: meaning in context and in the book so far (AI), then earlier mentions. */
@Composable
internal fun LookupSheet(
    state: LookupState,
    configured: Boolean,
    onJump: (cfi: String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState()) {
        SheetHeader(
            icon = { Icon(Icons.AutoMirrored.Rounded.ManageSearch, null, tint = MaterialTheme.colorScheme.primary) },
            title = state.request.term.trim(),
            subtitle = stringResource(R.string.lookup_no_spoilers),
            onDismiss = onDismiss,
        )
        HorizontalDivider()
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            item(key = "answer") { Answer(state, configured, onRetry) }
            item(key = "occurrences-title") {
                Column(Modifier.padding(top = 12.dp)) {
                    Text(stringResource(R.string.lookup_occurrences), style = MaterialTheme.typography.titleSmall)
                    val summary = when {
                        state.scanning -> stringResource(R.string.lookup_scanning)
                        state.occurrenceCount == 0 -> stringResource(R.string.lookup_no_occurrences)
                        else -> pluralStringResource(R.plurals.lookup_occurrence_count, state.occurrenceCount, state.occurrenceCount) +
                            if (state.occurrenceCount > state.occurrences.size) {
                                " · " + stringResource(R.string.lookup_occurrence_shown, state.occurrences.size)
                            } else {
                                ""
                            }
                    }
                    Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            itemsIndexed(state.occurrences, key = { _, o -> o.cfi }) { index, occurrence ->
                OccurrenceRow(occurrence, first = index == 0, onClick = { onJump(occurrence.cfi) })
            }
        }
    }
}

@Composable
private fun Answer(state: LookupState, configured: Boolean, onRetry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            !configured -> Note(stringResource(R.string.lookup_not_configured))
            state.answer.isNotEmpty() -> AnswerMarkdown(state.answer)
            state.generating || state.scanning -> Row(verticalAlignment = Alignment.CenterVertically) {
                LoadingIndicator(Modifier.size(32.dp))
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.lookup_thinking), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        state.error?.let { error ->
            Text(errorText(error), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onRetry) { Text(stringResource(R.string.lookup_retry)) }
        }
        if (configured && !state.generating && !state.scanning && state.error == null && !state.usedIndex) {
            Text(stringResource(R.string.lookup_no_index), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AnswerMarkdown(text: String) {
    val markdownState = rememberMarkdownState(text, retainState = true)
    val type = MaterialTheme.typography
    Markdown(
        markdownState = markdownState,
        typography = markdownTypography(
            h1 = type.titleMedium,
            h2 = type.titleSmall,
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

@Composable
private fun OccurrenceRow(occurrence: Occurrence, first: Boolean, onClick: () -> Unit) {
    val emphasis = MaterialTheme.colorScheme.primary
    val excerpt = remember(occurrence, emphasis) {
        buildAnnotatedString {
            append(occurrence.before.trimStart())
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = emphasis)) { append(occurrence.match) }
            append(occurrence.after.trimEnd())
        }
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val label = listOfNotNull(
                stringResource(R.string.lookup_first_mention).takeIf { first },
                occurrence.chapter.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            if (label.isNotEmpty()) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(excerpt, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Cast and glossary built from the text read so far. */
@Composable
internal fun GlossarySheet(
    state: GlossaryState,
    configured: Boolean,
    currentFraction: Float,
    onRefresh: () -> Unit,
    onLookUp: (GlossaryEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.85f)) {
            SheetHeader(
                icon = { Icon(Icons.Rounded.Groups, null, tint = MaterialTheme.colorScheme.primary) },
                title = stringResource(R.string.lookup_glossary_title),
                subtitle = if (state.entries != null) {
                    stringResource(R.string.lookup_glossary_subtitle, percent(state.fraction))
                } else {
                    stringResource(R.string.lookup_no_spoilers)
                },
                onDismiss = onDismiss,
                action = if (configured && state.entries != null && !state.loading) {
                    { IconButton(onClick = onRefresh) { Icon(Icons.Rounded.Refresh, stringResource(R.string.lookup_glossary_refresh)) } }
                } else {
                    null
                },
            )
            if (state.stale && !state.loading && configured) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.lookup_glossary_stale, percent(currentFraction - state.fraction)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRefresh) { Text(stringResource(R.string.lookup_glossary_refresh)) }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(top = 4.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                val entries = state.entries
                when {
                    state.loading -> CenterColumn {
                        LoadingIndicator()
                        Text(stringResource(R.string.lookup_glossary_loading), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(R.string.lookup_glossary_loading_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    state.error != null -> CenterColumn {
                        Text(errorText(state.error), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        if (configured) FilledTonalButton(onClick = onRefresh) { Text(stringResource(R.string.lookup_retry)) }
                    }
                    entries == null && !configured -> CenterColumn {
                        Text(stringResource(R.string.ai_not_configured_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.ai_not_configured_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    entries == null -> CenterColumn {
                        FilledTonalButton(onClick = onRefresh) { Text(stringResource(R.string.lookup_glossary_build)) }
                    }
                    entries.isEmpty() -> CenterColumn {
                        Text(stringResource(R.string.lookup_glossary_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    else -> GlossaryList(entries, onLookUp)
                }
            }
        }
    }
}

@Composable
private fun GlossaryList(entries: List<GlossaryEntry>, onLookUp: (GlossaryEntry) -> Unit) {
    val groups = remember(entries) { GlossaryKind.entries.mapNotNull { kind -> entries.filter { it.kind == kind }.takeIf { it.isNotEmpty() }?.let { kind to it } } }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), modifier = Modifier.fillMaxWidth()) {
        groups.forEach { (kind, list) ->
            item(key = "kind-${kind.name}") {
                Text(
                    stringResource(kindLabel(kind)),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp),
                )
            }
            items(list, key = { "${kind.name}-${it.name}" }) { entry ->
                ListItem(
                    headlineContent = { Text(entry.name) },
                    supportingContent = entry.note.takeIf { it.isNotBlank() }?.let { { Text(it) } },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.clickable { onLookUp(entry) }.padding(horizontal = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun SheetHeader(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String?,
    onDismiss: () -> Unit,
    action: (@Composable () -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        icon()
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        action?.invoke()
        IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.lookup_close)) }
    }
}

@Composable
private fun CenterColumn(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

@Composable
private fun Note(text: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
    }
}

@Composable
private fun errorText(error: String): String {
    val detail = error.substringAfter('\n', "").trim()
    val summary = stringResource(
        when (error.substringBefore('\n')) {
            "AUTH" -> R.string.ai_error_auth
            "RATE_LIMIT" -> R.string.ai_error_rate_limit
            "NETWORK" -> R.string.ai_error_network
            "SERVER" -> R.string.ai_error_server
            "BAD_REQUEST", "PROTOCOL", "UNSUPPORTED" -> R.string.ai_error_bad_request
            "FILTERED" -> R.string.ai_error_filtered
            "NOT_CONFIGURED" -> R.string.ai_error_not_configured
            else -> R.string.ai_error_other
        },
    )
    return if (detail.isEmpty()) summary else "$summary\n$detail"
}

private fun kindLabel(kind: GlossaryKind) = when (kind) {
    GlossaryKind.CHARACTER -> R.string.lookup_kind_character
    GlossaryKind.PLACE -> R.string.lookup_kind_place
    GlossaryKind.ORGANIZATION -> R.string.lookup_kind_organization
    GlossaryKind.TERM -> R.string.lookup_kind_term
    GlossaryKind.OTHER -> R.string.lookup_kind_other
}

private fun percent(fraction: Float) = (fraction.coerceIn(0f, 1f) * 100).roundToInt()
