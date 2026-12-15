package com.zenread.reader.engine

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Geometry of a page folded over like paper, for [PageCurlView]. Pure math, no Android types,
 * so it is unit tested on the JVM.
 *
 * Coordinates are "logical": the turning sheet is pulled at its outer edge `x = width` towards
 * the spine at `x = pageLeft` (0 for one page, the middle of the screen for two pages side by
 * side). Right-to-left books are drawn mirrored, see [PageCurlView].
 *
 * The sheet's corner `(width, cornerY)` has been carried to [touch]. The fold is the
 * perpendicular bisector of the corner and the touch point: the part of the sheet on the
 * corner's side ([revealed]) is lifted, showing the page under it, and lies mirrored across
 * the fold ([flap]), showing the sheet's back. The rest of the sheet ([front]) stays flat.
 */
internal class PageCurlGeometry {
    var width = 0f
        private set
    var height = 0f
        private set
    var pageLeft = 0f
        private set
    var cornerY = 0f
        private set

    /** Where the corner is after [constrain]: [touchX], [touchY]. */
    var touchX = 0f
        private set
    var touchY = 0f
        private set

    /** Part of the sheet still flat, as polygon vertices `x0, y0, x1, y1, …`. */
    var front = FloatArray(0)
        private set

    /** Part of the sheet lifted off the page below, in its flat place. */
    var revealed = FloatArray(0)
        private set

    /** [revealed] mirrored across the fold: the sheet's back. */
    var flap = FloatArray(0)
        private set

    /**
     * Reflection across the fold as an affine matrix `[a, b, c, d, e, f]`:
     * `x' = a·x + b·y + c`, `y' = d·x + e·y + f`. Identity when there is no fold.
     */
    val reflection = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f)

    /** A point on the fold and the fold's unit normal, pointing away from the corner. */
    var foldX = 0f
        private set
    var foldY = 0f
        private set
    var normalX = 1f
        private set
    var normalY = 0f
        private set

    /** False while the sheet lies flat ([front] is the whole sheet). */
    var folded = false
        private set

    val pageWidth: Float get() = width - pageLeft

    /** Where the corner rests once the sheet is turned all the way over onto the other side. */
    val turnedX: Float get() = pageLeft - pageWidth

    /**
     * How far the sheet is turned, 0 (flat) to 1 (lying over onto the other side), measured
     * along the corner's path.
     */
    val progress: Float get() = if (pageWidth <= 0f) 0f else ((width - touchX) / (2 * pageWidth)).coerceIn(0f, 1f)

    fun update(width: Float, height: Float, pageLeft: Float, cornerY: Float, touchX: Float, touchY: Float) {
        this.width = width
        this.height = height
        this.pageLeft = pageLeft.coerceIn(0f, width)
        this.cornerY = cornerY
        constrain(touchX, touchY)
        fold()
    }

    /**
     * Keeps the corner where paper fastened at the spine can take it: within one sheet width of
     * the spine at the corner's edge, and within a diagonal of the spine's other end. It also
     * never passes the outer edge or leaves the page's height towards the corner's own edge.
     */
    private fun constrain(x: Float, y: Float) {
        var tx = x.coerceAtMost(width - EPSILON)
        var ty = if (cornerY > height / 2) y.coerceAtMost(height) else y.coerceAtLeast(0f)
        val w = pageWidth
        if (w <= 0f) {
            touchX = width
            touchY = cornerY
            return
        }
        repeat(3) {
            // Within reach of the spine at the corner's own edge.
            val dx = tx - pageLeft
            val dy = ty - cornerY
            val d = hypot(dx, dy)
            if (d > w) {
                tx = pageLeft + dx * w / d
                ty = cornerY + dy * w / d
            }
            // And of the spine's other end.
            val otherY = height - cornerY
            val ox = tx - pageLeft
            val oy = ty - otherY
            val reach = hypot(w, height)
            val od = hypot(ox, oy)
            if (od > reach) {
                tx = pageLeft + ox * reach / od
                ty = otherY + oy * reach / od
            }
        }
        touchX = tx
        touchY = ty
    }

    private fun fold() {
        val sheet = floatArrayOf(pageLeft, 0f, width, 0f, width, height, pageLeft, height)
        val dx = touchX - width
        val dy = touchY - cornerY
        val length = hypot(dx, dy)
        if (length < MIN_FOLD || pageWidth <= 0f) {
            folded = false
            front = sheet
            revealed = FloatArray(0)
            flap = FloatArray(0)
            reflection[0] = 1f; reflection[1] = 0f; reflection[2] = 0f
            reflection[3] = 0f; reflection[4] = 1f; reflection[5] = 0f
            return
        }
        val nx = dx / length
        val ny = dy / length
        val mx = (touchX + width) / 2
        val my = (touchY + cornerY) / 2
        foldX = mx
        foldY = my
        normalX = nx
        normalY = ny
        folded = true
        // Signed distance from the fold, positive on the touch side (away from the corner).
        val side = { px: Float, py: Float -> (px - mx) * nx + (py - my) * ny }
        front = clip(sheet, side, keepPositive = true)
        revealed = clip(sheet, side, keepPositive = false)
        // R(P) = P - 2((P - M)·n)n
        val k = 2 * (mx * nx + my * ny)
        reflection[0] = 1 - 2 * nx * nx
        reflection[1] = -2 * nx * ny
        reflection[2] = k * nx
        reflection[3] = -2 * nx * ny
        reflection[4] = 1 - 2 * ny * ny
        reflection[5] = k * ny
        flap = FloatArray(revealed.size).also { out ->
            for (i in revealed.indices step 2) {
                val px = revealed[i]
                val py = revealed[i + 1]
                out[i] = reflection[0] * px + reflection[1] * py + reflection[2]
                out[i + 1] = reflection[3] * px + reflection[4] * py + reflection[5]
            }
        }
    }

    /** Farthest a [flap] vertex lies from the fold (how wide the visible back is). */
    fun flapDepth(): Float {
        var depth = 0f
        for (i in flap.indices step 2) {
            depth = maxOf(depth, (flap[i] - foldX) * normalX + (flap[i + 1] - foldY) * normalY)
        }
        return depth
    }

    companion object {
        private const val EPSILON = 0.5f

        /** Corner moves shorter than this (px) leave the sheet flat. */
        private const val MIN_FOLD = 1f

        /** Sutherland–Hodgman against one half-plane of [side]. */
        internal fun clip(polygon: FloatArray, side: (Float, Float) -> Float, keepPositive: Boolean): FloatArray {
            val out = ArrayList<Float>(polygon.size + 4)
            val n = polygon.size / 2
            fun inside(value: Float) = if (keepPositive) value >= 0f else value < 0f
            for (i in 0 until n) {
                val ax = polygon[2 * i]
                val ay = polygon[2 * i + 1]
                val j = (i + 1) % n
                val bx = polygon[2 * j]
                val by = polygon[2 * j + 1]
                val sa = side(ax, ay)
                val sb = side(bx, by)
                if (inside(sa)) {
                    out += ax; out += ay
                }
                if (inside(sa) != inside(sb) && abs(sa - sb) > 1e-6f) {
                    val t = sa / (sa - sb)
                    out += ax + (bx - ax) * t
                    out += ay + (by - ay) * t
                }
            }
            return out.toFloatArray()
        }
    }
}
