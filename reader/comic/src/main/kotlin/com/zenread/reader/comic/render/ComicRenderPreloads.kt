package com.zenread.reader.comic.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import kotlinx.coroutines.Job

/**
 * Preloads in flight, by key. [update] keeps the ones still wanted after a page turn or scroll,
 * cancels the rest and starts the new ones, so flinging through many pages doesn't leave a queue
 * of stale work and the next page's preload isn't restarted on every turn.
 */
internal class ComicRenderPreloads {
    private val inFlight = HashMap<String, Job>()

    fun update(wanted: Map<String, () -> Job>) {
        inFlight.entries.removeAll { (key, job) ->
            val stale = key !in wanted || !job.isActive
            if (stale) job.cancel()
            stale
        }
        for ((key, start) in wanted) {
            if (key !in inFlight) inFlight[key] = start()
        }
    }

    fun cancelAll() {
        inFlight.values.forEach { it.cancel() }
        inFlight.clear()
    }
}

/** A [ComicRenderPreloads] cancelled when [key] changes or the caller leaves the composition. */
@Composable
internal fun rememberComicRenderPreloads(key: Any?): ComicRenderPreloads {
    val preloads = remember(key) { ComicRenderPreloads() }
    DisposableEffect(preloads) { onDispose { preloads.cancelAll() } }
    return preloads
}
