package com.zenread.feature.textrules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenread.core.model.TextRule
import com.zenread.core.model.TextRuleBook
import com.zenread.core.model.TextRuleProblem
import com.zenread.core.model.TextRules
import kotlinx.coroutines.delay

/** Edits [initial]. [book] is the book the rule can be limited to; null offers no choice. */
@Composable
internal fun TextRuleEditorDialog(
    initial: TextRule,
    isNew: Boolean,
    book: TextRuleBook?,
    initialSample: String,
    /** No room for another rule: it can be tried but not saved. */
    full: Boolean,
    onSave: (TextRule) -> Unit,
    onDismiss: () -> Unit,
) {
    var pattern by rememberSaveable { mutableStateOf(initial.pattern) }
    var replacement by rememberSaveable { mutableStateOf(initial.replacement) }
    var paragraph by rememberSaveable { mutableStateOf(initial.hideParagraph) }
    var regex by rememberSaveable { mutableStateOf(initial.regex) }
    var onlyBook by rememberSaveable { mutableStateOf(initial.book != null) }
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var sample by rememberSaveable { mutableStateOf(initialSample) }
    val draft = initial.copy(
        pattern = pattern,
        replacement = if (paragraph) "" else replacement,
        hideParagraph = paragraph,
        regex = regex,
        book = book.takeIf { onlyBook },
        name = name.trim(),
    )
    val problem = remember(draft) { TextRules.problem(draft) }
    val mono = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace)

    AlertDialog(
        onDismissRequest = onDismiss,
        // The buttons stay above the keyboard; the fields scroll.
        modifier = Modifier.imePadding(),
        title = { Text(stringResource(if (isNew) R.string.text_rules_add else R.string.text_rules_edit)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                val shownProblem = problem.takeIf { pattern.isNotEmpty() }
                val inReplacement = shownProblem is TextRuleProblem.NoGroup ||
                    (shownProblem == TextRuleProblem.TooLong && pattern.length <= TextRules.MAX_PATTERN)
                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    label = { Text(stringResource(R.string.text_rules_pattern)) },
                    isError = shownProblem != null && !inReplacement,
                    supportingText = if (shownProblem != null && !inReplacement) {
                        { Text(problemText(shownProblem)) }
                    } else {
                        null
                    },
                    textStyle = if (regex) mono else MaterialTheme.typography.bodyLarge,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                Choice(
                    first = stringResource(R.string.text_rules_action_replace),
                    second = stringResource(R.string.text_rules_action_paragraph),
                    secondSelected = paragraph,
                    onSelect = { paragraph = it },
                )
                if (!paragraph) {
                    OutlinedTextField(
                        value = replacement,
                        onValueChange = { replacement = it },
                        label = { Text(stringResource(R.string.text_rules_replacement)) },
                        isError = inReplacement,
                        supportingText = {
                            Text(
                                when {
                                    shownProblem != null && inReplacement -> problemText(shownProblem)
                                    regex -> stringResource(R.string.text_rules_replacement_hint_regex)
                                    else -> stringResource(R.string.text_rules_replacement_hint)
                                },
                            )
                        },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (book != null) {
                    Choice(
                        first = stringResource(R.string.text_rules_all_books),
                        second = stringResource(R.string.text_rules_this_book),
                        secondSelected = onlyBook,
                        onSelect = { onlyBook = it },
                    )
                }
                ListItem(
                    onClick = { regex = !regex },
                    supportingContent = { Text(stringResource(R.string.text_rules_regex_summary)) },
                    trailingContent = { Switch(checked = regex, onCheckedChange = null) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) { Text(stringResource(R.string.text_rules_regex)) }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(MAX_NAME) },
                    label = { Text(stringResource(R.string.text_rules_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = sample,
                    onValueChange = { sample = it.take(RulePreview.MAX_SAMPLE) },
                    label = { Text(stringResource(R.string.text_rules_test)) },
                    placeholder = { Text(stringResource(R.string.text_rules_test_hint)) },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (sample.isNotBlank() && problem == null) Preview(sample, draft.copy(enabled = true))
                if (full) {
                    Text(
                        stringResource(R.string.text_rules_full, TextRules.MAX_RULES),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draft) }, enabled = problem == null && !full) {
                Text(stringResource(R.string.text_rules_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.text_rules_cancel)) }
        },
    )
}

@Composable
private fun Choice(first: String, second: String, secondSelected: Boolean, onSelect: (Boolean) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        listOf(first, second).forEachIndexed { index, label ->
            SegmentedButton(
                selected = secondSelected == (index == 1),
                onClick = { onSelect(index == 1) },
                shape = SegmentedButtonDefaults.itemShape(index, 2),
            ) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/** What the page would show for [sample]. */
@Composable
private fun Preview(sample: String, rule: TextRule) {
    val result by produceState<Result<String?>?>(null, sample, rule) {
        // Wait for a pause in typing.
        delay(PREVIEW_DELAY_MS)
        value = Result.success(RulePreview.run(sample, rule))
    }
    val shown = result ?: return
    val text = shown.getOrNull()
    Text(
        when {
            text == null -> stringResource(R.string.text_rules_test_slow)
            text == sample -> stringResource(R.string.text_rules_test_no_match)
            text.isBlank() -> stringResource(R.string.text_rules_test_nothing)
            else -> stringResource(R.string.text_rules_test_result, text)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = if (text == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun problemText(problem: TextRuleProblem): String = when (problem) {
    TextRuleProblem.Empty -> stringResource(R.string.text_rules_problem_empty)
    TextRuleProblem.TooLong ->
        stringResource(R.string.text_rules_problem_long, TextRules.MAX_PATTERN, TextRules.MAX_REPLACEMENT)
    is TextRuleProblem.Syntax -> stringResource(R.string.text_rules_problem_syntax, problem.message)
    is TextRuleProblem.Unsupported -> stringResource(R.string.text_rules_problem_unsupported, problem.part)
    is TextRuleProblem.NoGroup -> stringResource(R.string.text_rules_problem_group, problem.group)
}

private const val MAX_NAME = 40
private const val PREVIEW_DELAY_MS = 250L
