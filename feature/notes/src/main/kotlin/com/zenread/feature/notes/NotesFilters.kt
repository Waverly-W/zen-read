package com.zenread.feature.notes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FilterListOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenread.core.designsystem.component.defaultHighlightColorName
import com.zenread.core.designsystem.component.highlightColorName
import com.zenread.core.designsystem.component.highlightComposeColor
import com.zenread.core.model.HighlightColor

/** Search field in place of the title bar, like the library's. */
@Composable
internal fun NotesSearchBar(query: String, onQueryChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.notes_search_close))
            }
        },
        title = {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text(stringResource(R.string.notes_search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        actions = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange(""); focus.requestFocus() }) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.notes_search_clear))
                }
            }
        },
    )
}

/**
 * One row of filter chips: clear (when anything is filtered), with notes only, and drop-down
 * chips for books, colors and tags that allow several choices each.
 */
@Composable
internal fun NotesFilterBar(
    library: NotesLibrary,
    colorNames: Map<String, String>,
    onToggleBook: (Long) -> Unit,
    onToggleColor: (String) -> Unit,
    onToggleTag: (String) -> Unit,
    onNotesOnly: (Boolean) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val filter = library.filter
    val hasChoices = filter.bookIds.isNotEmpty() || filter.colors.isNotEmpty() || filter.tags.isNotEmpty() || filter.notesOnly
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (hasChoices) {
            item(key = "clear") {
                AssistChip(
                    onClick = onClear,
                    label = { Text(stringResource(R.string.notes_filter_clear)) },
                    leadingIcon = { Icon(Icons.Rounded.FilterListOff, null, Modifier.size(FilterChipDefaults.IconSize)) },
                )
            }
        }
        item(key = "notes") {
            FilterChip(
                selected = filter.notesOnly,
                onClick = { onNotesOnly(!filter.notesOnly) },
                label = { Text(stringResource(R.string.notes_filter_notes_only)) },
                leadingIcon = if (filter.notesOnly) {
                    { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                } else {
                    null
                },
            )
        }
        if (library.books.size > 1) {
            item(key = "books") {
                val selected = library.books.filter { it.id in filter.bookIds }
                DropdownChip(
                    label = when (selected.size) {
                        0 -> stringResource(R.string.notes_filter_book)
                        1 -> selected.single().title
                        else -> pluralStringResource(R.plurals.notes_filter_books, selected.size, selected.size)
                    },
                    selected = selected.isNotEmpty(),
                ) {
                    library.books.forEach { book ->
                        CheckItem(text = book.title, checked = book.id in filter.bookIds, onClick = { onToggleBook(book.id) })
                    }
                }
            }
        }
        if (library.colors.size > 1) {
            item(key = "colors") {
                val selected = library.colors.filter { it in filter.colors.map(String::uppercase) }
                DropdownChip(
                    label = when (selected.size) {
                        0 -> stringResource(R.string.notes_filter_color)
                        1 -> highlightColorName(selected.single(), colorNames)
                        else -> pluralStringResource(R.plurals.notes_filter_colors, selected.size, selected.size)
                    },
                    selected = selected.isNotEmpty(),
                    leading = selected.singleOrNull()?.let { hex -> { ColorDot(hex) } },
                ) {
                    library.colors.forEach { hex ->
                        CheckItem(
                            text = highlightColorName(hex, colorNames),
                            checked = hex in selected,
                            onClick = { onToggleColor(hex) },
                            leading = { ColorDot(hex) },
                        )
                    }
                }
            }
        }
        if (library.tags.isNotEmpty()) {
            item(key = "tags") {
                val chosen = filter.tags.map(String::lowercase).toSet()
                val selected = library.tags.filter { it.name.lowercase() in chosen }
                DropdownChip(
                    label = when (selected.size) {
                        0 -> stringResource(R.string.notes_filter_tag)
                        1 -> selected.single().name
                        else -> pluralStringResource(R.plurals.notes_filter_tags, selected.size, selected.size)
                    },
                    selected = selected.isNotEmpty(),
                ) {
                    library.tags.forEach { tag ->
                        CheckItem(
                            text = stringResource(R.string.notes_filter_tag_count, tag.name, tag.count),
                            checked = tag.name.lowercase() in chosen,
                            onClick = { onToggleTag(tag.name) },
                        )
                    }
                }
            }
        }
    }
}

/** A filter chip that opens a multi-choice menu; the menu stays open while choosing. */
@Composable
private fun DropdownChip(
    label: String,
    selected: Boolean,
    leading: (@Composable () -> Unit)? = null,
    items: @Composable () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selected,
            onClick = { open = true },
            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 0.dp)) },
            leadingIcon = leading,
            trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(FilterChipDefaults.IconSize)) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) { items() }
    }
}

@Composable
private fun CheckItem(text: String, checked: Boolean, onClick: () -> Unit, leading: (@Composable () -> Unit)? = null) {
    DropdownMenuItem(
        text = { Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        onClick = onClick,
        leadingIcon = leading,
        trailingIcon = if (checked) {
            { Icon(Icons.Rounded.Check, null) }
        } else {
            null
        },
    )
}

@Composable
internal fun ColorDot(hex: String, size: Int = 16) {
    Box(Modifier.size(size.dp).background(highlightComposeColor(hex), CircleShape))
}

/** Names for the five highlight colors; a blank name goes back to the plain color name. */
@Composable
internal fun ColorNamesDialog(
    names: Map<String, String>,
    onSave: (Map<String, String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val edited = remember {
        mutableStateMapOf<String, String>().apply {
            HighlightColor.entries.forEach { put(it.hex, names[it.hex].orEmpty()) }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.notes_color_names)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.notes_color_names_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HighlightColor.entries.forEach { color ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ColorDot(color.hex, size = 24)
                        OutlinedTextField(
                            value = edited[color.hex].orEmpty(),
                            onValueChange = { edited[color.hex] = it.take(20) },
                            placeholder = { Text(defaultHighlightColorName(color.hex)) },
                            singleLine = true,
                            modifier = Modifier.padding(start = 12.dp).fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(edited.toMap()) }) { Text(stringResource(R.string.notes_color_names_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}
