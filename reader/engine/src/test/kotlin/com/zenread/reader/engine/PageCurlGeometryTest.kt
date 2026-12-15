package com.zenread.reader.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class PageCurlGeometryTest {
    private fun geometry(pageLeft: Float = 0f, touchX: Float, touchY: Float = 200f, cornerY: Float = 200f) =
        PageCurlGeometry().apply { update(100f, 200f, pageLeft, cornerY, touchX, touchY) }

    private fun xs(points: FloatArray) = points.filterIndexed { i, _ -> i % 2 == 0 }

    @Test
    fun `corner at rest leaves the sheet flat`() {
        val g = geometry(touchX = 100f)
        assertFalse(g.folded)
        assertEquals(0f, g.progress, 0.01f)
        assertEquals(listOf(0f, 100f, 100f, 0f), xs(g.front))
        assertTrue(g.flap.isEmpty())
    }

    @Test
    fun `dragging along the bottom edge folds vertically halfway`() {
        val g = geometry(touchX = 20f)
        assertTrue(g.folded)
        assertEquals(60f, g.foldX, 0.01f)
        // Flat part left of the fold, lifted part right of it, the back lying over the flat part.
        assertEquals(60f, xs(g.front).max(), 0.01f)
        assertEquals(60f, xs(g.revealed).min(), 0.01f)
        assertEquals(20f, xs(g.flap).min(), 0.01f)
        assertEquals(60f, xs(g.flap).max(), 0.01f)
        assertEquals(0.4f, g.progress, 0.01f)
    }

    @Test
    fun `reflection takes the corner to the touch point`() {
        val g = geometry(touchX = 40f, touchY = 150f)
        val r = g.reflection
        val x = r[0] * 100f + r[1] * 200f + r[2]
        val y = r[3] * 100f + r[4] * 200f + r[5]
        assertEquals(g.touchX, x, 0.01f)
        assertEquals(g.touchY, y, 0.01f)
    }

    @Test
    fun `the corner cannot be pulled farther than the sheet reaches from the spine`() {
        val g = geometry(touchX = -500f, touchY = 120f)
        assertTrue(hypot(g.touchX - 0f, g.touchY - 200f) <= 100.01f)
        val beyond = geometry(touchX = 150f)
        assertTrue(beyond.touchX < 100f)
    }

    @Test
    fun `turned all the way the sheet lies on the other side`() {
        val g = geometry(touchX = -100f)
        assertEquals(1f, g.progress, 0.01f)
        assertEquals(0f, g.foldX, 0.01f)
        assertEquals(-100f, xs(g.flap).min(), 0.01f)
    }

    @Test
    fun `with two pages only the right half turns, over the spine`() {
        val g = geometry(pageLeft = 50f, touchX = 0f)
        assertEquals(0f, g.turnedX, 0.01f)
        assertEquals(1f, g.progress, 0.01f)
        assertEquals(50f, g.foldX, 0.01f)
        assertEquals(listOf(0f, 50f), xs(g.flap).distinct().sorted())
    }

    @Test
    fun `top corner folds the other way`() {
        val g = geometry(touchX = 60f, touchY = 30f, cornerY = 0f)
        assertTrue(g.folded)
        // The lifted part contains the top-right corner.
        val r = g.revealed
        assertTrue((r.indices step 2).any { r[it] == 100f && r[it + 1] == 0f })
    }
}
