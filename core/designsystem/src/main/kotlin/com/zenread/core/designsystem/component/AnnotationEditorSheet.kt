package com.zenread.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenread.core.designsystem.R

/**
 * Bottom sheet for an annotation's note and tags, used by the reader and the notes list.
 * Saving an empty note removes it. Like [NoteEditorSheet], plus a [TagEditor].
 *
 * @param knownTags existing tag names, most used first, offered while typing.
 * @param focusTags put the cursor in the tag field instead of the note.
 */
@Composable
fun AnnotationEditorSheet(
    quote: String,
    initialNote: String,
    initialTags: List<String>,
    knownTags: List<String>,
    accent: Color,
    onSave: (note: String, tags: List<String>) -> Unit,
    onDismiss: () -> Unit,
    focusTags: Boolean = false,
) {
    var note by rememberSaveable { mutableStateOf(initialNote) }
    var tags by rememberSaveable(stateSaver = TagListSaver) { mutableStateOf(initialTags) }
    val noteFocus = remember { FocusRequester() }
    val tagFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { (if (focusTags) tagFocus else noteFocus).requestFocus() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        // The fields scroll; the buttons stay pinned below them, above the keyboard, so Save
        // is reachable while tag suggestions take up room.
        Column(
            modifier = Modifier
                .padding(start = 24.dp, end = 24.dp, bottom = 16.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(stringResource(R.string.annotation_editor_title), style = MaterialTheme.typography.titleLarge)
                Row {
                    Box(
                        Modifier
                            .width(4.dp)
                            .height(56.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(accent),
                    )
                    Text(
                        text = quote,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    placeholder = { Text(stringResource(R.string.note_editor_hint)) },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth().focusRequester(noteFocus),
                )
                Text(
                    stringResource(R.string.tags_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TagEditor(
                    tags = tags,
                    onTagsChange = { tags = it },
                    known = knownTags,
                    focusRequester = tagFocus,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
                Button(onClick = { onSave(note, tags) }, modifier = Modifier.padding(start = 8.dp)) {
                    Text(stringResource(R.string.note_editor_save))
                }
            }
        }
    }
}
