package com.zenread.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
import android.content.pm.PackageManager.DONT_KILL_APP
import android.os.Build
import android.util.Log
import androidx.annotation.DrawableRes
import com.zenread.core.common.ApplicationScope
import com.zenread.core.datastore.AppearanceSettingsRepository
import com.zenread.core.designsystem.theme.supportsDynamicColor
import com.zenread.core.model.ThemeAccent
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The icon of the alias for this choice, for places that show the activity's own, like Recents. */
@DrawableRes
internal fun ThemeAccent?.launcherIconRes(): Int = when (this) {
    null -> R.mipmap.ic_launcher
    ThemeAccent.TEAL -> R.mipmap.ic_launcher_teal
    ThemeAccent.BLUE -> R.mipmap.ic_launcher_blue
    ThemeAccent.VIOLET -> R.mipmap.ic_launcher_violet
    ThemeAccent.ROSE -> R.mipmap.ic_launcher_rose
    ThemeAccent.AMBER -> R.mipmap.ic_launcher_amber
    ThemeAccent.GREEN -> R.mipmap.ic_launcher_green
}

/** Shows the launcher icon chosen in Settings › Appearance by enabling its alias in the manifest. */
@Singleton
class LauncherIcons @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appearance: AppearanceSettingsRepository,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val mutex = Mutex()

    fun applyInBackground() {
        scope.launch(Dispatchers.IO) {
            mutex.withLock { show(appearance.settings.first().launcherIcon(supportsDynamicColor())) }
        }
    }

    private fun show(icon: ThemeAccent?) {
        val manager = context.packageManager
        val wanted = aliasOf(icon)
        val changes = ALIASES.filter { manager.isEnabled(it) != (it == wanted) }
            // The new entry first: without any, the launcher would drop the app from the home screen.
            .sortedByDescending { it == wanted }
        if (changes.isEmpty()) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                manager.setComponentEnabledSettings(
                    changes.map { PackageManager.ComponentEnabledSetting(component(it), stateFor(it == wanted), DONT_KILL_APP) },
                )
            } else {
                changes.forEach { manager.setComponentEnabledSetting(component(it), stateFor(it == wanted), DONT_KILL_APP) }
            }
        } catch (e: RuntimeException) {
            // Some managed devices refuse this. The icon stays as it was; tried again next time.
            Log.w("LauncherIcons", "Could not change the launcher icon", e)
        }
    }

    private fun PackageManager.isEnabled(alias: String): Boolean =
        when (getComponentEnabledSetting(component(alias))) {
            COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> alias == ORIGINAL
            else -> false
        }

    private fun stateFor(enabled: Boolean) = if (enabled) COMPONENT_ENABLED_STATE_ENABLED else COMPONENT_ENABLED_STATE_DISABLED

    private fun component(alias: String) = ComponentName(context.packageName, alias)

    private companion object {
        /** The only alias the manifest enables. */
        const val ORIGINAL = "com.zenread.app.MainActivity"
        val ALIASES = listOf(ORIGINAL) + ThemeAccent.entries.map(::aliasOf)

        fun aliasOf(icon: ThemeAccent?): String = when (icon) {
            null -> ORIGINAL
            ThemeAccent.TEAL -> "com.zenread.app.LauncherTeal"
            ThemeAccent.BLUE -> "com.zenread.app.LauncherBlue"
            ThemeAccent.VIOLET -> "com.zenread.app.LauncherViolet"
            ThemeAccent.ROSE -> "com.zenread.app.LauncherRose"
            ThemeAccent.AMBER -> "com.zenread.app.LauncherAmber"
            ThemeAccent.GREEN -> "com.zenread.app.LauncherGreen"
        }
    }
}
