package com.zenread.feature.reader.highlightrules

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.model.BookFormat
import com.zenread.core.model.ReadingTheme
import com.zenread.feature.reader.R
import com.zenread.reader.engine.Cfi
import com.zenread.reader.engine.PageHighlightRule
import com.zenread.reader.engine.ReaderController
import com.zenread.reader.engine.ReaderEvent

/** PDF and comic pages are pictures; coloring their hidden text layer would draw it twice. */
internal fun supportsHighlightRules(format: BookFormat?): Boolean =
    format != null && format != BookFormat.PDF && format != BookFormat.CBZ

/** The rules for the open book in the colors of [theme]; [bookId] is 0 for an article preview. */
@Composable
internal fun rememberHighlightRules(
    bookId: Long,
    format: BookFormat?,
    location: ReaderEvent.Relocated?,
    theme: ReadingTheme,
    viewModel: HighlightRulesViewModel = hiltViewModel(),
): List<PageHighlightRule> {
    LaunchedEffect(viewModel, bookId, location?.cfi) {
        viewModel.onPlace(bookId, location?.cfi?.let(Cfi::collapseToStart), location?.fraction ?: 0f)
    }
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val names by viewModel.names.collectAsStateWithLifecycle()
    return remember(settings, names, format, theme.isDark) {
        settings?.takeIf { supportsHighlightRules(format) }
            ?.let { HighlightRuleCompiler.compile(it, names, theme.isDark) }
            .orEmpty()
    }
}

/** Row of the typography sheet; opens [HighlightRulesSheet]. */
@Composable
internal fun HighlightRulesRow(
    controller: ReaderController?,
    theme: ReadingTheme,
    /** An article that is not saved yet has no glossary. */
    preview: Boolean,
    viewModel: HighlightRulesViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf(false) }
    val enabled = settings?.enabledCount ?: 0
    // Same look as the font row (FontSettingRow).
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = { open = true })
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.highlight_rules_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
            )
            Text(
                if (enabled == 0) stringResource(R.string.highlight_rules_row_off)
                else pluralStringResource(R.plurals.highlight_rules_row_on, enabled, enabled),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null)
    }
    if (open) {
        HighlightRulesSheet(
            viewModel = viewModel,
            controller = controller,
            theme = theme,
            preview = preview,
            onDismiss = { open = false },
        )
    }
}
