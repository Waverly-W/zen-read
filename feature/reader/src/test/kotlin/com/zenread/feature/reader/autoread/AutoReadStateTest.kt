package com.zenread.feature.reader.autoread

import com.zenread.core.model.BookFormat
import com.zenread.core.model.PageTurnStyle
import com.zenread.core.model.ReaderSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoReadStateTest {
    private val running = AutoReadState().start()

    @Test
    fun `starts, pauses, resumes and stops`() {
        assertFalse(AutoReadState().moving)
        assertTrue(running.moving)
        val paused = running.toggle()
        assertEquals(AutoReadPhase.PAUSED, paused.phase)
        assertFalse(paused.moving)
        assertTrue(paused.toggle().moving)
        assertEquals(AutoReadPhase.OFF, paused.stop().phase)
    }

    @Test
    fun `nothing but start turns it on`() {
        val off = AutoReadState()
        assertSame(off, off.toggle())
        assertSame(off, off.pause(AutoReadNotice.IDLE))
        assertSame(off, off.stop(AutoReadNotice.END))
    }

    @Test
    fun `moves on by itself when every hold is gone`() {
        val held = running.hold(AutoReadHold.OVERLAY, true).hold(AutoReadHold.FOOTNOTE, true)
        assertFalse(held.moving)
        assertEquals(AutoReadPhase.RUNNING, held.phase)
        val one = held.hold(AutoReadHold.FOOTNOTE, false)
        assertFalse(one.moving)
        assertTrue(one.hold(AutoReadHold.OVERLAY, false).moving)
        assertSame(one, one.hold(AutoReadHold.OVERLAY, true))
    }

    @Test
    fun `a pause outlasts a hold`() {
        val paused = running.hold(AutoReadHold.OVERLAY, true).pause()
        assertFalse(paused.hold(AutoReadHold.OVERLAY, false).moving)
    }

    @Test
    fun `started from the menu it waits for the menu to close`() {
        val started = AutoReadState().hold(AutoReadHold.OVERLAY, true).start()
        assertFalse(started.moving)
        assertTrue(started.hold(AutoReadHold.OVERLAY, false).moving)
    }

    @Test
    fun `a footnote hold does not survive a pause, an overlay does`() {
        val held = running.hold(AutoReadHold.OVERLAY, true).hold(AutoReadHold.FOOTNOTE, true)
        assertEquals(setOf(AutoReadHold.OVERLAY), held.pause().holds)
        assertEquals(setOf(AutoReadHold.OVERLAY), held.stop().holds)
    }

    @Test
    fun `a notice lasts until the next start`() {
        val idle = running.pause(AutoReadNotice.IDLE)
        assertEquals(AutoReadNotice.IDLE, idle.notice)
        assertNull(idle.start().notice)
        assertEquals(AutoReadNotice.END, running.stop(AutoReadNotice.END).notice)
    }

    @Test
    fun `starting and changing the speed show the controls again`() {
        assertTrue(running.reveals > AutoReadState().reveals)
        assertTrue(running.atSpeed(2f).reveals > running.reveals)
    }

    @Test
    fun `speeds go step by step and stop at the ends`() {
        assertEquals(1.25f, AutoReadSpeed.faster(1f))
        assertEquals(0.75f, AutoReadSpeed.slower(1f))
        assertEquals(3f, AutoReadSpeed.faster(3f))
        assertEquals(0.5f, AutoReadSpeed.slower(0.5f))
    }

    @Test
    fun `a stored speed becomes the nearest step`() {
        assertEquals(1f, AutoReadSpeed.of(null))
        assertEquals(1f, AutoReadSpeed.of(Float.NaN))
        assertEquals(3f, AutoReadSpeed.of(9f))
        assertEquals(1.5f, AutoReadSpeed.of(1.6f))
    }

    @Test
    fun `speed labels`() {
        assertEquals("1×", AutoReadSpeed.label(1f))
        assertEquals("1.25×", AutoReadSpeed.label(1.25f))
        assertEquals("0.5×", AutoReadSpeed.label(0.5f))
    }

    @Test
    fun `scrolling is given up after failing in a row`() {
        val retry = ScrollRetry()
        repeat(ScrollRetry.MAX_FAILURES - 1) { assertTrue(retry.again(null)) }
        assertFalse(retry.again(null))
        assertFalse(retry.everRan)
    }

    @Test
    fun `a stable run forgives earlier failures`() {
        val retry = ScrollRetry()
        repeat(ScrollRetry.MAX_FAILURES - 1) { retry.again(10) }
        assertTrue(retry.again(ScrollRetry.STABLE_MS))
        assertTrue(retry.everRan)
        assertTrue(retry.again(null))
    }

    @Test
    fun `offered for text only, scrolled or paged`() {
        val paged = ReaderSettings(pageTurn = PageTurnStyle.CURL)
        assertEquals(AutoReadMode.PAGED, autoReadMode(BookFormat.EPUB, article = false, paged))
        assertEquals(AutoReadMode.SCROLL, autoReadMode(BookFormat.EPUB, article = false, ReaderSettings(pageTurn = PageTurnStyle.SCROLL)))
        assertEquals(AutoReadMode.SCROLL, autoReadMode(BookFormat.EPUB, article = true, paged))
        assertNull(autoReadMode(BookFormat.PDF, article = false, paged))
        assertNull(autoReadMode(BookFormat.CBZ, article = false, paged))
        assertNull(autoReadMode(null, article = false, paged))
        assertNull(autoReadMode(BookFormat.EPUB, article = false, null))
    }
}
