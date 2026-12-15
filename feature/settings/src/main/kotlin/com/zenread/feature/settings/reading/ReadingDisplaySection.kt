package com.zenread.feature.settings.reading

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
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
import com.zenread.core.model.ReaderSettings
import com.zenread.feature.settings.R

/** Settings → Reading: Chinese conversion and columns (also in the reader's typography sheet). */
@Composable
internal fun DisplaySection(settings: ReaderSettings, onChange: ((ReaderSettings) -> ReaderSettings) -> Unit) {
    Column(
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Choice(
            title = R.string.settings_reading_chinese_conversion,
            summary = R.string.settings_reading_chinese_summary,
            options = listOf(
                ChineseConversion.OFF to R.string.settings_reading_chinese_off,
                ChineseConversion.SIMPLIFIED_TO_TRADITIONAL to R.string.settings_reading_chinese_s2t,
                ChineseConversion.TRADITIONAL_TO_SIMPLIFIED to R.string.settings_reading_chinese_t2s,
            ),
            selected = settings.chineseConversion,
            onSelect = { value -> onChange { it.copy(chineseConversion = value) } },
        )
        Choice(
            title = R.string.settings_reading_columns,
            summary = R.string.settings_reading_columns_summary,
            options = listOf(
                ColumnLayout.AUTO to R.string.settings_reading_columns_auto,
                ColumnLayout.SINGLE to R.string.settings_reading_columns_single,
                ColumnLayout.DOUBLE to R.string.settings_reading_columns_double,
            ),
            selected = settings.columnLayout,
            onSelect = { value -> onChange { it.copy(columnLayout = value) } },
        )
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun <T> Choice(
    @StringRes title: Int,
    @StringRes summary: Int,
    options: List<Pair<T, Int>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Medium,
        )
        Text(
            stringResource(summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            options.forEachIndexed { index, (value, label) ->
                SegmentedButton(
                    selected = selected == value,
                    onClick = { onSelect(value) },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                ) { Text(stringResource(label), maxLines = 1) }
            }
        }
    }
}
