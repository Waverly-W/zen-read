package com.zenread.feature.textrules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.model.TextRule
import com.zenread.core.model.TextRuleBook
import com.zenread.core.model.TextRules
import java.util.UUID
import kotlinx.coroutines.launch

/** Settings › Reading › Text rules: every rule, also those for one book. */
@Composable
fun TextRulesScreen(onBack: () -> Unit, viewModel: TextRulesViewModel = hiltViewModel()) {
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<TextRule?>(null) }
    val snackbar = remember { SnackbarHostState() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.text_rules_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.text_rules_back))
                    }
                },
            )
        },
        floatingActionButton = {
            if (rules.orEmpty().size < TextRules.MAX_RULES) AddButton { editing = newRule() }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        RuleList(
            shown = rules.orEmpty(),
            total = rules?.size,
            viewModel = viewModel,
            snackbar = snackbar,
            onEdit = { editing = it },
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding(),
                // Room for the button over the last rule.
                bottom = padding.calculateBottomPadding() + 96.dp,
            ),
            modifier = Modifier.fillMaxSize(),
        )
    }
    editing?.let { rule -> RuleEditor(rule, book = null, viewModel = viewModel, onDismiss = { editing = null }) }
}

/** The rules at work in [book], in a sheet over the reader. Changes show on the page at once. */
@Composable
private fun TextRulesSheet(book: TextRuleBook?, viewModel: TextRulesViewModel, onDismiss: () -> Unit) {
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<TextRule?>(null) }
    val snackbar = remember { SnackbarHostState() }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Box {
            RuleList(
                shown = rules.orEmpty().filter { it.book == null || it.book?.fileHash == book?.fileHash },
                total = rules?.size,
                viewModel = viewModel,
                snackbar = snackbar,
                onEdit = { editing = it },
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
                title = stringResource(R.string.text_rules_title),
            )
            if (rules.orEmpty().size < TextRules.MAX_RULES) {
                Box(Modifier.align(Alignment.BottomEnd).padding(16.dp)) { AddButton { editing = newRule(book = book) } }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
    }
    editing?.let { rule -> RuleEditor(rule, book, viewModel, onDismiss = { editing = null }) }
}

/** Row of the reader's typography sheet; opens the rules for [book] (null for an unsaved preview). */
@Composable
fun TextRulesRow(book: TextRuleBook?, modifier: Modifier = Modifier, viewModel: TextRulesViewModel = hiltViewModel()) {
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf(false) }
    val active = TextRules.forBook(rules.orEmpty(), book?.fileHash.orEmpty()).size
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = { open = true })
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.text_rules_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
            )
            Text(
                if (active == 0) stringResource(R.string.text_rules_entry_none) else stringResource(R.string.text_rules_entry_count, active),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null)
    }
    if (open) TextRulesSheet(book, viewModel, onDismiss = { open = false })
}

/** Row of Settings › Reading. */
@Composable
fun TextRulesEntry(onClick: () -> Unit, modifier: Modifier = Modifier, viewModel: TextRulesViewModel = hiltViewModel()) {
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val active = rules.orEmpty().count { it.enabled }
    Surface(modifier = modifier, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        ListItem(
            onClick = onClick,
            supportingContent = {
                Text(if (active == 0) stringResource(R.string.text_rules_entry_none) else stringResource(R.string.text_rules_entry_count, active))
            },
            trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) { Text(stringResource(R.string.text_rules_title)) }
    }
}

/** The editor for text selected on the page: a new rule that finds [selection]. */
@Composable
fun TextRuleFromSelection(
    selection: String,
    book: TextRuleBook?,
    onDismiss: () -> Unit,
    viewModel: TextRulesViewModel = hiltViewModel(),
) {
    // A rule works inside one paragraph, so it starts from the first one selected.
    val rule = remember(selection, book) {
        val line = selection.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        newRule(pattern = line.take(TextRules.MAX_PATTERN), book = book)
    }
    RuleEditor(rule, book, viewModel, onDismiss, sample = selection.trim())
}

internal fun newRule(pattern: String = "", book: TextRuleBook? = null) =
    TextRule(id = UUID.randomUUID().toString(), pattern = pattern, book = book)

@Composable
private fun RuleEditor(
    rule: TextRule,
    book: TextRuleBook?,
    viewModel: TextRulesViewModel,
    onDismiss: () -> Unit,
    sample: String = "",
) {
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val isNew = rules.orEmpty().none { it.id == rule.id }
    TextRuleEditorDialog(
        initial = rule,
        isNew = isNew,
        book = rule.book ?: book,
        initialSample = sample.take(RulePreview.MAX_SAMPLE),
        full = isNew && rules.orEmpty().size >= TextRules.MAX_RULES,
        onSave = {
            viewModel.save(it)
            onDismiss()
        },
        onDismiss = onDismiss,
    )
}

@Composable
private fun AddButton(onClick: () -> Unit) {
    ExtendedFloatingActionButton(
        onClick = onClick,
        icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
        text = { Text(stringResource(R.string.text_rules_add)) },
    )
}

@Composable
private fun RuleList(
    shown: List<TextRule>,
    /** All rules, also those not shown; null while loading. */
    total: Int?,
    viewModel: TextRulesViewModel,
    snackbar: SnackbarHostState,
    onEdit: (TextRule) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    title: String? = null,
) {
    val scope = rememberCoroutineScope()
    val deleted = stringResource(R.string.text_rules_deleted)
    val undo = stringResource(R.string.text_rules_undo)
    LazyColumn(modifier = modifier, contentPadding = contentPadding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) {
            item(key = "title") {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
        item(key = "summary") {
            Text(
                stringResource(R.string.text_rules_summary),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        if (total != null && total >= TextRules.MAX_RULES) {
            item(key = "full") {
                Text(
                    stringResource(R.string.text_rules_full, TextRules.MAX_RULES),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
        if (total != null && shown.isEmpty()) {
            item(key = "empty") {
                Text(
                    stringResource(R.string.text_rules_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().padding(32.dp),
                )
            }
        }
        itemsIndexed(shown, key = { _, rule -> rule.id }) { index, rule ->
            RuleRow(
                rule = rule,
                above = shown.getOrNull(index - 1),
                below = shown.getOrNull(index + 1),
                onEdit = { onEdit(rule) },
                onToggle = { viewModel.save(rule.copy(enabled = it)) },
                onMove = { viewModel.move(rule, it) },
                onDelete = {
                    val next = shown.getOrNull(index + 1)?.id
                    viewModel.delete(rule)
                    scope.launch {
                        snackbar.currentSnackbarData?.dismiss()
                        if (snackbar.showSnackbar(deleted, undo, withDismissAction = true) == SnackbarResult.ActionPerformed) {
                            viewModel.restore(rule, next)
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun RuleRow(
    rule: TextRule,
    above: TextRule?,
    below: TextRule?,
    onEdit: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onMove: (TextRule) -> Unit,
    onDelete: () -> Unit,
) {
    val invalid = remember(rule) { TextRules.problem(rule) != null }
    val overline = listOfNotNull(
        // Named rules still show what they look for.
        rule.pattern.takeIf { rule.name.isNotBlank() },
        rule.book?.let { stringResource(R.string.text_rules_only_book, it.title) },
        stringResource(R.string.text_rules_regex).takeIf { rule.regex },
    ).joinToString(" · ")
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        ListItem(
            onClick = onEdit,
            overlineContent = if (overline.isEmpty()) {
                null
            } else {
                { Text(overline, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            },
            supportingContent = {
                Text(
                    when {
                        invalid -> stringResource(R.string.text_rules_invalid)
                        rule.hideParagraph -> stringResource(R.string.text_rules_hides_paragraph)
                        rule.replacement.isEmpty() -> stringResource(R.string.text_rules_hides)
                        else -> "→ ${rule.replacement}"
                    },
                    color = if (invalid) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = rule.enabled, onCheckedChange = onToggle)
                    RuleMenu(above, below, onMove, onDelete)
                }
            },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Text(
                rule.name.ifBlank { rule.pattern },
                fontFamily = if (rule.regex && rule.name.isBlank()) FontFamily.Monospace else null,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RuleMenu(above: TextRule?, below: TextRule?, onMove: (TextRule) -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.text_rules_more))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.text_rules_move_up)) },
                enabled = above != null,
                onClick = {
                    open = false
                    above?.let(onMove)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.text_rules_move_down)) },
                enabled = below != null,
                onClick = {
                    open = false
                    below?.let(onMove)
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.text_rules_delete)) },
                onClick = {
                    open = false
                    onDelete()
                },
            )
        }
    }
}
