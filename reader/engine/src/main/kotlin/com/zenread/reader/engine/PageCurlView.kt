package com.zenread.reader.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.View
import kotlin.math.hypot

/**
 * Draws a page turn as paper folding over ([PageCurlGeometry]) on top of the live page. It
 * needs one [snapshot]: the page as it was before the turn. The page underneath has already
 * turned, so wherever the turned-to page shows, this view draws nothing and the live page
 * shows through.
 *
 * Forward, the sheet is the snapshot folding away to uncover the live page. Back, the sheet is
 * the live page folding back down over the snapshot: the same picture played in reverse.
 *
 * With [twoPages] the sheet is the right half (the left half in right-to-left books), turning
 * about the spine as in a printed book; its back carries the snapshot's other page when turning
 * back, and blank paper (fading out as it lands) when turning forward. With one page the back
 * is blank paper with the front faintly showing through.
 */
@SuppressLint("ViewConstructor")
internal class PageCurlView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density

    var snapshot: Bitmap? = null
        private set
    var paperColor: Int = Color.WHITE
    var rightToLeft = false
    var twoPages = false

    /** False: the snapshot covers everything (a turn is being prepared or undone). */
    var curling = false
        private set
    private var forward = true

    val geometry = PageCurlGeometry()
    private var cornerY = 0f

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val throughPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val paperPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()
    private val spine = Matrix()
    private val flip = Matrix()
    private val logical = Matrix()

    init {
        visibility = GONE
    }

    fun showStatic(bitmap: Bitmap) {
        snapshot = bitmap
        curling = false
        visibility = VISIBLE
        invalidate()
    }

    /**
     * Starts drawing the fold for a turn [forward] or back; the sheet is pulled at its bottom or
     * top corner ([bottom]). Call [setCorner] before the next frame.
     */
    fun startCurl(forward: Boolean, bottom: Boolean) {
        this.forward = forward
        cornerY = if (bottom) height.toFloat() else 0f
        curling = true
        visibility = VISIBLE
    }

    /** Moves the sheet's corner to ([x], [y]) in logical coordinates (see [PageCurlGeometry]). */
    fun setCorner(x: Float, y: Float) {
        val w = width.toFloat()
        geometry.update(w, height.toFloat(), if (twoPages) w / 2 else 0f, cornerY, x, y)
        invalidate()
    }

    fun hide() {
        visibility = GONE
        curling = false
        snapshot = null
    }

    override fun onDraw(canvas: Canvas) {
        val snapshot = snapshot ?: return
        val w = width.toFloat()
        flip.reset()
        if (rightToLeft) flip.setScale(-1f, 1f, w / 2, 0f)
        canvas.save()
        canvas.concat(flip)
        if (!curling) drawTexture(canvas, snapshot, null, bitmapPaint) else drawCurl(canvas, snapshot)
        canvas.restore()
    }

    /**
     * Draws [bitmap] as seen in logical space, moved by [transform] (null: in place). In
     * right-to-left books the canvas is mirrored, so the bitmap is mirrored back first.
     */
    private fun drawTexture(canvas: Canvas, bitmap: Bitmap, transform: Matrix?, paint: Paint) {
        logical.set(flip)
        if (transform != null) logical.postConcat(transform)
        canvas.drawBitmap(bitmap, logical, paint)
    }

    private fun drawCurl(canvas: Canvas, snapshot: Bitmap) {
        val g = geometry
        val w = g.width
        val h = g.height
        if (w <= 0f) return
        val flapPath = if (g.folded && g.flap.isNotEmpty()) polygon(g.flap) else null
        val reach = hypot(g.touchX - g.width, g.touchY - g.cornerY)
        // Forward with two pages the blank back lands on the live page's other half: fade it
        // out over the last part of the turn so that page shows through.
        val flapAlpha = if (forward && twoPages) ((1f - g.progress) / 0.2f).coerceIn(0f, 1f) else 1f

        if (forward) {
            // The snapshot's other page stays put, except where the sheet's back lies on it.
            if (g.pageLeft > 0f) {
                canvas.save()
                canvas.clipRect(0f, 0f, g.pageLeft, h)
                if (flapPath != null) canvas.clipOutPath(flapPath)
                drawTexture(canvas, snapshot, null, bitmapPaint)
                canvas.restore()
            }
            // The sheet's flat part is the snapshot.
            if (g.front.isNotEmpty()) {
                canvas.save()
                canvas.clipPath(polygon(g.front))
                drawTexture(canvas, snapshot, null, bitmapPaint)
                canvas.restore()
            }
        } else if (g.revealed.isNotEmpty()) {
            // Back: under the lifted sheet lies the snapshot.
            canvas.save()
            canvas.clipPath(polygon(g.revealed))
            drawTexture(canvas, snapshot, null, bitmapPaint)
            canvas.restore()
        }

        if (!g.folded) return

        // Shadow the sheet casts on the page under its lifted part.
        if (g.revealed.isNotEmpty()) {
            canvas.save()
            canvas.clipPath(polygon(g.revealed))
            val depth = (reach * 0.35f).coerceIn(4f * density, 40f * density)
            shade(canvas, -depth, 0f, intArrayOf(0x00000000, 0x55000000), floatArrayOf(0f, 1f), flapAlpha)
            canvas.restore()
        }
        // The flat part curving up towards the fold.
        if (g.front.isNotEmpty()) {
            canvas.save()
            canvas.clipPath(polygon(g.front))
            val depth = (reach * 0.2f).coerceIn(2f * density, 20f * density)
            shade(canvas, 0f, depth, intArrayOf(0x22000000, 0x00000000), floatArrayOf(0f, 1f), 1f)
            canvas.restore()
        }

        // The sheet's back, lying across the fold.
        if (flapPath == null || flapAlpha <= 0f) return
        paperPaint.color = paperColor
        paperPaint.alpha = (255 * flapAlpha).toInt()
        paperPaint.setShadowLayer(10f * density, 0f, 0f, ((0x55 * flapAlpha).toInt() shl 24))
        canvas.drawPath(flapPath, paperPaint)
        paperPaint.clearShadowLayer()
        canvas.save()
        canvas.clipPath(flapPath)
        matrix.setValues(
            floatArrayOf(
                g.reflection[0], g.reflection[1], g.reflection[2],
                g.reflection[3], g.reflection[4], g.reflection[5],
                0f, 0f, 1f,
            ),
        )
        when {
            // Back with two pages, the sheet's back is the snapshot's other page: mirrored about
            // the spine, then across the fold, so it lies unmirrored once turned over.
            !forward && twoPages -> {
                spine.setScale(-1f, 1f, g.pageLeft, 0f)
                spine.postConcat(matrix)
                drawTexture(canvas, snapshot, spine, bitmapPaint)
            }
            // One page forward: the front shows faintly through the paper.
            forward && !twoPages -> {
                throughPaint.alpha = 36
                drawTexture(canvas, snapshot, matrix, throughPaint)
            }
        }
        val depth = g.flapDepth().coerceAtLeast(1f)
        shade(
            canvas, 0f, depth,
            intArrayOf(0x38000000, 0x08000000, 0x00000000, 0x14000000),
            floatArrayOf(0f, 0.12f, 0.5f, 1f),
            flapAlpha,
        )
        canvas.restore()
    }

    /**
     * Fills the clip with a gradient across the fold, from [from] to [to] along the fold's
     * normal (positive towards the flat sheet), at [alpha].
     */
    private fun shade(canvas: Canvas, from: Float, to: Float, colors: IntArray, positions: FloatArray, alpha: Float) {
        val g = geometry
        shadePaint.shader = LinearGradient(
            g.foldX + g.normalX * from, g.foldY + g.normalY * from,
            g.foldX + g.normalX * to, g.foldY + g.normalY * to,
            colors, positions, Shader.TileMode.CLAMP,
        )
        shadePaint.alpha = (255 * alpha).toInt()
        canvas.drawPaint(shadePaint)
        shadePaint.shader = null
    }

    private fun polygon(points: FloatArray): Path {
        val path = Path()
        if (points.size < 6) return path
        path.moveTo(points[0], points[1])
        for (i in 2 until points.size step 2) path.lineTo(points[i], points[i + 1])
        path.close()
        return path
    }
}
