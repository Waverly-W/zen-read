package com.zenread.feature.widget

import android.content.Intent
import javax.inject.Inject

/** Used by `ZenReadActivity`: the checked [WidgetLink] in an intent, if it came from a widget. */
class WidgetLaunches @Inject constructor(private val data: WidgetDataSource) {
    /** Cheap check, no database: does [intent] carry a widget link at all? */
    fun isWidgetIntent(intent: Intent?): Boolean = intent?.action == WidgetLinks.ACTION

    /** The link with an unknown book replaced by the library; null for other intents. */
    suspend fun resolve(intent: Intent?): WidgetLink? = WidgetLinks.parse(intent)?.let { data.validate(it) }
}
