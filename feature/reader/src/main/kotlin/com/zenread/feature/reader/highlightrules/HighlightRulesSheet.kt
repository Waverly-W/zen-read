package com.zenread.feature.reader.highlightrules

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.core.model.HighlightPreset
import com.zenread.core.model.HighlightRule
import com.zenread.core.model.HighlightRuleSettings
import com.zenread.core.model.ReadingTheme
import com.zenread.feature.reader.R
import com.zenread.reader.engine.ReaderController
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** The built-in rules and the user's own. Changes show in the open book at once. */
@Composable
internal fun HighlightRulesSheet(
    viewModel: HighlightRulesViewModel,
    controller: ReaderController?,
    theme: ReadingTheme,
    preview: Boolean,
    onDismiss: () -> Unit,
) {
    val settings = viewModel.settings.collectAsStateWithLifecycle().value ?: return
    val names by viewModel.names.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<HighlightRule?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val deleted = stringResource(R.string.highlight_rules_deleted)
    val undo = stringResource(R.string.highlight_rules_undo)
    DisposableEffect(viewModel) {
        viewModel.onSheetOpen(true)
        onDispose { viewModel.onSheetOpen(false) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Box {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.highlight_rules_title), style = MaterialTheme.typography.titleLarge)
                    Text(
                        stringResource(R.string.highlight_rules_summary),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    statusText(status)?.let {
                        Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    }
                }

                PresetCard(
                    title = R.string.highlight_rules_dialogue,
                    summary = stringResource(R.string.highlight_rules_dialogue_summary),
                    sample = R.string.highlight_rules_dialogue_sample,
                    preset = settings.dialogue,
                    theme = theme,
                    onChange = { preset -> viewModel.update { it.copy(dialogue = preset) } },
                )
                val people = names
                PresetCard(
                    title = R.string.highlight_rules_names,
                    summary = when {
                        preview -> stringResource(R.string.highlight_rules_names_preview)
                        people == null -> stringResource(R.string.highlight_rules_names_missing)
                        else -> pluralStringResource(
                            R.plurals.highlight_rules_names_ready, people.names.size,
                            people.names.size, (people.fraction * 100).roundToInt(),
                        )
                    },
                    sample = R.string.highlight_rules_names_sample,
                    preset = settings.names,
                    theme = theme,
                    onChange = { preset -> viewModel.update { it.copy(names = preset) } },
                )
                PresetCard(
                    title = R.string.highlight_rules_notes,
                    summary = stringResource(R.string.highlight_rules_notes_summary),
                    sample = R.string.highlight_rules_notes_sample,
                    preset = settings.authorNotes,
                    theme = theme,
                    onChange = { preset -> viewModel.update { it.copy(authorNotes = preset) } },
                )

                Text(
                    stringResource(R.string.highlight_rules_own),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 8.dp, top = 16.dp),
                )
                Text(
                    stringResource(if (settings.rules.isEmpty()) R.string.highlight_rules_empty else R.string.highlight_rules_order),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
                settings.rules.forEachIndexed { index, rule ->
                    key(rule.id) {
                        RuleRow(
                            rule = rule,
                            onEdit = { editing = rule },
                            onToggle = { enabled -> viewModel.update { it.withRule(rule.copy(enabled = enabled)) } },
                            onDelete = {
                                viewModel.update { it.withoutRule(rule.id) }
                                scope.launch {
                                    snackbar.currentSnackbarData?.dismiss()
                                    if (snackbar.showSnackbar(deleted, undo, withDismissAction = true) == SnackbarResult.ActionPerformed) {
                                        viewModel.update { it.restored(rule, index) }
                                    }
                                }
                            },
                        )
                    }
                }
                val full = settings.rules.size >= HighlightRuleSettings.MAX_RULES
                FilledTonalButton(
                    onClick = { editing = HighlightRule(id = UUID.randomUUID().toString(), name = "", pattern = "") },
                    enabled = !full,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Text(
                        if (full) stringResource(R.string.highlight_rules_full, HighlightRuleSettings.MAX_RULES)
                        else stringResource(R.string.highlight_rules_add),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
    }

    editing?.let { rule ->
        HighlightRuleEditor(
            initial = rule,
            controller = controller,
            theme = theme,
            onSave = { saved ->
                editing = null
                viewModel.update { it.withRule(saved) }
            },
            onDismiss = { editing = null },
        )
    }
}

@StringRes
private fun statusText(status: String?): Int? = when (status) {
    null -> null
    "timeout" -> R.string.highlight_rules_status_timeout
    "unsupported" -> R.string.highlight_rules_status_unsupported
    "limited" -> R.string.highlight_rules_status_limited
    "invalid" -> R.string.highlight_rules_status_invalid
    else -> R.string.highlight_rules_status_error
}

/** A built-in rule: switch, and while it is on, its style with a sample. */
@Composable
private fun PresetCard(
    @StringRes title: Int,
    summary: String,
    @StringRes sample: Int,
    preset: HighlightPreset,
    theme: ReadingTheme,
    onChange: (HighlightPreset) -> Unit,
) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            ListItem(
                onClick = { onChange(preset.copy(enabled = !preset.enabled)) },
                supportingContent = { Text(summary) },
                trailingContent = { Switch(checked = preset.enabled, onCheckedChange = null) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) { Text(stringResource(title)) }
            AnimatedVisibility(visible = preset.enabled, enter = ZenMotion.expand, exit = ZenMotion.collapse) {
                Column(
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // The part to mark stands between two bars in the string.
                    val parts = stringResource(sample).split('|')
                    val marked = parts.getOrElse(1) { "" }
                    HighlightSample(
                        text = parts.joinToString(""),
                        ranges = listOf(parts[0].length until parts[0].length + marked.length),
                        style = preset.style,
                        theme = theme,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    HighlightStylePicker(preset.style, theme, onChange = { onChange(preset.copy(style = it)) })
                }
            }
        }
    }
}

@Composable
private fun RuleRow(rule: HighlightRule, onEdit: () -> Unit, onToggle: (Boolean) -> Unit, onDelete: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        ListItem(
            onClick = onEdit,
            overlineContent = if (rule.regex) {
                { Text(stringResource(R.string.highlight_rules_regex)) }
            } else {
                null
            },
            supportingContent = if (rule.name.isBlank()) null else {
                { RulePattern(rule) }
            },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = rule.enabled, onCheckedChange = onToggle)
                    IconButton(onClick = onDelete) { Icon(Icons.Rounded.Delete, stringResource(R.string.highlight_rules_delete)) }
                }
            },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            if (rule.name.isBlank()) RulePattern(rule) else Text(rule.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun RulePattern(rule: HighlightRule) = Text(
    rule.pattern,
    fontFamily = if (rule.regex) FontFamily.Monospace else null,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
)
