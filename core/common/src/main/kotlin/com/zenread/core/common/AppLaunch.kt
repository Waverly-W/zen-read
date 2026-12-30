package com.zenread.core.common

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Opens the app from a widget, a notification or another activity. The launcher entry is one of
 * several activity aliases and changes with the theme color, so a stored intent for it (as
 * `getLaunchIntentForPackage` returns) stops working; these name the activity behind the aliases.
 */
object AppLaunch {
    /** `com.zenread.app.ZenReadActivity`, declared in the app module's manifest. */
    private const val ACTIVITY = "com.zenread.app.ZenReadActivity"

    fun component(context: Context): ComponentName = ComponentName(context.packageName, ACTIVITY)

    /** Same as tapping the icon: brings the running app to the front as it was. */
    fun intent(context: Context): Intent = Intent(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_LAUNCHER)
        .setComponent(component(context))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
