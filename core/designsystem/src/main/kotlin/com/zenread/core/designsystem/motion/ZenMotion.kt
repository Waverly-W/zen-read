package com.zenread.core.designsystem.motion

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.IntOffset

/**
 * The app's one set of transitions, so every screen change and every popup moves the same way.
 *
 * Movement uses the theme's Expressive [MotionScheme] springs. Fades use short Material
 * timings: the outgoing content is gone within 90 ms and the incoming content fades in after
 * it, so two half-transparent screens never sit on top of each other (the stiff look of a
 * plain cross-fade).
 */
object ZenMotion {
    /** How long outgoing content takes to fade out; after that it is invisible. */
    const val EXIT_FADE_MS = 90
    private const val ENTER_FADE_MS = 210

    private fun <T> exitFade() = tween<T>(EXIT_FADE_MS, easing = FastOutLinearInEasing)
    private fun <T> enterFade() = tween<T>(ENTER_FADE_MS, delayMillis = EXIT_FADE_MS, easing = LinearOutSlowInEasing)

    // --- Screen transitions -------------------------------------------------------------------

    /** Opening a deeper screen: Material shared axis X, new content from the right. */
    fun forward(motion: MotionScheme, slidePx: Int): ContentTransform =
        (slideInHorizontally(motion.defaultSpatialSpec<IntOffset>()) { slidePx } + fadeIn(enterFade())) togetherWith
            (slideOutHorizontally(motion.defaultSpatialSpec<IntOffset>()) { -slidePx } + fadeOut(exitFade()))

    /** Going back: the mirror of [forward]. */
    fun back(motion: MotionScheme, slidePx: Int): ContentTransform =
        (slideInHorizontally(motion.defaultSpatialSpec<IntOffset>()) { -slidePx } + fadeIn(enterFade())) togetherWith
            (slideOutHorizontally(motion.defaultSpatialSpec<IntOffset>()) { slidePx } + fadeOut(exitFade()))

    /**
     * Back gesture, driven by the finger: the same motion as [back], plus the leaving screen
     * shrinks slightly so the gesture has visible feedback before it commits.
     */
    fun predictiveBack(motion: MotionScheme, slidePx: Int): ContentTransform {
        val base = back(motion, slidePx)
        return base.targetContentEnter togetherWith
            (base.initialContentExit + scaleOut(motion.defaultSpatialSpec(), targetScale = 0.9f))
    }

    /** Switching between top-level tabs: Material fade through, no sideways movement. */
    fun fadeThrough(motion: MotionScheme): ContentTransform =
        (fadeIn(enterFade()) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.94f)) togetherWith
            fadeOut(exitFade())

    /**
     * Bars that trade places at the top of a screen (title and search): one fades through to the
     * other while the space they take changes smoothly, so the list below glides instead of jumping.
     */
    fun switchBars(motion: MotionScheme): ContentTransform =
        ContentTransform(
            targetContentEnter = fadeIn(enterFade()),
            initialContentExit = fadeOut(exitFade()),
            sizeTransform = SizeTransform(clip = false) { _, _ -> motion.defaultEffectsSpec() },
        )

    /** A small icon or label replaced in place (play / pause, bookmark on / off). */
    fun swapIcon(motion: MotionScheme): ContentTransform =
        ContentTransform(
            targetContentEnter = scaleIn(motion.fastSpatialSpec(), initialScale = 0.6f) + fadeIn(motion.fastEffectsSpec()),
            initialContentExit = scaleOut(motion.fastEffectsSpec(), targetScale = 0.6f) + fadeOut(motion.fastEffectsSpec()),
            // Its clip would cut off the slight overshoot of the icon growing in.
            sizeTransform = null,
        )

    // --- Popups (bars, menus, panels) ---------------------------------------------------------

    val enterFromTop: EnterTransition
        @Composable get() = slideInVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) { -it } +
            fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec())

    val exitToTop: ExitTransition
        @Composable get() = slideOutVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { -it } +
            fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())

    val enterFromBottom: EnterTransition
        @Composable get() = slideInVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) { it } +
            fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec())

    val exitToBottom: ExitTransition
        @Composable get() = slideOutVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { it } +
            fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())

    /**
     * A panel sliding in from the side ([towardsEdge]: -1 from the left, 1 from the right). It
     * does not bounce: an overshoot would show a gap between the panel and the screen edge.
     */
    @Composable
    fun enterFromSide(towardsEdge: Int): EnterTransition =
        slideInHorizontally(MaterialTheme.motionScheme.defaultEffectsSpec()) { it * towardsEdge }

    @Composable
    fun exitToSide(towardsEdge: Int): ExitTransition =
        slideOutHorizontally(MaterialTheme.motionScheme.fastEffectsSpec()) { it * towardsEdge }

    /** Scrims and overlays without a shape of their own. */
    val appear: EnterTransition
        @Composable get() = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec())

    val disappear: ExitTransition
        @Composable get() = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())

    /** Small popups anchored to content (selection menus): grow from 92% and fade. */
    val popIn: EnterTransition
        @Composable get() = scaleIn(MaterialTheme.motionScheme.fastSpatialSpec(), initialScale = 0.92f) +
            fadeIn(MaterialTheme.motionScheme.fastEffectsSpec())

    /**
     * Leaves with the scale on the same short, non-bouncy spec as the fade. A popup takes touches
     * until its exit animation ends, and a bouncy scale would keep the already invisible popup
     * catching taps meant for the page under it for another 0.2 s.
     */
    val popOut: ExitTransition
        @Composable get() = scaleOut(MaterialTheme.motionScheme.fastEffectsSpec(), targetScale = 0.92f) +
            fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())

    /** Inline sections that open in place (e.g. collapsible text). */
    val expand: EnterTransition
        @Composable get() = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) +
            fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec())

    val collapse: ExitTransition
        @Composable get() = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()) +
            fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())
}

/**
 * The last non-null [value], so a popup can keep showing its content while it animates out
 * after the state that drove it was cleared.
 */
@Composable
fun <T : Any> rememberLastNonNull(value: T?): T? {
    val last = remember { arrayOfNulls<Any>(1) }
    if (value != null) last[0] = value
    @Suppress("UNCHECKED_CAST")
    return last[0] as T?
}
