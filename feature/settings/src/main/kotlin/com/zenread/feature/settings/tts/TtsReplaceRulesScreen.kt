package com.zenread.feature.settings.tts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenread.data.tts.BuiltInTtsRule
import com.zenread.data.tts.BuiltInTtsRules
import com.zenread.data.tts.TtsReplaceRule
import com.zenread.data.tts.TtsTextRewriter
import com.zenread.feature.settings.R
import java.util.UUID
import kotlinx.coroutines.launch

/** Entry row on the read-aloud settings page. */
@Composable
internal fun ReplaceRulesEntry(rules: List<TtsReplaceRule>, builtInStates: Map<String, Boolean>, onClick: () -> Unit) {
    val builtIn = BuiltInTtsRules.all.count { BuiltInTtsRules.isEnabled(it, builtInStates) }
    val own = rules.count { it.enabled }
    ListItem(
        onClick = onClick,
        supportingContent = { Text(stringResource(R.string.tts_rules_entry_count, builtIn, own)) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) { Text(stringResource(R.string.tts_rules_title)) }
}

/**
 * Settings › Read aloud › Replacement rules: what the engine hears instead of the book's text.
 * Rules apply top to bottom, each to the result of the one before.
 */
@Composable
internal fun TtsReplaceRulesScreen(
    rules: List<TtsReplaceRule>,
    builtInStates: Map<String, Boolean>,
    onToggleBuiltIn: (String, Boolean) -> Unit,
    onSave: (TtsReplaceRule) -> Unit,
    onDelete: (TtsReplaceRule) -> Unit,
    onRestore: (TtsReplaceRule, Int) -> Unit,
    onMove: (TtsReplaceRule, Int) -> Unit,
    onBack: () -> Unit,
) {
    var editing by remember { mutableStateOf<TtsReplaceRule?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val deleted = stringResource(R.string.tts_rules_deleted)
    val undo = stringResource(R.string.tts_rules_undo)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tts_rules_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.settings_back))
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { editing = TtsReplaceRule(id = UUID.randomUUID().toString(), pattern = "") },
                icon = { Icon(Icons.Rounded.Add, stringResource(R.string.tts_rules_add)) },
                text = { Text(stringResource(R.string.tts_rules_add)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding(),
                // Room for the button over the last rule.
                bottom = padding.calculateBottomPadding() + 96.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    stringResource(R.string.tts_rules_summary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            item { SectionTitle(stringResource(R.string.tts_rules_builtin)) }
            items(BuiltInTtsRules.all, key = BuiltInTtsRule::id) { builtIn ->
                BuiltInRuleRow(
                    rule = builtIn,
                    enabled = BuiltInTtsRules.isEnabled(builtIn, builtInStates),
                    onToggle = { onToggleBuiltIn(builtIn.id, it) },
                )
            }
            item { SectionTitle(stringResource(R.string.tts_rules_own)) }
            if (rules.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.tts_rules_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                    )
                }
            }
            itemsIndexed(rules, key = { _, rule -> rule.id }) { index, rule ->
                RuleRow(
                    rule = rule,
                    canMoveUp = index > 0,
                    canMoveDown = index < rules.lastIndex,
                    onEdit = { editing = rule },
                    onToggle = { onSave(rule.copy(enabled = it)) },
                    onMove = { onMove(rule, it) },
                    onDelete = {
                        onDelete(rule)
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            if (snackbar.showSnackbar(deleted, undo, withDismissAction = true) == SnackbarResult.ActionPerformed) {
                                onRestore(rule, index)
                            }
                        }
                    },
                )
            }
        }
    }

    editing?.let { rule ->
        RuleEditorDialog(
            initial = rule,
            onSave = {
                editing = null
                onSave(it)
            },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun BuiltInRuleRow(rule: BuiltInTtsRule, enabled: Boolean, onToggle: (Boolean) -> Unit) {
    val (name, example) = builtInText(rule)
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        ListItem(
            onClick = { onToggle(!enabled) },
            supportingContent = { Text(stringResource(example)) },
            trailingContent = { Switch(checked = enabled, onCheckedChange = null) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) { Text(stringResource(name)) }
    }
}

/** Name and example for a built-in rule. */
private fun builtInText(rule: BuiltInTtsRule): Pair<Int, Int> = when (rule) {
    BuiltInTtsRules.RANGE_TO -> R.string.tts_builtin_range_to to R.string.tts_builtin_range_to_example
    BuiltInTtsRules.NOTE_MARKERS -> R.string.tts_builtin_note_markers to R.string.tts_builtin_note_markers_example
    BuiltInTtsRules.LINKS -> R.string.tts_builtin_links to R.string.tts_builtin_links_example
    BuiltInTtsRules.EMOJI -> R.string.tts_builtin_emoji to R.string.tts_builtin_emoji_example
    BuiltInTtsRules.TILDE_STAR -> R.string.tts_builtin_tilde_star to R.string.tts_builtin_tilde_star_example
    BuiltInTtsRules.REPEATED_PUNCTUATION -> R.string.tts_builtin_repeated_punctuation to R.string.tts_builtin_repeated_punctuation_example
    BuiltInTtsRules.SYMBOL_RUNS -> R.string.tts_builtin_symbol_runs to R.string.tts_builtin_symbol_runs_example
    BuiltInTtsRules.BRACKET_NOTES -> R.string.tts_builtin_bracket_notes to R.string.tts_builtin_bracket_notes_example
    BuiltInTtsRules.AUTHOR_NOTES -> R.string.tts_builtin_author_notes to R.string.tts_builtin_author_notes_example
    else -> error("Unknown built-in rule ${rule.id}")
}

@Composable
private fun RuleRow(
    rule: TtsReplaceRule,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onEdit: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onMove: (Int) -> Unit,
    onDelete: () -> Unit,
) {
    val invalid = remember(rule) { rule.problem() != null }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        ListItem(
            onClick = onEdit,
            supportingContent = {
                Text(
                    when {
                        invalid -> stringResource(R.string.tts_rules_invalid)
                        rule.replacement.isEmpty() -> stringResource(R.string.tts_rules_to_nothing)
                        else -> "→ ${rule.replacement}"
                    },
                    color = if (invalid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            overlineContent = if (rule.regex) {
                { Text(stringResource(R.string.tts_rules_regex)) }
            } else {
                null
            },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = rule.enabled, onCheckedChange = onToggle)
                    RuleMenu(canMoveUp, canMoveDown, onMove, onDelete)
                }
            },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Text(
                rule.pattern,
                fontFamily = if (rule.regex) FontFamily.Monospace else null,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RuleMenu(canMoveUp: Boolean, canMoveDown: Boolean, onMove: (Int) -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.tts_rules_more))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.tts_rules_move_up)) },
                enabled = canMoveUp,
                onClick = {
                    open = false
                    onMove(-1)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.tts_rules_move_down)) },
                enabled = canMoveDown,
                onClick = {
                    open = false
                    onMove(1)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.tts_rules_delete)) },
                onClick = {
                    open = false
                    onDelete()
                },
            )
        }
    }
}

@Composable
private fun RuleEditorDialog(initial: TtsReplaceRule, onSave: (TtsReplaceRule) -> Unit, onDismiss: () -> Unit) {
    var pattern by rememberSaveable { mutableStateOf(initial.pattern) }
    var replacement by rememberSaveable { mutableStateOf(initial.replacement) }
    var regex by rememberSaveable { mutableStateOf(initial.regex) }
    var sample by rememberSaveable { mutableStateOf("") }
    val draft = initial.copy(pattern = pattern, replacement = replacement, regex = regex, enabled = true)
    val problem = remember(pattern, replacement, regex) { draft.problem() }
    val showProblem = pattern.isNotEmpty() && problem != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(if (initial.pattern.isEmpty()) R.string.tts_rules_add else R.string.tts_rules_edit))
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    label = { Text(stringResource(R.string.tts_rules_pattern)) },
                    isError = showProblem,
                    supportingText = if (showProblem) {
                        { Text(stringResource(R.string.tts_rules_pattern_invalid, problem.orEmpty())) }
                    } else {
                        null
                    },
                    textStyle = if (regex) MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = replacement,
                    onValueChange = { replacement = it },
                    label = { Text(stringResource(R.string.tts_rules_replacement)) },
                    supportingText = {
                        Text(stringResource(if (regex) R.string.tts_rules_replacement_hint_regex else R.string.tts_rules_replacement_hint))
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                ListItem(
                    onClick = { regex = !regex },
                    supportingContent = { Text(stringResource(R.string.tts_rules_regex_summary)) },
                    trailingContent = { Switch(checked = regex, onCheckedChange = null) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) { Text(stringResource(R.string.tts_rules_regex)) }
                OutlinedTextField(
                    value = sample,
                    onValueChange = { sample = it },
                    label = { Text(stringResource(R.string.tts_rules_test)) },
                    placeholder = { Text(stringResource(R.string.tts_rules_test_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (sample.isNotEmpty() && problem == null) {
                    val result = remember(sample, pattern, replacement, regex) {
                        TtsTextRewriter(listOf(draft)).rewrite(sample).text
                    }
                    Text(
                        stringResource(R.string.tts_rules_test_result, result),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draft.copy(enabled = initial.enabled || initial.pattern.isEmpty())) }, enabled = problem == null) {
                Text(stringResource(R.string.tts_rules_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.tts_rules_cancel)) }
        },
    )
}
