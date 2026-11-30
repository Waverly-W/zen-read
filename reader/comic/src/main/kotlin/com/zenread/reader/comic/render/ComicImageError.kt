package com.zenread.reader.comic.render

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenread.reader.comic.R

/**
 * Shown in place of a page that could not be decoded (§5.2): a message, the page's file name and
 * a retry button. Colours follow [background] so it reads on black, white or grey pages.
 */
@Composable
fun ComicImageError(
    name: String,
    background: Color,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val content = if (background.luminance() > 0.5f) Color(0xDE000000) else Color(0xDEFFFFFF)
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Text(
            text = stringResource(R.string.comic_render_page_failed),
            style = MaterialTheme.typography.titleMedium,
            color = content,
            textAlign = TextAlign.Center,
        )
        Text(
            text = name,
            style = MaterialTheme.typography.bodySmall,
            color = content.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.MiddleEllipsis,
        )
        OutlinedButton(onClick = onRetry) {
            Text(stringResource(R.string.comic_render_retry), color = content)
        }
    }
}
