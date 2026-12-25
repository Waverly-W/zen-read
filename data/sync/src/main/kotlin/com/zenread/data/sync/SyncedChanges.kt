package com.zenread.data.sync

/**
 * Whether a sync of this process already took every local change, so that work scheduled earlier
 * (at app start, after a change) has nothing left to do. Opening the library syncs at once, and
 * without this the start-up work and the debounced one repeated that sync shortly afterwards.
 */
internal class SyncedChanges {
    private var changedAt = 0L
    private var syncedAt = 0L
    private var syncedWith: Any? = null

    /** Something the sync covers changed here (or the sync itself wrote it; there is no telling). */
    @Synchronized
    fun onChange(now: Long) {
        changedAt = maxOf(changedAt, now)
    }

    /** A sync that began at [startedAt] succeeded with [settings]. */
    @Synchronized
    fun onSynced(settings: Any, startedAt: Long) {
        syncedAt = startedAt
        syncedWith = settings
    }

    /** False before the first sync of this process, and after switching to another server or folder. */
    @Synchronized
    fun upToDate(settings: Any): Boolean = syncedWith == settings && syncedAt > changedAt
}
