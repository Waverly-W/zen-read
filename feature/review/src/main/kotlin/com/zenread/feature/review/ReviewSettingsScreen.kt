package com.zenread.feature.review

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.zenread.core.designsystem.component.ZenSlider
import com.zenread.data.review.ReviewReminder
import com.zenread.data.review.ReviewRepository
import com.zenread.data.review.ReviewScheduler
import com.zenread.data.review.ReviewSettings
import com.zenread.data.review.ReviewSettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class ReviewSettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: ReviewSettingsRepository,
    private val reviews: ReviewRepository,
) : ViewModel() {
    val settings: StateFlow<ReviewSettings?> = repository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val neverCount: StateFlow<Int> = reviews.observeNeverCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun setDailyCount(count: Int) {
        viewModelScope.launch { repository.setDailyCount(count) }
    }

    fun setReminder(enabled: Boolean, minuteOfDay: Int? = null) {
        viewModelScope.launch {
            repository.setReminder(enabled, minuteOfDay)
            ReviewReminder.apply(context, repository.current())
        }
    }

    fun restoreNever() {
        viewModelScope.launch { reviews.restoreNever() }
    }
}

/** Settings › Daily review: cards per day, the daily reminder, highlights marked "never". */
@Composable
fun ReviewSettingsScreen(
    onBack: () -> Unit,
    viewModel: ReviewSettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val neverCount by viewModel.neverCount.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var canNotify by remember { mutableStateOf(ReviewReminder.canNotify(context)) }
    // Back from the system's notification settings: check again.
    LifecycleResumeEffect(Unit) {
        canNotify = ReviewReminder.canNotify(context)
        onPauseOrDispose {}
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        canNotify = ReviewReminder.canNotify(context)
        if (granted) viewModel.setReminder(true)
    }
    var pickingTime by rememberSaveable { mutableStateOf(false) }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.review_settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.review_back))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        val current = settings ?: return@Scaffold
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item {
                Group(stringResource(R.string.review_settings_section_review)) {
                    CountRow(current.dailyCount, viewModel::setDailyCount)
                    Hint(stringResource(R.string.review_settings_rules))
                }
            }
            item {
                Group(stringResource(R.string.review_settings_section_reminder)) {
                    val on = current.reminderEnabled
                    ListItem(
                        modifier = Modifier.toggleable(value = on, role = Role.Switch) { enable ->
                            when {
                                !enable -> viewModel.setReminder(false)
                                needsPermission(context) -> permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                else -> viewModel.setReminder(true)
                            }
                        },
                        headlineContent = { Text(stringResource(R.string.review_settings_reminder)) },
                        supportingContent = { Text(stringResource(R.string.review_settings_reminder_summary)) },
                        trailingContent = { Switch(checked = on, onCheckedChange = null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                    ListItem(
                        modifier = Modifier.clickable(enabled = on) { pickingTime = true },
                        headlineContent = { Text(stringResource(R.string.review_settings_time)) },
                        trailingContent = {
                            Text(
                                formatTime(context, current.reminderMinuteOfDay),
                                color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                    if (on && !canNotify) {
                        Hint(stringResource(R.string.review_settings_permission_denied))
                        TextButton(
                            onClick = { openNotificationSettings(context) },
                            modifier = Modifier.padding(start = 8.dp),
                        ) { Text(stringResource(R.string.review_settings_open_system)) }
                    }
                }
            }
            item {
                Group(stringResource(R.string.review_settings_section_hidden)) {
                    ListItem(
                        headlineContent = {
                            Text(
                                if (neverCount > 0) {
                                    pluralStringResource(R.plurals.review_settings_never_count, neverCount, neverCount)
                                } else {
                                    stringResource(R.string.review_settings_never_none)
                                },
                            )
                        },
                        trailingContent = if (neverCount > 0) {
                            { TextButton(onClick = viewModel::restoreNever) { Text(stringResource(R.string.review_settings_restore)) } }
                        } else {
                            null
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
        }

        if (pickingTime) {
            TimeDialog(
                minuteOfDay = current.reminderMinuteOfDay,
                onPick = { pickingTime = false; viewModel.setReminder(true, it) },
                onDismiss = { pickingTime = false },
            )
        }
    }
}

@Composable
private fun CountRow(count: Int, onChange: (Int) -> Unit) {
    var shown by remember(count) { mutableIntStateOf(count) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.review_settings_count), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(
                pluralStringResource(R.plurals.review_settings_count_value, shown, shown),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        ZenSlider(
            value = shown.toFloat(),
            onValueChange = { shown = it.roundToInt() },
            valueRange = ReviewScheduler.MIN_COUNT.toFloat()..ReviewScheduler.MAX_COUNT.toFloat(),
            steps = ReviewScheduler.MAX_COUNT - ReviewScheduler.MIN_COUNT - 1,
            onValueChangeFinished = { onChange(shown) },
        )
    }
}

@Composable
private fun TimeDialog(minuteOfDay: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val state = rememberTimePickerState(
        initialHour = minuteOfDay / 60,
        initialMinute = minuteOfDay % 60,
        is24Hour = DateFormat.is24HourFormat(context),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.review_settings_time)) },
        text = { TimePicker(state = state) },
        confirmButton = {
            TextButton(onClick = { onPick(state.hour * 60 + state.minute) }) { Text(stringResource(R.string.review_time_ok)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.review_time_cancel)) }
        },
    )
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(vertical = 8.dp), content = content)
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
    )
}

private fun needsPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED

private fun formatTime(context: Context, minuteOfDay: Int): String {
    val time = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60)
    val pattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else null
    return if (pattern != null) {
        time.format(DateTimeFormatter.ofPattern(pattern))
    } else {
        time.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
    }
}

private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}
