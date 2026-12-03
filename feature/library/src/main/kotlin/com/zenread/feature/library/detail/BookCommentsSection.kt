package com.zenread.feature.library.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.zenread.data.ai.comments.CommentOptions
import com.zenread.feature.library.R

/** The book's AI reader-comment switch, lookahead and reset (docs/ai-comments.md §11.2). */
@Composable
internal fun BookCommentsSection(
    panel: BookCommentsPanel,
    onEnabled: (Boolean) -> Unit,
    onLookahead: (Int) -> Unit,
    onClear: () -> Unit,
) {
    var clearing by rememberSaveable { mutableStateOf(false) }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(vertical = 4.dp)) {
            ListItem(
                supportingContent = {
                    Text(
                        stringResource(
                            if (panel.configured) R.string.detail_comments_summary else R.string.detail_comments_no_model,
                        ),
                    )
                },
                trailingContent = { Switch(checked = panel.enabled, onCheckedChange = onEnabled) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Text(stringResource(R.string.detail_comments))
            }
            if (panel.enabled) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                ) {
                    Text(
                        stringResource(R.string.detail_comments_lookahead, panel.lookahead),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    val range = CommentOptions.LOOKAHEAD_RANGE
                    IconButton(onClick = { onLookahead(panel.lookahead - 1) }, enabled = panel.lookahead > range.first) {
                        Icon(Icons.Rounded.Remove, stringResource(R.string.detail_comments_fewer))
                    }
                    IconButton(onClick = { onLookahead(panel.lookahead + 1) }, enabled = panel.lookahead < range.last) {
                        Icon(Icons.Rounded.Add, stringResource(R.string.detail_comments_more))
                    }
                }
                TextButton(onClick = { clearing = true }, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text(stringResource(R.string.detail_comments_clear))
                }
            }
        }
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text(stringResource(R.string.detail_comments_clear_title)) },
            text = { Text(stringResource(R.string.detail_comments_clear_body)) },
            confirmButton = {
                TextButton(onClick = { clearing = false; onClear() }) { Text(stringResource(R.string.detail_comments_clear)) }
            },
            dismissButton = {
                TextButton(onClick = { clearing = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}
