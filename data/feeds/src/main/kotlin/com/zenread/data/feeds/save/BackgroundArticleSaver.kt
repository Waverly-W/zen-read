package com.zenread.data.feeds.save

import com.zenread.core.common.ApplicationScope
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * Runs [ArticleSaver.save] in the application scope, so a save started from the share sheet
 * finishes even when the reader leaves the share screen. Asking again for a URL whose save is
 * still running returns the same [Deferred].
 */
@Singleton
class BackgroundArticleSaver @Inject constructor(
    private val saver: ArticleSaver,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val running = HashMap<String, Deferred<SaveResult>>()

    fun save(url: String, fallback: FallbackContent? = null): Deferred<SaveResult> = synchronized(running) {
        val key = ArticleSaver.httpNormalized(url) ?: url
        running[key]?.takeIf { it.isActive }?.let { return it }
        val job = scope.async { saver.save(url, fallback) }
        running[key] = job
        job.invokeOnCompletion { synchronized(running) { if (running[key] === job) running.remove(key) } }
        job
    }
}
