package com.zenread.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LauncherIconTest {
    private val fixed = AppearanceSettings(dynamicColor = false)

    @Test
    fun iconStaysOriginalUntilAColorIsPicked() {
        assertNull(fixed.launcherIcon(true))
        assertNull(AppearanceSettings().launcherIcon(false))
        assertEquals(ThemeAccent.ROSE, fixed.withAccent(ThemeAccent.ROSE).launcherIcon(true))
    }

    @Test
    fun turningFollowingOffRestoresTheOriginalIcon() {
        val off = fixed.withAccent(ThemeAccent.ROSE).withIconFollowsAccent(false)
        assertNull(off.launcherIcon(true))
        assertNull(off.withAccent(ThemeAccent.BLUE).launcherIcon(true))
        assertEquals(ThemeAccent.BLUE, off.withAccent(ThemeAccent.BLUE).withIconFollowsAccent(true).launcherIcon(true))
    }

    @Test
    fun wallpaperColorsUseTheOriginalIconWhereSupported() {
        val dynamic = fixed.withAccent(ThemeAccent.GREEN).copy(dynamicColor = true)
        assertNull(dynamic.launcherIcon(true))
        assertEquals(ThemeAccent.GREEN, dynamic.launcherIcon(false))
    }
}
