package com.zenread.reader.comic.render

import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicRenderPreloadsTest {
    private val jobs = LinkedHashMap<String, MutableList<Job>>()

    private fun starter(key: String): () -> Job = { Job().also { jobs.getOrPut(key) { mutableListOf() } += it } }

    @Test fun keepsWantedPreloadsAndCancelsTheRest() {
        val preloads = ComicRenderPreloads()
        preloads.update(mapOf("1" to starter("1"), "2" to starter("2"), "3" to starter("3")))
        preloads.update(mapOf("2" to starter("2"), "3" to starter("3"), "4" to starter("4")))
        // 2 and 3 were not restarted; 1 was cancelled; 4 started.
        assertEquals(listOf(1, 1, 1, 1), listOf("1", "2", "3", "4").map { jobs[it]!!.size })
        assertTrue(jobs["1"]!!.single().isCancelled)
        assertFalse(jobs["2"]!!.single().isCancelled)
        assertTrue(jobs["4"]!!.single().isActive)
    }

    @Test fun finishedPreloadsStartAgainWhenStillWanted() {
        val preloads = ComicRenderPreloads()
        preloads.update(mapOf("1" to starter("1")))
        (jobs["1"]!!.single() as kotlinx.coroutines.CompletableJob).complete()
        preloads.update(mapOf("1" to starter("1")))
        assertEquals(2, jobs["1"]!!.size)
    }

    @Test fun cancelAll() {
        val preloads = ComicRenderPreloads()
        preloads.update(mapOf("1" to starter("1"), "2" to starter("2")))
        preloads.cancelAll()
        assertTrue(jobs.values.flatten().all { it.isCancelled })
    }
}
