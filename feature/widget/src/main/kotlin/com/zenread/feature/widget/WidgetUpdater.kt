package com.zenread.feature.widget

import android.content.Context
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import com.zenread.core.common.ApplicationScope
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Keeps the widgets current without polling.
 *
 * - While the process runs and at least one widget is on the home screen, it watches the tables
 *   the widgets read (Room's invalidation tracker, no queries) and the daily goal, waits for
 *   [QUIET_MS] without changes (at most [MAX_WAIT_MS]), then re-reads only the affected widgets'
 *   data and pushes an update only if what they show changed.
 * - [WidgetWork] refreshes after local midnight (date-dependent content) and every few hours as
 *   a fallback.
 *
 * A Glance session that is still open does not run `provideGlance` again on `update`, so each
 * widget also watches [generation] and reloads its data when it moves.
 */
@Singleton
class WidgetUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val data: WidgetDataSource,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val generations = WidgetKind.entries.associateWith { MutableStateFlow(0) }

    /** What each widget kind showed at its last update, to skip updates that change nothing. */
    private val shown = ConcurrentHashMap<WidgetKind, Any>()

    private val lock = Any()
    private var watcher: Job? = null

    internal fun generation(kind: WidgetKind): StateFlow<Int> = generations.getValue(kind).asStateFlow()

    /** Starts watching for changes and schedules the background refreshes; idempotent. */
    fun start() {
        synchronized(lock) {
            if (watcher?.isActive == true) return
            watcher = scope.launch {
                data.changes().coalesce(QUIET_MS, MAX_WAIT_MS).collect { kinds -> refresh(kinds) }
            }
        }
        WidgetWork.schedule(context)
    }

    /** [start] if any widget is on the home screen (called at process start). */
    suspend fun startIfInstalled() {
        if (installed().isNotEmpty()) start()
    }

    /** Stops everything once the last widget is removed. */
    suspend fun stopIfUnused() {
        if (installed().isNotEmpty()) return
        synchronized(lock) {
            watcher?.cancel()
            watcher = null
        }
        shown.clear()
        WidgetWork.cancel(context)
    }

    suspend fun installed(): Set<WidgetKind> {
        val manager = GlanceAppWidgetManager(context)
        return WidgetKind.entries.filterTo(LinkedHashSet()) { manager.getGlanceIds(widgetClass(it)).isNotEmpty() }
    }

    /** Re-reads [kinds] and updates the widgets whose content changed. */
    suspend fun refresh(kinds: Set<WidgetKind> = WidgetKind.entries.toSet()) {
        val manager = GlanceAppWidgetManager(context)
        for (kind in kinds) {
            try {
                val ids = manager.getGlanceIds(widgetClass(kind))
                if (ids.isEmpty()) continue
                val snapshot = snapshot(kind)
                if (shown.put(kind, snapshot) == snapshot) continue
                generations.getValue(kind).update { it + 1 }
                val widget = widget(kind)
                ids.forEach { widget.update(context, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not refresh the $kind widget", e)
            }
        }
    }

    /** A value that changes exactly when the widget's content would. */
    private suspend fun snapshot(kind: WidgetKind): Any = when (kind) {
        WidgetKind.CONTINUE_READING -> listOf(data.continueReading())
        WidgetKind.TODAY -> data.currentDay() to data.todaySummary()
        // The per-widget refresh offset lives in Glance state, so compare the inputs instead.
        WidgetKind.DAILY_QUOTE -> data.currentDay() to data.quoteCandidates().hashCode()
    }

    private fun widgetClass(kind: WidgetKind): Class<out GlanceAppWidget> = when (kind) {
        WidgetKind.CONTINUE_READING -> ContinueReadingWidget::class.java
        WidgetKind.TODAY -> TodayReadingWidget::class.java
        WidgetKind.DAILY_QUOTE -> DailyQuoteWidget::class.java
    }

    private fun widget(kind: WidgetKind): GlanceAppWidget = when (kind) {
        WidgetKind.CONTINUE_READING -> ContinueReadingWidget()
        WidgetKind.TODAY -> TodayReadingWidget()
        WidgetKind.DAILY_QUOTE -> DailyQuoteWidget()
    }

    private companion object {
        const val TAG = "Widgets"

        /** Page turns and stats flushes come in bursts; update once the burst is over. */
        const val QUIET_MS = 5_000L

        /** But at least this often during long reading or listening. */
        const val MAX_WAIT_MS = 60_000L
    }
}

/** Widget code (receivers, workers, Glance) is created by the system, not by Hilt. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun widgetUpdater(): WidgetUpdater

    fun widgetDataSource(): WidgetDataSource

    @ApplicationScope
    fun applicationScope(): CoroutineScope

    companion object {
        fun get(context: Context): WidgetEntryPoint =
            EntryPointAccessors.fromApplication(context.applicationContext, WidgetEntryPoint::class.java)
    }
}
