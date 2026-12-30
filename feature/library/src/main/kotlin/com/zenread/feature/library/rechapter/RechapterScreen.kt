package com.zenread.feature.library.rechapter

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.zenread.core.model.ChapterRule
import com.zenread.data.library.chapters.RechapterResult
import com.zenread.data.library.txt.ChapterPlan
import com.zenread.data.library.txt.PlannedChapter
import com.zenread.feature.library.R
import java.util.UUID
import kotlinx.serialization.Serializable

/** 重新分章 for a book made from a TXT; [fromReader] when it takes the place of the open reader. */
@Serializable
data class RechapterKey(val bookId: Long, val fromReader: Boolean = false) : NavKey

/** Picks another rule for the chapters of a TXT book, with a preview (docs/txt-chapters.md). */
@Composable
fun RechapterScreen(
    bookId: Long,
    onBack: () -> Unit,
    /** The book has its new chapters. */
    onDone: () -> Unit,
    viewModel: RechapterViewModel = hiltViewModel<RechapterViewModel, RechapterViewModel.Factory>(
        key = "rechapter-$bookId",
        creationCallback = { it.create(bookId) },
    ),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var confirming by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ChapterRule.Custom?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(viewModel) {
        viewModel.results.collect { result ->
            when (result) {
                RechapterResult.Done, RechapterResult.Unchanged -> onDone()
                RechapterResult.InUse -> snackbar.showSnackbar(resources.getString(R.string.rechapter_in_use))
                RechapterResult.NoSpace -> snackbar.showSnackbar(resources.getString(R.string.rechapter_no_space))
                RechapterResult.Failed -> snackbar.showSnackbar(resources.getString(R.string.rechapter_failed))
            }
        }
    }

    // Leaving now could open the book while its file is replaced; it takes a few seconds at most.
    BackHandler(enabled = state.applying) {}

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.rechapter_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !state.applying) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.detail_back))
                    }
                },
            )
        },
        bottomBar = { if (!state.loading && !state.failed) ApplyBar(state, onApply = { confirming = true }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        when {
            state.loading -> Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) { LoadingIndicator() }
            state.failed -> Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), Alignment.Center) {
                Text(stringResource(R.string.rechapter_unreadable), textAlign = TextAlign.Center)
            }
            else -> RulesAndPreview(
                state = state,
                onSelect = viewModel::select,
                onAdd = { editing = ChapterRule.Custom(UUID.randomUUID().toString(), "", "") },
                onEdit = { editing = it },
                contentPadding = padding,
            )
        }
    }

    val plan = state.plan
    if (confirming && plan != null) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(pluralStringResource(R.plurals.rechapter_confirm_title, plan.count, plan.count)) },
            text = { Text(stringResource(R.string.rechapter_confirm_body)) },
            confirmButton = {
                TextButton(onClick = { confirming = false; viewModel.apply() }) { Text(stringResource(R.string.rechapter_apply)) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.folder_cancel)) }
            },
        )
    }
    editing?.let { rule ->
        ChapterRuleDialog(
            initial = rule,
            isNew = state.options.none { it.rule.key == rule.key },
            onSave = { viewModel.saveRule(it); editing = null },
            onDelete = { viewModel.deleteRule(rule); editing = null },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun ApplyBar(state: RechapterUiState, onApply: () -> Unit) {
    val plan = state.plan
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when {
                    state.applying -> stringResource(R.string.rechapter_applying)
                    plan?.isCurrent == true -> stringResource(R.string.rechapter_current)
                    plan != null -> pluralStringResource(R.plurals.rechapter_chapters, plan.count, plan.count)
                    else -> ""
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Button(onClick = onApply, enabled = plan != null && !plan.isCurrent && !state.applying) {
                Text(stringResource(R.string.rechapter_apply))
            }
        }
    }
}

@Composable
private fun RulesAndPreview(
    state: RechapterUiState,
    onSelect: (ChapterRule) -> Unit,
    onAdd: () -> Unit,
    onEdit: (ChapterRule.Custom) -> Unit,
    contentPadding: PaddingValues,
) {
    val chapters = state.plan?.chapters.orEmpty()
    LazyColumn(contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
        item(key = "rules") { SectionTitle(stringResource(R.string.rechapter_rules)) }
        items(state.options, key = { it.rule.key }) { option ->
            RuleRow(
                option = option,
                selected = option.rule.key == state.selected,
                enabled = !state.applying,
                onSelect = { onSelect(option.rule) },
                onEdit = (option.rule as? ChapterRule.Custom)?.let { rule -> { onEdit(rule) } },
            )
        }
        if (state.customCount < ChapterRule.MAX_CUSTOM) {
            item(key = "add") {
                TextButton(onClick = onAdd, enabled = !state.applying, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(stringResource(R.string.rechapter_add_rule), Modifier.padding(start = 8.dp))
                }
            }
        }
        item(key = "preview") {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            SectionTitle(stringResource(R.string.rechapter_preview))
        }
        if (chapters.isEmpty()) {
            item(key = "empty") {
                Text(
                    stringResource(R.string.rechapter_preview_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                )
            }
        }
        items(chapters) { chapter -> ChapterRow(chapter) }
    }
}

@Composable
private fun SectionTitle(text: String) = Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() },
)

@Composable
private fun RuleRow(option: RuleOption, selected: Boolean, enabled: Boolean, onSelect: () -> Unit, onEdit: (() -> Unit)?) {
    val rule = option.rule
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 64.dp)
            .padding(start = 16.dp, end = if (onEdit == null) 24.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled, modifier = Modifier.padding(horizontal = 8.dp))
        Column(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 8.dp)) {
            Text(ruleName(rule), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                ruleSummary(rule),
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = if (rule is ChapterRule.Custom && rule.name.isNotEmpty()) FontFamily.Monospace else null,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Outcome(option.outcome)
        if (onEdit != null) {
            IconButton(onClick = onEdit, enabled = enabled) {
                Icon(Icons.Rounded.Edit, stringResource(R.string.rechapter_edit_rule_named, ruleName(rule)))
            }
        }
    }
}

@Composable
private fun Outcome(outcome: RuleOutcome) {
    val text = when (outcome) {
        RuleOutcome.Scanning -> {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            return
        }
        is RuleOutcome.Found -> countText(outcome.plan)
        RuleOutcome.Nothing -> stringResource(R.string.rechapter_none)
        RuleOutcome.TooSlow -> stringResource(R.string.rechapter_too_slow)
        RuleOutcome.Invalid -> stringResource(R.string.rechapter_invalid)
        RuleOutcome.Failed -> stringResource(R.string.rechapter_error)
    }
    val error = outcome == RuleOutcome.TooSlow || outcome == RuleOutcome.Invalid || outcome == RuleOutcome.Failed
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun countText(plan: ChapterPlan) = pluralStringResource(R.plurals.rechapter_chapters, plan.count, plan.count)

@Composable
private fun ChapterRow(chapter: PlannedChapter) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .padding(start = if (chapter.level > 1) 44.dp else 24.dp, end = 24.dp, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            chapter.title ?: stringResource(R.string.rechapter_before_first),
            style = MaterialTheme.typography.bodyMedium,
            color = if (chapter.title == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            stringResource(R.string.rechapter_chars, chapter.chars),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ruleName(rule: ChapterRule): String = when (rule) {
    ChapterRule.Automatic -> stringResource(R.string.rechapter_rule_auto)
    ChapterRule.Chapters -> stringResource(R.string.rechapter_rule_chapters)
    ChapterRule.Volumes -> stringResource(R.string.rechapter_rule_volumes)
    ChapterRule.Numbers -> stringResource(R.string.rechapter_rule_numbers)
    ChapterRule.Brackets -> stringResource(R.string.rechapter_rule_brackets)
    ChapterRule.English -> stringResource(R.string.rechapter_rule_english)
    ChapterRule.BySize -> stringResource(R.string.rechapter_rule_size)
    is ChapterRule.Custom -> rule.name.ifEmpty { rule.pattern }
}

@Composable
private fun ruleSummary(rule: ChapterRule): String = when (rule) {
    ChapterRule.Automatic -> stringResource(R.string.rechapter_rule_auto_summary)
    ChapterRule.Chapters -> stringResource(R.string.rechapter_rule_chapters_summary)
    ChapterRule.Volumes -> stringResource(R.string.rechapter_rule_volumes_summary)
    ChapterRule.Numbers -> stringResource(R.string.rechapter_rule_numbers_summary)
    ChapterRule.Brackets -> stringResource(R.string.rechapter_rule_brackets_summary)
    ChapterRule.English -> stringResource(R.string.rechapter_rule_english_summary)
    ChapterRule.BySize -> stringResource(R.string.rechapter_rule_size_summary)
    is ChapterRule.Custom -> if (rule.name.isEmpty()) stringResource(R.string.rechapter_rule_custom) else rule.pattern
}
