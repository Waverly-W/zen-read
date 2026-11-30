package com.zenread.feature.widget

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Where a widget tap should take the app. The app (`MainActivity` / `ZenReadApp`) turns it into a
 * back-stack push or a tab switch; this module only builds and reads the intent.
 */
sealed interface WidgetLink {
    /** Open the reader; [cfi] null resumes at the saved position. */
    data class Book(val bookId: Long, val cfi: String? = null) : WidgetLink

    data object Stats : WidgetLink

    data object Library : WidgetLink
}

/** The intent contract between the widgets and `MainActivity`. */
object WidgetLinks {
    const val ACTION = "com.zenread.action.OPEN_FROM_WIDGET"
    const val EXTRA_TARGET = "com.zenread.widget.TARGET"
    const val EXTRA_BOOK_ID = "com.zenread.widget.BOOK_ID"
    const val EXTRA_CFI = "com.zenread.widget.CFI"

    internal const val TARGET_BOOK = "book"
    internal const val TARGET_STATS = "stats"
    internal const val TARGET_LIBRARY = "library"

    /** Longest location accepted from an intent; real CFIs are far shorter. */
    internal const val MAX_CFI_LENGTH = 4096

    /**
     * An explicit intent for the app's launcher activity. It uses its own action (not MAIN) and
     * SINGLE_TOP | CLEAR_TOP, so a running app gets it in `onNewIntent` instead of the system just
     * bringing the task to the front and dropping the extras.
     */
    fun intent(context: Context, link: WidgetLink): Intent {
        val launcher = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component
            ?: ComponentName(context.packageName, "${context.packageName}.MainActivity")
        return Intent(ACTION).apply {
            component = launcher
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            when (link) {
                is WidgetLink.Book -> {
                    putExtra(EXTRA_TARGET, TARGET_BOOK)
                    putExtra(EXTRA_BOOK_ID, link.bookId)
                    link.cfi?.let { putExtra(EXTRA_CFI, it) }
                }
                WidgetLink.Stats -> putExtra(EXTRA_TARGET, TARGET_STATS)
                WidgetLink.Library -> putExtra(EXTRA_TARGET, TARGET_LIBRARY)
            }
        }
    }

    /** The link in [intent], or null when it did not come from a widget. Does not check the book exists. */
    fun parse(intent: Intent?): WidgetLink? {
        if (intent == null) return null
        // The activity is exported, so any app can send this; read defensively.
        val extras = runCatching { intent.extras }.getOrNull()
        return parse(
            action = intent.action,
            target = extras?.getString(EXTRA_TARGET),
            bookId = extras?.getLong(EXTRA_BOOK_ID, 0L) ?: 0L,
            cfi = extras?.getString(EXTRA_CFI),
        )
    }

    /** Pure part of [parse]. A malformed book link falls back to the library. */
    fun parse(action: String?, target: String?, bookId: Long, cfi: String?): WidgetLink? {
        if (action != ACTION) return null
        return when (target) {
            TARGET_BOOK -> if (bookId > 0) {
                WidgetLink.Book(bookId, cfi?.takeIf { it.isNotBlank() && it.length <= MAX_CFI_LENGTH })
            } else {
                WidgetLink.Library
            }
            TARGET_STATS -> WidgetLink.Stats
            else -> WidgetLink.Library
        }
    }
}
