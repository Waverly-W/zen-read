package com.zenread.data.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncedChangesTest {
    private val changes = SyncedChanges()

    @Test
    fun nothingIsSyncedInANewProcess() {
        assertFalse(changes.upToDate("nas"))
    }

    @Test
    fun aSyncTakesTheChangesBeforeIt() {
        changes.onChange(100)
        changes.onSynced("nas", startedAt = 200)
        assertTrue(changes.upToDate("nas"))
    }

    @Test
    fun aChangeWhileSyncingIsLeftForTheNextOne() {
        changes.onSynced("nas", startedAt = 200)
        changes.onChange(200)
        assertFalse(changes.upToDate("nas"))
        changes.onSynced("nas", startedAt = 300)
        assertTrue(changes.upToDate("nas"))
    }

    @Test
    fun anotherServerHasSeenNothing() {
        changes.onSynced("nas", startedAt = 200)
        assertFalse(changes.upToDate("s3"))
    }
}
