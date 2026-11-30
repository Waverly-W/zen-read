package com.zenread.feature.widget

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.startup.Initializer
import kotlinx.coroutines.launch

/**
 * Starts [WidgetUpdater] in every process start (app opened, widget tapped, sync or listening in
 * the background), if any widget is on the home screen, without touching the shared
 * `Application` class. androidx.startup runs before `Application.onCreate`, where Hilt's
 * component is created, so the start is posted to the main thread and runs right after it.
 */
class WidgetInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).post {
            val entryPoint = try {
                WidgetEntryPoint.get(app)
            } catch (e: IllegalStateException) {
                // Not a Hilt application (e.g. a test harness): no widget updates.
                Log.w("Widgets", "Widget updater not started", e)
                return@post
            }
            entryPoint.applicationScope().launch { entryPoint.widgetUpdater().startIfInstalled() }
        }
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}
