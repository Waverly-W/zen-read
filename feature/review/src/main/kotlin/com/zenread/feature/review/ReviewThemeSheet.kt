package com.zenread.feature.review

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenread.data.review.ReviewThemes

/** Picks a theme review: one tag, one highlight color, or one book. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReviewThemeSheet(
    themes: ReviewThemes?,
    colorNames: Map<String, String>,
    onPick: (DailyReviewKey) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        if (themes == null) {
            Box(Modifier.fillMaxWidth().padding(32.dp), Alignment.Center) { LoadingIndicator() }
            return@ModalBottomSheet
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Text(
                    stringResource(R.string.review_themes),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
            }
            if (themes.tags.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.review_themes_tags)) }
                item {
                    FlowRow(
                        modifier = Modifier.padding(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        themes.tags.forEach { theme ->
                            AssistChip(
                                onClick = { onPick(DailyReviewKey(tag = theme.tag)) },
                                label = { Text("#${theme.tag} · ${theme.count}") },
                            )
                        }
                    }
                }
            }
            if (themes.colors.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.review_themes_colors)) }
                item {
                    FlowRow(
                        modifier = Modifier.padding(horizontal = 24.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        themes.colors.forEach { theme ->
                            AssistChip(
                                onClick = { onPick(DailyReviewKey(color = theme.color)) },
                                label = { Text("${colorName(theme.color, colorNames)} · ${theme.count}") },
                                leadingIcon = {
                                    Box(Modifier.size(12.dp).clip(CircleShape).background(hexColor(theme.color)))
                                },
                            )
                        }
                    }
                }
            }
            if (themes.books.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.review_themes_books)) }
                items(themes.books, key = { it.bookId }) { book ->
                    ListItem(
                        modifier = Modifier.clickable { onPick(DailyReviewKey(bookId = book.bookId)) },
                        headlineContent = { Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = book.author.takeIf { it.isNotBlank() }?.let { { Text(it, maxLines = 1) } },
                        trailingContent = { Text(pluralStringResource(R.plurals.review_themes_count, book.count, book.count)) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp),
    )
}
