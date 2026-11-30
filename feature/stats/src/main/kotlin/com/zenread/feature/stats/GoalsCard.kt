package com.zenread.feature.stats

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.data.stats.GoalProgress
import com.zenread.data.stats.ReadingGoals
import java.time.DayOfWeek
import java.time.format.TextStyle as DateTextStyle
import java.util.Locale

/**
 * Progress toward the reading goals; opens the goal dialog on tap. Without goals it is a
 * single quiet row inviting the user to set one.
 */
@Composable
internal fun GoalsCard(progress: GoalProgress, firstDayOfWeek: DayOfWeek, locale: Locale, onEdit: () -> Unit) {
    val goals = progress.goals
    if (goals.isEmpty) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                Modifier.clickable(role = Role.Button, onClick = onEdit).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Rounded.Flag, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Text(
                    stringResource(R.string.stats_goals_set),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .clickable(onClickLabel = stringResource(R.string.stats_goals_edit), onClick = onEdit)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            goals.dailyMinutes?.let { DailyGoal(progress, it, firstDayOfWeek, locale) }
            goals.yearlyBooks?.let { YearlyGoal(progress.booksThisYear, it) }
        }
    }
}

@Composable
private fun DailyGoal(progress: GoalProgress, goalMinutes: Int, firstDayOfWeek: DayOfWeek, locale: Locale) {
    val met = progress.dailyFraction >= 1f
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                progress = { progress.dailyFraction },
                modifier = Modifier.size(64.dp),
                strokeWidth = 6.dp,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            if (met) {
                Icon(Icons.Rounded.TaskAlt, null, tint = MaterialTheme.colorScheme.primary)
            } else {
                Text("${(progress.dailyFraction * 100).toInt()}%", style = MaterialTheme.typography.labelLarge)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.stats_goal_today),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (met) {
                    stringResource(R.string.stats_goal_today_met)
                } else {
                    stringResource(
                        R.string.stats_goal_today_progress,
                        formatDuration(progress.todayMs),
                        formatDuration(goalMinutes * 60_000L),
                    )
                },
                style = MaterialTheme.typography.titleMedium,
            )
            WeekDots(progress.week, firstDayOfWeek, locale)
            Text(
                pluralStringResource(R.plurals.stats_goal_week_met, progress.daysMetThisWeek, progress.daysMetThisWeek),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One dot per day of this week: filled when the daily goal was met, outlined when not, faint ahead. */
@Composable
private fun WeekDots(week: List<Boolean?>, firstDayOfWeek: DayOfWeek, locale: Locale) {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        week.forEachIndexed { index, met ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val dot = Modifier.size(10.dp).clip(CircleShape)
                Box(
                    when (met) {
                        true -> dot.background(colors.primary)
                        false -> dot.border(1.5.dp, colors.outline, CircleShape)
                        null -> dot.background(colors.surfaceContainerHighest)
                    },
                )
                Text(
                    firstDayOfWeek.plus(index.toLong()).getDisplayName(DateTextStyle.NARROW, locale),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun YearlyGoal(finished: Int, goal: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.TaskAlt, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Text(
                pluralStringResource(R.plurals.stats_goal_year_progress, goal, finished, goal),
                style = MaterialTheme.typography.titleSmall,
            )
        }
        LinearProgressIndicator(
            progress = { (finished.toFloat() / goal).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
    }
}

/** Sets or clears the daily and yearly goals: presets, "off" or a custom number. */
@Composable
internal fun GoalsDialog(goals: ReadingGoals, onDismiss: () -> Unit, onSave: (ReadingGoals) -> Unit) {
    val daily = rememberGoalField(goals.dailyMinutes, ReadingGoals.DAILY_PRESETS)
    val yearly = rememberGoalField(goals.yearlyBooks, ReadingGoals.YEARLY_PRESETS)
    val dailyValue = daily.value(ReadingGoals.DAILY_RANGE)
    val yearlyValue = yearly.value(ReadingGoals.YEARLY_RANGE)
    val valid = (!daily.custom || dailyValue != null) && (!yearly.custom || yearlyValue != null)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.stats_goals_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                GoalChooser(
                    label = stringResource(R.string.stats_goal_daily_label),
                    note = stringResource(R.string.stats_goal_daily_note),
                    field = daily,
                    presetLabel = { stringResource(R.string.stats_goal_minutes, it) },
                    customHint = stringResource(R.string.stats_goal_custom_minutes),
                    range = ReadingGoals.DAILY_RANGE,
                )
                GoalChooser(
                    label = stringResource(R.string.stats_goal_yearly_label),
                    note = null,
                    field = yearly,
                    presetLabel = { pluralStringResource(R.plurals.stats_books_count, it, it) },
                    customHint = stringResource(R.string.stats_goal_custom_books),
                    range = ReadingGoals.YEARLY_RANGE,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(ReadingGoals(dailyValue, yearlyValue)) }, enabled = valid) {
                Text(stringResource(R.string.stats_goal_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.stats_goal_cancel)) }
        },
    )
}

/** Editing state of one goal: a preset (null = off) or a custom number typed as text. */
private class GoalField(
    val presets: List<Int>,
    preset: MutableState<Int?>,
    custom: MutableState<Boolean>,
    text: MutableState<String>,
) {
    var preset by preset
    var custom by custom
    var text by text

    /** The chosen value; null when off, or when the custom text is not a number in [range]. */
    fun value(range: IntRange): Int? =
        if (custom) text.toIntOrNull()?.takeIf { it in range } else preset
}

@Composable
private fun rememberGoalField(initial: Int?, presets: List<Int>): GoalField {
    val isCustom = initial != null && initial !in presets
    val preset = rememberSaveable { mutableStateOf(initial.takeIf { !isCustom }) }
    val custom = rememberSaveable { mutableStateOf(isCustom) }
    val text = rememberSaveable { mutableStateOf(if (isCustom) initial.toString() else "") }
    return GoalField(presets, preset, custom, text)
}

@Composable
private fun GoalChooser(
    label: String,
    note: String?,
    field: GoalField,
    presetLabel: @Composable (Int) -> String,
    customHint: String,
    range: IntRange,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.titleSmall)
        if (note != null) {
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !field.custom && field.preset == null,
                onClick = { field.custom = false; field.preset = null },
                label = { Text(stringResource(R.string.stats_goal_off)) },
            )
            field.presets.forEach { value ->
                FilterChip(
                    selected = !field.custom && field.preset == value,
                    onClick = { field.custom = false; field.preset = value },
                    label = { Text(presetLabel(value)) },
                )
            }
            FilterChip(
                selected = field.custom,
                onClick = { field.custom = true },
                label = { Text(stringResource(R.string.stats_goal_custom)) },
            )
        }
        AnimatedVisibility(visible = field.custom, enter = ZenMotion.expand, exit = ZenMotion.collapse) {
            val number = field.text.toIntOrNull()
            OutlinedTextField(
                value = field.text,
                onValueChange = { input -> field.text = input.filter(Char::isDigit).take(4) },
                label = { Text(customHint) },
                singleLine = true,
                isError = field.text.isNotEmpty() && (number == null || number !in range),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
