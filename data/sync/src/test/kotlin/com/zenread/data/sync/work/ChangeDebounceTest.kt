package com.zenread.data.sync.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChangeDebounceTest {
    private fun debounce() = ChangeDebounce(debounceMillis = 90_000, rearmMillis = 15_000, maxWaitMillis = 300_000)

    @Test
    fun `the first change arms the full debounce`() {
        assertEquals(90_000L, debounce().onChange(now = 1_000, lastSyncAt = 0))
    }

    @Test
    fun `changes in quick succession do not re-arm`() {
        val d = debounce()
        d.onChange(now = 0, lastSyncAt = -1)
        // Read-aloud saves its position twice a second.
        for (t in 500L until 15_000L step 500) assertNull(d.onChange(now = t, lastSyncAt = -1))
        assertEquals(90_000L, d.onChange(now = 15_000, lastSyncAt = -1))
    }

    @Test
    fun `a long session still syncs within the maximum wait`() {
        val d = debounce()
        var syncAt = 0L
        for (t in 0L..400_000L step 500) {
            val delay = d.onChange(now = t, lastSyncAt = -1) ?: continue
            syncAt = t + delay
            if (delay == 0L) break
        }
        assertEquals(300_000L, syncAt)
    }

    @Test
    fun `a sync starts the wait over`() {
        val d = debounce()
        d.onChange(now = 0, lastSyncAt = -1)
        d.onChange(now = 240_000, lastSyncAt = -1)
        // Synced at 250 s: the next change gets the full debounce again, not 50 s.
        assertEquals(90_000L, d.onChange(now = 260_000, lastSyncAt = 250_000))
    }
}
