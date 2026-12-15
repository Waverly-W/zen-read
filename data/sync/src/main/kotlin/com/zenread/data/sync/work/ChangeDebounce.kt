package com.zenread.data.sync.work

/**
 * When to (re)arm the sync after local changes. Re-arming the WorkManager timer on every change
 * cost a JobScheduler round trip per database write, and read-aloud saves its position about
 * twice a second; it also starved sync, since the timer never ran out while listening.
 *
 * So the timer is re-armed at most every [rearmMillis], and never past [maxWaitMillis] after
 * the first change not yet synced: a long listening (or reading) session still syncs.
 */
internal class ChangeDebounce(
    private val debounceMillis: Long,
    private val rearmMillis: Long,
    private val maxWaitMillis: Long,
) {
    private var firstChangeAt: Long? = null
    private var armedAt: Long? = null

    /**
     * A local change at [now]; [lastSyncAt] is when the last sync finished. Returns the delay
     * to schedule the sync with (replacing the pending one), or null to keep the pending one.
     */
    fun onChange(now: Long, lastSyncAt: Long): Long? {
        // A sync since the first change took everything up to then; start over.
        if (firstChangeAt?.let { lastSyncAt >= it } == true) {
            firstChangeAt = null
            armedAt = null
        }
        val first = firstChangeAt ?: now.also { firstChangeAt = it }
        armedAt?.let { if (now - it < rearmMillis) return null }
        armedAt = now
        return debounceMillis.coerceAtMost((first + maxWaitMillis - now).coerceAtLeast(0))
    }
}
