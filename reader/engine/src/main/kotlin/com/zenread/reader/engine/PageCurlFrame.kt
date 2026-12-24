package com.zenread.reader.engine

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.webkit.WebView
import android.widget.FrameLayout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Holds the reader's WebView and, in the page-curl style ([curlEnabled]), turns pages as paper:
 * it copies the page off the screen, has foliate-js turn it without animation underneath
 * ([turner]) and folds the copy away over the live page ([PageCurlView]).
 *
 * The copy comes from the window ([PixelCopy]): `WebView.draw` into a bitmap renders a page
 * that does not match the screen (other line positions, measured on an emulator). The strip
 * at the bottom ([footerHeight]) is painted over with the page color, so the host's page
 * footer, drawn above this view, is not copied onto the sheet.
 *
 * Turns come from [turn] (taps, volume keys, swipes foliate-js passed on) and from dragging
 * across the page, which the frame takes over from the WebView once a horizontal drag starts
 * quickly after touching down. [canCurl] says whether the reader allows a curl right now (menu
 * closed, no selection…); otherwise turns are instant. The sheet follows the finger and on
 * release either turns over or falls back; falling back turns the page underneath back.
 *
 * Without [curlEnabled] the frame only holds the WebView and [turn] calls [instantTurn].
 */
@SuppressLint("ViewConstructor")
class PageCurlFrame(context: Context, val webView: WebView) : FrameLayout(context) {
    /** What [turner] did: whether the page changed, and pages side by side now on screen. */
    data class Turn(val moved: Boolean, val columns: Int)

    var curlEnabled = false
        set(value) {
            field = value
            if (!value) releaseBitmaps()
        }
    var rightToLeft = false

    /** How long a turn takes relative to the standard speed (`PageTurnSpeed.durationScale`). */
    var durationScale = 1f
    var paperColor: Int = Color.WHITE

    /** Pages side by side on screen, as foliate-js last reported. */
    var columns = 1

    /** Whether a curl may run now (menu closed, no selection, not zoomed in…). */
    var canCurl: () -> Boolean = { true }

    /** Height in px of the strip at the bottom left out of the copy (the host's footer). */
    var footerHeight = 0

    /** Turns the page underneath without animation; null when the page cannot. */
    var turner: (suspend (direction: Int) -> Turn?)? = null

    /** Turns the page the usual way (other page-turn styles, or when the curl cannot run). */
    var instantTurn: (direction: Int) -> Unit = {}

    private val curl = PageCurlView(context)
    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var scope: CoroutineScope? = null
    private var bitmap: Bitmap? = null
    private val footerPaint = Paint()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var job: Job? = null
    private var pending: Request? = null
    private var animator: ValueAnimator? = null

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var tracking = false
    private var velocity: VelocityTracker? = null
    private var drag: Drag? = null

    private data class Request(val direction: Int, val bottom: Boolean)

    private class Drag(val forward: Boolean, val bottom: Boolean, val edge: Boolean, val startX: Float, val startY: Float) {
        var x = startX
        var y = startY
        var ready = false

        /** Logical horizontal velocity at release, px/s; NaN when the gesture was cancelled. */
        val release = CompletableDeferred<Float>()
    }

    init {
        (webView.parent as? ViewGroup)?.removeView(webView)
        addView(webView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(curl, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scope = MainScope()
    }

    override fun onDetachedFromWindow() {
        scope?.cancel()
        scope = null
        job = null
        drag = null
        animator = null
        curl.hide()
        releaseBitmaps()
        super.onDetachedFromWindow()
    }

    /** Turns one page forward ([direction] > 0) or back, curling from the bottom or top corner. */
    fun turn(direction: Int, bottom: Boolean = true) {
        val scope = scope
        if (!curlEnabled || scope == null || width == 0 || height == 0 || (job?.isActive != true && !canCurl())) {
            instantTurn(direction)
            return
        }
        if (job?.isActive == true) {
            if (drag != null) return
            // Rapid taps: finish the running turn at once, then do this one.
            pending = Request(direction, bottom)
            animator?.end()
            return
        }
        job = scope.launch {
            var next: Request? = Request(direction, bottom)
            while (next != null) {
                pending = null
                try {
                    runTurn(next)
                } finally {
                    curl.hide()
                }
                next = pending
            }
        }
    }

    private suspend fun runTurn(request: Request) {
        val forward = request.direction > 0
        val before = capture() ?: return instantTurn(request.direction)
        curl.showStatic(before)
        val turn = turnUnderneath(request.direction) ?: return instantTurn(request.direction)
        if (!turn.moved) return
        prepareCurl(forward, request.bottom)
        val w = width.toFloat()
        val cornerY = if (request.bottom) height.toFloat() else 0f
        val turnedX = turnedX()
        // The corner lifts a little on its way over, as a hand would carry it.
        val lift = height * 0.08f * (if (request.bottom) -1 else 1)
        animate(AUTO_TURN_MS, TURN_EASING) { t ->
            val p = if (forward) t else 1 - t
            curl.setCorner(w + (turnedX - w) * p, cornerY + lift * sin(PI * p).toFloat())
        }
    }

    private fun prepareCurl(forward: Boolean, bottom: Boolean) {
        curl.twoPages = columns >= 2
        curl.rightToLeft = rightToLeft
        curl.paperColor = paperColor
        curl.startCurl(forward, bottom)
    }

    /** Where the sheet's corner rests once turned over (see [PageCurlGeometry.turnedX]). */
    private fun turnedX(): Float = if (curl.twoPages) 0f else -width.toFloat()

    private suspend fun turnUnderneath(direction: Int): Turn? {
        val turn = runCatching { turner?.invoke(direction) }.getOrNull() ?: return null
        columns = turn.columns
        return turn
    }

    // --- Dragging ------------------------------------------------------------------------------

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (drag != null) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                downTime = ev.eventTime
                tracking = curlEnabled
                // A touch during a turn finishes it, so the next drag starts from a still page.
                animator?.end()
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { it.addMovement(ev) }
            }
            MotionEvent.ACTION_POINTER_DOWN -> tracking = false
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(ev)
                if (!tracking) return false
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.3f) {
                    tracking = false
                    // Holding still first is a long press (selection), not a page drag.
                    if (ev.eventTime - downTime > DRAG_START_MS || job?.isActive == true || !canCurl() ||
                        width == 0 || scope == null
                    ) return false
                    startDrag(dx)
                    return true
                } else if (abs(dy) > touchSlop * 2) {
                    tracking = false
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> tracking = false
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val d = drag ?: return false
        velocity?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                d.x = logicalX(ev.x)
                d.y = ev.y
                if (d.ready) followFinger(d)
            }
            MotionEvent.ACTION_UP -> {
                val tracker = velocity
                tracker?.computeCurrentVelocity(1000)
                val vx = (tracker?.xVelocity ?: 0f) * (if (rightToLeft) -1 else 1)
                d.release.complete(vx)
            }
            MotionEvent.ACTION_CANCEL -> d.release.complete(Float.NaN)
        }
        return true
    }

    private fun logicalX(x: Float) = if (rightToLeft) width - x else x

    private fun startDrag(dx: Float) {
        val h = height.toFloat()
        val edge = downY in h * 0.3f..h * 0.7f
        val d = Drag(
            forward = (if (rightToLeft) -dx else dx) < 0,
            bottom = edge || downY > h / 2,
            edge = edge,
            startX = logicalX(downX),
            startY = downY,
        )
        drag = d
        parent?.requestDisallowInterceptTouchEvent(true)
        job = scope?.launch {
            try {
                runDrag(d)
            } finally {
                drag = null
                curl.hide()
                velocity?.recycle()
                velocity = null
            }
        }
    }

    private suspend fun runDrag(d: Drag) {
        val direction = if (d.forward) 1 else -1
        val before = capture()
        if (before == null) {
            if (!d.release.await().isNaN()) instantTurn(direction)
            return
        }
        curl.showStatic(before)
        val turn = turnUnderneath(direction)
        if (turn == null) {
            curl.hide()
            if (!d.release.await().isNaN()) instantTurn(direction)
            return
        }
        if (!turn.moved) {
            // First or last page: nothing to turn to.
            curl.hide()
            d.release.await()
            return
        }
        prepareCurl(d.forward, d.bottom)
        d.ready = true
        followFinger(d)

        val vx = d.release.await()
        val g = curl.geometry
        val fling = FLING_DP_PER_S * density
        val turned = g.progress
        val commit = !vx.isNaN() && if (d.forward) {
            vx < -fling || (vx <= fling && turned > 0.2f)
        } else {
            vx > fling || (vx >= -fling && turned < 0.8f)
        }
        // Forward: the sheet ends turned over (committed) or flat; back: the other way round.
        val endTurned = commit == d.forward
        val w = width.toFloat()
        val targetX = if (endTurned) g.turnedX else w
        val targetY = g.cornerY
        val fromX = g.touchX
        val fromY = g.touchY
        val distance = hypot(targetX - fromX, targetY - fromY) / (2 * g.pageWidth).coerceAtLeast(1f)
        animate((RELEASE_MIN_MS + RELEASE_MS * distance).toLong(), DecelerateInterpolator(1.5f)) { t ->
            curl.setCorner(fromX + (targetX - fromX) * t, fromY + (targetY - fromY) * t)
        }
        // Fell back: the page underneath was already turned, so turn it back.
        if (!commit) turnUnderneath(-direction)
    }

    private fun followFinger(d: Drag) {
        val w = width.toFloat()
        val cornerY = if (d.bottom) height.toFloat() else 0f
        val moved = (d.x - d.startX) * DRAG_GAIN
        val x = if (d.forward) w + moved else turnedX() + moved
        val y = if (d.edge) cornerY else cornerY + (d.y - d.startY)
        curl.setCorner(x, y)
    }

    // --- Snapshots and animation ---------------------------------------------------------------

    /** Copies the page as it is on screen now, or null when it cannot be copied. */
    private suspend fun capture(): Bitmap? {
        val window = context.findActivity()?.window ?: return null
        val w = width
        val h = height
        if (w <= 0 || h <= 0 || !isAttachedToWindow) return null
        var bitmap = bitmap
        if (bitmap == null || bitmap.width != w || bitmap.height != h || bitmap.isRecycled) {
            bitmap?.recycle()
            bitmap = runCatching { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
            this.bitmap = bitmap
        }
        val location = IntArray(2)
        getLocationInWindow(location)
        val source = Rect(location[0], location[1], location[0] + w, location[1] + h)
        val result = runCatching {
            suspendCancellableCoroutine { cont ->
                PixelCopy.request(window, source, bitmap, { cont.resume(it) }, mainHandler)
            }
        }.getOrDefault(PixelCopy.ERROR_UNKNOWN)
        if (result != PixelCopy.SUCCESS) return null
        if (footerHeight > 0) {
            footerPaint.color = paperColor
            Canvas(bitmap).drawRect(0f, (h - footerHeight).toFloat(), w.toFloat(), h.toFloat(), footerPaint)
        }
        return bitmap
    }

    private fun releaseBitmaps() {
        if (curl.visibility == View.VISIBLE) return
        bitmap?.recycle()
        bitmap = null
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    private suspend fun animate(duration: Long, interpolator: android.animation.TimeInterpolator, onFrame: (Float) -> Unit) =
        suspendCancellableCoroutine { cont ->
            val a = ValueAnimator.ofFloat(0f, 1f)
            a.duration = (duration * durationScale).toLong()
            a.interpolator = interpolator
            a.addUpdateListener { onFrame(it.animatedValue as Float) }
            a.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    onFrame(1f)
                    if (animator === a) animator = null
                    if (cont.isActive) cont.resume(Unit)
                }
            })
            cont.invokeOnCancellation { a.cancel() }
            animator = a
            onFrame(0f)
            a.start()
        }

    private companion object {
        const val AUTO_TURN_MS = 520L
        const val RELEASE_MIN_MS = 120f
        const val RELEASE_MS = 360f
        const val DRAG_START_MS = 400L
        const val FLING_DP_PER_S = 500f

        /** Finger travel to corner travel: the corner crosses two page widths, the finger about one. */
        const val DRAG_GAIN = 1.6f
        val TURN_EASING = PathInterpolator(0.35f, 0f, 0.25f, 1f)
    }
}
