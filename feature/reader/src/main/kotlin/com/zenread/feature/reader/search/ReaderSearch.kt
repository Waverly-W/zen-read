package com.zenread.feature.reader.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.zenread.core.designsystem.component.EmptyState
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.feature.reader.R
import com.zenread.reader.engine.ReaderEvent

/** Search field and the hits of the whole book, grouped by chapter. */
@Composable
internal fun SearchSheet(
    state: ReaderSearchState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onOpen: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // A fresh sheet asks for a query; reopening it from the result bar shows the results.
    LaunchedEffect(Unit) { if (!state.active) focus.requestFocus() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxHeight(0.9f).imePadding()) {
            OutlinedTextField(
                value = state.query,
                onValueChange = onQueryChange,
                placeholder = { Text(stringResource(R.string.reader_search_hint)) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (state.query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange(""); focus.requestFocus() }) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.reader_search_clear))
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    keyboard?.hide()
                    onSearch()
                }),
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .focusRequester(focus),
            )
            SearchStatus(state)
            SearchResults(state, onOpen)
        }
    }
}

@Composable
private fun SearchStatus(state: ReaderSearchState) {
    Box(Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 24.dp), Alignment.CenterStart) {
        when {
            state.searching -> LinearProgressIndicator(
                progress = { state.progress },
                modifier = Modifier.fillMaxWidth(),
            )
            state.active && !state.failed && state.hits.isNotEmpty() -> Text(
                pluralStringResource(R.plurals.reader_search_count, state.hits.size, state.hits.size),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SearchResults(state: ReaderSearchState, onOpen: (Int) -> Unit) {
    when {
        state.failed -> EmptyState(
            icon = Icons.Rounded.SearchOff,
            title = stringResource(R.string.reader_search_failed_title),
            body = stringResource(R.string.reader_search_failed_body),
        )
        state.active && !state.searching && state.hits.isEmpty() -> EmptyState(
            icon = Icons.Rounded.SearchOff,
            title = stringResource(R.string.reader_search_empty_title),
            body = stringResource(R.string.reader_search_empty_body, state.searchedQuery.orEmpty()),
        )
        else -> {
            // Hits are numbered across chapters, the way the result bar counts them.
            val rows = remember(state.groups) {
                var index = 0
                state.groups.map { group -> group to group.hits.map { hit -> index++ to hit } }
            }
            val primary = MaterialTheme.colorScheme.primary
            val highlight = remember(primary) { SpanStyle(color = primary, fontWeight = FontWeight.Bold) }
            LazyColumn(Modifier.fillMaxWidth()) {
                rows.forEachIndexed { groupIndex, (group, hits) ->
                    item(key = "chapter-$groupIndex", contentType = "chapter") {
                        Text(
                            group.chapter.ifBlank { stringResource(R.string.reader_search_untitled_chapter) },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp),
                        )
                    }
                    items(hits, key = { (index, _) -> "hit-$index" }, contentType = { "hit" }) { (index, hit) ->
                        Text(
                            remember(hit, highlight) { hit.excerpt(highlight) },
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            color = if (index == state.current) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpen(index) }
                                .padding(horizontal = 24.dp, vertical = 10.dp),
                        )
                        HorizontalDivider(Modifier.padding(horizontal = 24.dp))
                    }
                }
            }
        }
    }
}

private fun ReaderEvent.SearchHit.excerpt(highlight: SpanStyle): AnnotatedString = buildAnnotatedString {
    append(before.trimStart())
    withStyle(highlight) { append(match) }
    append(after.trimEnd())
}

/**
 * Floating bar over the page after opening a hit: steps through the hits, reopens the list
 * or ends the search.
 */
@Composable
internal fun SearchResultBar(
    visible: Boolean,
    state: ReaderSearchState,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onList: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = ZenMotion.enterFromBottom,
        exit = ZenMotion.exitToBottom,
        modifier = modifier,
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 3.dp,
            modifier = Modifier.widthIn(max = 480.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.padding(horizontal = 4.dp),
            ) {
                IconButton(onClick = onList) {
                    Icon(Icons.AutoMirrored.Rounded.List, stringResource(R.string.reader_search_results))
                }
                Text(
                    text = if (state.hits.isEmpty()) {
                        state.searchedQuery.orEmpty()
                    } else {
                        stringResource(R.string.reader_search_position, state.current + 1, state.hits.size)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 160.dp).padding(horizontal = 4.dp),
                )
                IconButton(onClick = onPrevious, enabled = state.hits.isNotEmpty()) {
                    Icon(Icons.Rounded.KeyboardArrowUp, stringResource(R.string.reader_search_previous))
                }
                IconButton(onClick = onNext, enabled = state.hits.isNotEmpty()) {
                    Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.reader_search_next))
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.reader_search_close))
                }
            }
        }
    }
}
