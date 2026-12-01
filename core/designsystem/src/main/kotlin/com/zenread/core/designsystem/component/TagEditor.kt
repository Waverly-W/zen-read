package com.zenread.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenread.core.designsystem.R
import com.zenread.core.model.AnnotationTags

/**
 * Edits a set of tags: the current ones as removable chips, a field to type a new one
 * (Enter, or a comma, adds it) and the matching existing tags from [known] as suggestions.
 *
 * @param known existing tag names, most used first.
 */
@Composable
fun TagEditor(
    tags: List<String>,
    onTagsChange: (List<String>) -> Unit,
    known: List<String>,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester = remember { FocusRequester() },
) {
    var input by rememberSaveable { mutableStateOf("") }
    val add = { names: List<String> ->
        if (names.isNotEmpty()) onTagsChange(AnnotationTags.normalizeAll(tags + names, known = known))
    }
    val commit = {
        add(AnnotationTags.split(input))
        input = ""
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (tags.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tags.forEach { tag ->
                    val remove = stringResource(R.string.tags_remove, tag)
                    InputChip(
                        selected = true,
                        onClick = { onTagsChange(tags - tag) },
                        label = { Text(tag, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingIcon = { Icon(Icons.Rounded.Close, null, Modifier.size(InputChipDefaults.IconSize)) },
                        modifier = Modifier.semantics { contentDescription = remove },
                    )
                }
            }
        }
        OutlinedTextField(
            value = input,
            onValueChange = { value ->
                // A typed or pasted separator turns everything before it into tags.
                val separator = value.indexOfLast { it in SEPARATORS }
                if (separator >= 0) {
                    add(AnnotationTags.split(value.substring(0, separator)))
                    input = value.substring(separator + 1)
                } else {
                    input = value
                }
            },
            placeholder = { Text(stringResource(R.string.tags_add_hint)) },
            leadingIcon = { Icon(Icons.Rounded.Sell, null) },
            trailingIcon = {
                if (AnnotationTags.normalize(input) != null) {
                    IconButton(onClick = commit) { Icon(Icons.Rounded.Add, stringResource(R.string.tags_add)) }
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { commit() }),
            modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
        )
        val suggestions = AnnotationTags.suggest(input, known, selected = tags)
        val typed = AnnotationTags.normalize(input)
        val isNew = typed != null && known.none { it.equals(typed, ignoreCase = true) } &&
            tags.none { it.equals(typed, ignoreCase = true) }
        if (suggestions.isNotEmpty() || isNew) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isNew) {
                    SuggestionChip(
                        onClick = commit,
                        label = { Text(stringResource(R.string.tags_new, typed!!), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        icon = { Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)) },
                    )
                }
                suggestions.forEach { name ->
                    SuggestionChip(
                        onClick = {
                            add(listOf(name))
                            input = ""
                        },
                        label = { Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        }
    }
}

private val SEPARATORS = charArrayOf(',', '，', '、', '\n')

/** Saver for a tag list held in `rememberSaveable`. */
val TagListSaver = listSaver<List<String>, String>(save = { it }, restore = { it })
