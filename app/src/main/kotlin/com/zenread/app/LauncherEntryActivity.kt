package com.zenread.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.zenread.core.common.AppLaunch

/**
 * What the launcher icons open. When an alias is disabled to change the icon, the system also
 * removes the task that was started through it. If [ZenReadActivity] were in that task, changing
 * the theme color would lose the open page and stop reading aloud. So this activity has a task of
 * its own (`taskAffinity=""`) and only starts [ZenReadActivity], by its own name, in the app's task.
 */
class LauncherEntryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // SINGLE_TOP: a running app comes back as it was.
        startActivity(AppLaunch.intent(this).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        finish()
    }
}
