package com.zenread.feature.reader.highlightrules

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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.zenread.core.model.HighlightRule
import com.zenread.core.model.HighlightRuleScope
import com.zenread.core.model.ReadingTheme
import com.zenread.feature.reader.R
import com.zenread.reader.engine.HighlightPreview
import com.zenread.reader.engine.HighlightRulesScript
import com.zenread.reader.engine.ReaderController
import kotlinx.coroutines.delay

/** The page's answer for one pattern and sample; [preview] is null when it could not answer. */
private data class Checked(val pattern: String, val sample: String, val preview: HighlightPreview?)

/**
 * Adds or edits one of the user's rules. The pattern is checked and tried on a sample by the open
 * page itself: its regular expressions are JavaScript's, which differ from Kotlin's.
 */
@Composable
internal fun HighlightRuleEditor(
    initial: HighlightRule,
    controller: ReaderController?,
    theme: ReadingTheme,
    onSave: (HighlightRule) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var pattern by rememberSaveable { mutableStateOf(initial.pattern) }
    var regex by rememberSaveable { mutableStateOf(initial.regex) }
    var scope by rememberSaveable { mutableStateOf(initial.scope) }
    var mark by rememberSaveable { mutableStateOf(initial.style.mark) }
    var tone by rememberSaveable { mutableStateOf(initial.style.tone) }
    val defaultSample = stringResource(R.string.highlight_rules_sample)
    var sample by rememberSaveable { mutableStateOf(defaultSample) }

    val style = initial.style.copy(mark = mark, tone = tone)
    val draft = initial.copy(name = name.trim(), pattern = pattern, regex = regex, scope = scope, style = style)
    val problem = remember(pattern, regex) { HighlightRuleCompiler.problem(draft) }
    val compiled = remember(pattern, regex) { HighlightRuleCompiler.pattern(draft) }

    var checked by remember { mutableStateOf<Checked?>(null) }
    LaunchedEffect(compiled, sample, problem, controller) {
        if (problem != null) return@LaunchedEffect
        // Let the typing settle; each check starts a worker in the page.
        if (checked != null) delay(CHECK_DELAY_MS)
        checked = Checked(compiled, sample, controller?.let { HighlightRulesScript.preview(it, compiled, sample) })
    }
    val current = checked?.takeIf { problem == null && it.pattern == compiled }
    val error = when {
        problem == HighlightRuleProblem.TOO_LONG -> stringResource(R.string.highlight_rules_too_long)
        current?.preview?.error != null -> stringResource(R.string.highlight_rules_invalid, current.preview.error.orEmpty())
        current?.preview?.timedOut == true -> stringResource(R.string.highlight_rules_too_slow)
        else -> null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        // The buttons stay above the keyboard; the fields scroll.
        modifier = Modifier.imePadding(),
        title = {
            Text(stringResource(if (initial.pattern.isEmpty()) R.string.highlight_rules_add else R.string.highlight_rules_edit))
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(MAX_NAME) },
                    label = { Text(stringResource(R.string.highlight_rules_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                HighlightOptions(
                    options = listOf(false to R.string.highlight_rules_keywords, true to R.string.highlight_rules_regex),
                    selected = regex,
                    onSelect = { regex = it },
                )
                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    label = { Text(stringResource(if (regex) R.string.highlight_rules_regex else R.string.highlight_rules_keywords)) },
                    isError = error != null,
                    supportingText = {
                        Text(error ?: stringResource(if (regex) R.string.highlight_rules_regex_hint else R.string.highlight_rules_keywords_hint))
                    },
                    textStyle = if (regex) MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.highlight_rules_scope), style = MaterialTheme.typography.titleSmall)
                HighlightOptions(
                    options = listOf(
                        HighlightRuleScope.ALL to R.string.highlight_rules_scope_all,
                        HighlightRuleScope.BODY to R.string.highlight_rules_scope_body,
                        HighlightRuleScope.TITLE to R.string.highlight_rules_scope_title,
                    ),
                    selected = scope,
                    onSelect = { scope = it },
                )
                Text(stringResource(R.string.highlight_rules_style), style = MaterialTheme.typography.titleSmall)
                HighlightStylePicker(
                    style = style,
                    theme = theme,
                    onChange = {
                        mark = it.mark
                        tone = it.tone
                    },
                )
                OutlinedTextField(
                    value = sample,
                    onValueChange = { sample = it.take(MAX_SAMPLE) },
                    label = { Text(stringResource(R.string.highlight_rules_test)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (sample.isNotEmpty()) {
                    // Matches of an older sample no longer fit the text.
                    val matches = current?.takeIf { it.sample == sample }?.preview?.matches.orEmpty()
                    HighlightSample(sample, matches, style, theme, Modifier.fillMaxWidth())
                    if (current?.preview != null && error == null) {
                        Text(
                            pluralStringResource(R.plurals.highlight_rules_test_result, matches.size, matches.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draft) }, enabled = current != null && error == null) {
                Text(stringResource(R.string.highlight_rules_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.highlight_rules_cancel)) }
        },
    )
}

private const val CHECK_DELAY_MS = 250L
private const val MAX_NAME = 30
private const val MAX_SAMPLE = 500
