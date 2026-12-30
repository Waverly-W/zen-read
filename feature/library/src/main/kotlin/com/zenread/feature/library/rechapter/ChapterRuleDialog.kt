package com.zenread.feature.library.rechapter

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.zenread.core.model.ChapterRule
import com.zenread.feature.library.R

/** Adds or changes one of the reader's own rules; how many chapters it finds shows in the list. */
@Composable
internal fun ChapterRuleDialog(
    initial: ChapterRule.Custom,
    isNew: Boolean,
    onSave: (ChapterRule.Custom) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var pattern by rememberSaveable { mutableStateOf(initial.pattern) }
    var name by rememberSaveable { mutableStateOf(initial.name) }
    val problem = remember(pattern) { RechapterViewModel.problem(pattern) }
    AlertDialog(
        onDismissRequest = onDismiss,
        // The buttons stay above the keyboard; the fields scroll.
        modifier = Modifier.imePadding(),
        title = { Text(stringResource(if (isNew) R.string.rechapter_add_rule else R.string.rechapter_edit_rule)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                val shown = problem.takeIf { pattern.isNotEmpty() }
                OutlinedTextField(
                    value = pattern,
                    // A line break never matches: rules look at one line at a time.
                    onValueChange = { pattern = it.replace("\n", "") },
                    label = { Text(stringResource(R.string.rechapter_pattern)) },
                    isError = shown != null,
                    supportingText = {
                        Text(
                            when (shown) {
                                PatternProblem.TOO_LONG -> stringResource(R.string.rechapter_pattern_long, ChapterRule.MAX_PATTERN)
                                PatternProblem.SYNTAX, PatternProblem.EMPTY -> stringResource(R.string.rechapter_pattern_syntax)
                                null -> stringResource(R.string.rechapter_pattern_hint)
                            },
                        )
                    },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(MAX_NAME) },
                    label = { Text(stringResource(R.string.rechapter_rule_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!isNew) {
                    TextButton(onClick = onDelete) {
                        Text(stringResource(R.string.rechapter_delete_rule), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(initial.copy(name = name.trim(), pattern = pattern)) }, enabled = problem == null) {
                Text(stringResource(R.string.rechapter_save_rule))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.folder_cancel)) } },
    )
}

private const val MAX_NAME = 40
