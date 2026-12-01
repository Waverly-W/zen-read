package com.zenread.feature.reader.aids

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zenread.core.model.ProgressInfo
import com.zenread.core.model.ReaderClock
import com.zenread.core.model.ReaderSettings
import com.zenread.feature.reader.R

/** Reading-aid rows of the typography sheet (docs/reading-aids.md); they apply to the open book. */
@Composable
internal fun ReadingAidOptions(
    settings: ReaderSettings,
    onChange: ((ReaderSettings) -> ReaderSettings) -> Unit,
) {
    ChoiceRow(
        title = R.string.reading_aids_progress,
        note = R.string.reading_aids_progress_note,
        options = listOf(
            ProgressInfo.OFF to R.string.reading_aids_progress_off,
            ProgressInfo.TIME_LEFT to R.string.reading_aids_progress_time,
            ProgressInfo.PAGES_LEFT to R.string.reading_aids_progress_pages,
            ProgressInfo.PERCENT to R.string.reading_aids_progress_percent,
        ),
        selected = settings.progressInfo,
        onSelect = { value -> onChange { it.copy(progressInfo = value) } },
    )
    ChoiceRow(
        title = R.string.reading_aids_clock,
        note = null,
        options = listOf(
            ReaderClock.OFF to R.string.reading_aids_clock_off,
            ReaderClock.TIME to R.string.reading_aids_clock_time,
            ReaderClock.TIME_AND_BATTERY to R.string.reading_aids_clock_battery,
        ),
        selected = settings.clock,
        onSelect = { value -> onChange { it.copy(clock = value) } },
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = settings.focusMode,
                role = Role.Switch,
                onValueChange = { checked -> onChange { it.copy(focusMode = checked) } },
            ),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.reading_aids_focus),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
            )
            Text(
                stringResource(R.string.reading_aids_focus_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(16.dp))
        // The row handles the toggle, so the switch itself is not separately focusable.
        Switch(checked = settings.focusMode, onCheckedChange = null)
    }
}

@Composable
private fun <T> ChoiceRow(
    @StringRes title: Int,
    @StringRes note: Int?,
    options: List<Pair<T, Int>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Medium,
        )
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, (value, label) ->
                SegmentedButton(
                    selected = selected == value,
                    onClick = { onSelect(value) },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                    // Four labels share one row; the selected icon would crowd them out.
                    icon = {},
                ) { Text(stringResource(label), maxLines = 1, style = MaterialTheme.typography.labelMedium) }
            }
        }
        if (note != null) {
            Text(
                stringResource(note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
