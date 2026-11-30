package com.zenread.feature.stats

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import com.zenread.core.designsystem.component.EmptyState
import com.zenread.core.designsystem.motion.ZenMotion
import com.zenread.data.stats.DayPeriod
import com.zenread.data.stats.ModeTotal
import com.zenread.data.stats.ReportBook
import com.zenread.data.stats.YearReport
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import java.time.format.TextStyle as DateTextStyle
import java.util.Locale
import kotlinx.serialization.Serializable

/** The yearly reading report (§16); opens on the current year. */
@Serializable
data object YearReportKey : NavKey

/** Entry point for [YearReportKey]. Opening a book works like the ranking on the Stats tab. */
@Composable
fun YearReportScreen(
    onBack: () -> Unit,
    onOpenBook: (Long) -> Unit,
    viewModel: YearReportViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.stats_report_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.stats_report_back))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        val current = state
        if (current == null) {
            Box(Modifier.fillMaxSize().padding(padding), Alignment.Center) { LoadingIndicator() }
        } else {
            val motion = MaterialTheme.motionScheme
            Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
                if (current.years.size > 1) {
                    YearChips(current.years, current.report.year, viewModel::selectYear)
                }
                // Fades only when the year changes; new data for the same year just recomposes.
                AnimatedContent(
                    targetState = current,
                    contentKey = { it.report.year },
                    transitionSpec = { ZenMotion.fadeThrough(motion) },
                    label = "report-year",
                ) { shown ->
                    if (shown.report.isEmpty) {
                        EmptyState(
                            icon = Icons.Rounded.Insights,
                            title = stringResource(R.string.stats_report_empty_title, shown.report.year),
                            body = stringResource(R.string.stats_report_empty_body),
                        )
                    } else {
                        ReportContent(shown, padding.calculateBottomPadding(), onOpenBook)
                    }
                }
            }
        }
    }
}

@Composable
private fun YearChips(years: List<Int>, selected: Int, onSelect: (Int) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(years, key = { it }) { year ->
            FilterChip(
                selected = year == selected,
                onClick = { onSelect(year) },
                label = { Text(stringResource(R.string.stats_report_year, year)) },
            )
        }
    }
}

@Composable
private fun ReportContent(state: YearReportUiState, bottomPadding: Dp, onOpenBook: (Long) -> Unit) {
    val report = state.report
    val locale = Locale.forLanguageTag(LocalLocale.current.toLanguageTag())
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottomPadding + 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "hero") { Hero(report) }
        item(key = "tiles") { Tiles(report, locale) }
        item(key = "months") { MonthsCard(report, locale) }
        item(key = "hours") { HoursCard(report) }
        item(key = "weekdays") { WeekdaysCard(report, state.firstDayOfWeek, locale) }
        if (report.finished.isNotEmpty()) {
            item(key = "finished-title") { SectionTitle(stringResource(R.string.stats_report_finished_title)) }
            items(report.finished, key = { "finished-${it.book.bookId}" }) { finish ->
                val date = LocalDate.ofEpochDay(finish.day).format(locale, "MMMd")
                BookRow(finish.book, stringResource(R.string.stats_report_finished_on, date), onClick = { onOpenBook(finish.book.bookId) })
            }
        }
        if (report.topBooks.isNotEmpty()) {
            item(key = "top-title") { SectionTitle(stringResource(R.string.stats_report_top_books)) }
            itemsIndexed(report.topBooks, key = { _, it -> "top-${it.book.bookId}" }) { index, entry ->
                BookRow(
                    entry.book,
                    formatDuration(entry.totalMs),
                    rank = index + 1,
                    onClick = { onOpenBook(entry.book.bookId) },
                )
            }
        }
    }
}

@Composable
private fun Hero(report: YearReport) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.stats_report_year, report.year), style = MaterialTheme.typography.labelLarge)
            Text(formatDuration(report.totalMs), style = MaterialTheme.typography.displaySmall)
            Text(
                stringResource(R.string.stats_report_split, formatDuration(report.readMs), formatDuration(report.listenMs)),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun Tiles(report: YearReport, locale: Locale) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile(
                Icons.Rounded.CalendarMonth,
                stringResource(R.string.stats_report_days_read),
                pluralStringResource(R.plurals.stats_streak_days, report.daysRead, report.daysRead),
                Modifier.weight(1f),
            )
            StatTile(
                Icons.Rounded.LocalFireDepartment,
                stringResource(R.string.stats_report_longest_streak),
                pluralStringResource(R.plurals.stats_streak_days, report.longestStreak, report.longestStreak),
                Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StatTile(
                Icons.Rounded.TaskAlt,
                stringResource(R.string.stats_finished),
                pluralStringResource(R.plurals.stats_books_count, report.finished.size, report.finished.size),
                Modifier.weight(1f),
            )
            val longest = report.longestDay
            StatTile(
                Icons.Rounded.EventAvailable,
                if (longest == null) {
                    stringResource(R.string.stats_report_longest_day)
                } else {
                    stringResource(R.string.stats_report_longest_day) + " · " + LocalDate.ofEpochDay(longest.day).format(locale, "MMMd")
                },
                if (longest == null) stringResource(R.string.stats_report_none) else formatDuration(longest.totalMs),
                Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp, start = 4.dp))
}

/** Card title, then the selected bar's name and time (or the card's summary when nothing is selected). */
@Composable
private fun ChartHeader(title: String, caption: String, value: String?) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Row(verticalAlignment = Alignment.Bottom) {
        Text(
            caption,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (value != null) Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun MonthsCard(report: YearReport, locale: Locale) {
    var selected by rememberSaveable(report.year) { mutableStateOf<Int?>(null) }
    val colors = chartColors()
    val month = selected?.let { report.months[it] }
    val labels = Month.entries.map { it.getDisplayName(DateTextStyle.SHORT, locale) }
    ChartCard {
        ChartHeader(
            stringResource(R.string.stats_report_months),
            selected?.let { Month.of(it + 1).getDisplayName(DateTextStyle.FULL_STANDALONE, locale) } ?: stringResource(R.string.stats_report_year, report.year),
            formatDuration(month?.totalMs ?: report.totalMs),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LegendDot(colors.read)
            Text(
                "${stringResource(R.string.stats_reading)} ${formatDuration(month?.readMs ?: report.readMs)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            LegendDot(colors.listen)
            Text(
                "${stringResource(R.string.stats_listening)} ${formatDuration(month?.listenMs ?: report.listenMs)}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ReportBarChart(
            bars = report.months,
            labels = labels,
            selected = selected,
            onSelect = { selected = if (selected == it) null else it },
            description = stringResource(R.string.stats_report_months_description, report.year, formatDuration(report.totalMs)),
        )
    }
}

@Composable
private fun HoursCard(report: YearReport) {
    var selected by rememberSaveable(report.year) { mutableStateOf<Int?>(null) }
    val hour = selected
    val favourite = report.favouritePeriod
    ChartCard {
        ChartHeader(
            stringResource(R.string.stats_report_hours),
            when {
                hour != null -> stringResource(R.string.stats_report_hour_range, hour, (hour + 1) % 24)
                favourite != null -> stringResource(R.string.stats_report_most_often, stringResource(favourite.label))
                else -> ""
            },
            hour?.let { formatDuration(report.hours[it]) },
        )
        ReportBarChart(
            bars = report.hours.map { ModeTotal(readMs = it) },
            labels = List(24) { hour -> if (hour % 6 == 0) "$hour" else null },
            selected = selected,
            onSelect = { selected = if (selected == it) null else it },
            description = stringResource(R.string.stats_report_hours_description),
            stacked = false,
            height = 128.dp,
        )
        val periods = report.periods
        Row(Modifier.fillMaxWidth()) {
            DayPeriod.entries.forEach { period ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        stringResource(period.label),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (period == favourite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        formatDuration(periods.getValue(period)),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun WeekdaysCard(report: YearReport, firstDayOfWeek: DayOfWeek, locale: Locale) {
    var selected by rememberSaveable(report.year) { mutableStateOf<Int?>(null) }
    val index = selected
    val order = List(7) { firstDayOfWeek.plus(it.toLong()) }
    val favourite = report.favouriteWeekday
    ChartCard {
        ChartHeader(
            stringResource(R.string.stats_report_weekdays),
            when {
                index != null -> order[index].getDisplayName(DateTextStyle.FULL, locale)
                favourite != null -> stringResource(R.string.stats_report_most_often, favourite.getDisplayName(DateTextStyle.FULL, locale))
                else -> ""
            },
            index?.let { formatDuration(report.weekdays.getValue(order[it])) },
        )
        ReportBarChart(
            bars = order.map { ModeTotal(readMs = report.weekdays.getValue(it)) },
            labels = order.map { it.getDisplayName(DateTextStyle.SHORT, locale) },
            selected = selected,
            onSelect = { selected = if (selected == it) null else it },
            description = stringResource(R.string.stats_report_weekdays_description),
            stacked = false,
            height = 128.dp,
        )
    }
}

@Composable
private fun BookRow(book: ReportBook, summary: String, onClick: () -> Unit, rank: Int? = null) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.clickable(onClick = onClick).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (rank != null) {
                Text(
                    "$rank",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.widthIn(min = 20.dp),
                )
            }
            BookCover(book.title, book.coverPath)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(book.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (book.author.isNotBlank()) {
                    Text(
                        book.author,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(summary, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

private val DayPeriod.label: Int
    get() = when (this) {
        DayPeriod.MORNING -> R.string.stats_report_period_morning
        DayPeriod.AFTERNOON -> R.string.stats_report_period_afternoon
        DayPeriod.EVENING -> R.string.stats_report_period_evening
        DayPeriod.LATE_NIGHT -> R.string.stats_report_period_late_night
    }
