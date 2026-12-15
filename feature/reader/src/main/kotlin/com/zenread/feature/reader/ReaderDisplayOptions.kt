package com.zenread.feature.reader

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zenread.core.model.ChineseConversion
import com.zenread.core.model.ColumnLayout
import com.zenread.core.model.PageTurnStyle
import com.zenread.core.model.ReaderSettings

/** Chinese conversion and one-or-two-pages rows of the typography sheet. Both apply to the open book. */
@Composable
internal fun ReaderDisplayOptions(
    settings: ReaderSettings,
    onChange: ((ReaderSettings) -> ReaderSettings) -> Unit,
    /** False for web articles, which always scroll in one column. */
    columns: Boolean = true,
) {
    OptionRow(
        title = R.string.reader_chinese_conversion,
        note = null,
        options = listOf(
            ChineseConversion.OFF to R.string.reader_chinese_off,
            ChineseConversion.SIMPLIFIED_TO_TRADITIONAL to R.string.reader_chinese_s2t,
            ChineseConversion.TRADITIONAL_TO_SIMPLIFIED to R.string.reader_chinese_t2s,
        ),
        selected = settings.chineseConversion,
        onSelect = { value -> onChange { it.copy(chineseConversion = value) } },
    )
    if (columns) OptionRow(
        title = R.string.reader_columns,
        note = if (settings.pageTurn == PageTurnStyle.SCROLL) R.string.reader_columns_scroll else R.string.reader_columns_summary,
        options = listOf(
            ColumnLayout.AUTO to R.string.reader_columns_auto,
            ColumnLayout.SINGLE to R.string.reader_columns_single,
            ColumnLayout.DOUBLE to R.string.reader_columns_double,
        ),
        selected = settings.columnLayout,
        onSelect = { value -> onChange { it.copy(columnLayout = value) } },
    )
}

@Composable
private fun <T> OptionRow(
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
                ) { Text(stringResource(label), maxLines = 1) }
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
