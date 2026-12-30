package com.zenread.data.library.txt

import com.zenread.core.model.ChapterRule
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.regex.PatternSyntaxException
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** What trying a reader's own rule on a book gave. */
sealed interface CustomScanResult {
    data class Found(val plan: ChapterPlan) : CustomScanResult

    /** No line matches, or so many that they cannot be chapters. */
    data object Nothing : CustomScanResult

    /** The expression took too long on a line. */
    data object TooSlow : CustomScanResult
    data object Invalid : CustomScanResult
    data object Failed : CustomScanResult
}

/**
 * Tries a custom rule on a whole book. A bad regular expression can run for ever on one line and
 * Java cannot stop it, so each try has its own thread; when that is stuck on a line for
 * [STUCK_MS] it is left behind, at most [MAX_RUNNING] at once.
 */
internal object CustomRuleScan {
    suspend fun run(file: File, rule: ChapterRule.Custom): CustomScanResult {
        if (running.incrementAndGet() > MAX_RUNNING) {
            running.decrementAndGet()
            return CustomScanResult.TooSlow
        }
        val lines = AtomicLong()
        val result = CompletableDeferred<CustomScanResult>()
        thread(isDaemon = true, name = "chapter-rule", priority = Thread.MIN_PRIORITY) {
            try {
                result.complete(scan(file, rule) { lines.incrementAndGet(); if (result.isCancelled) throw Abandoned() })
            } catch (_: PatternSyntaxException) {
                result.complete(CustomScanResult.Invalid)
            } catch (_: StackOverflowError) {
                result.complete(CustomScanResult.TooSlow)
            } catch (e: java.io.IOException) {
                result.complete(CustomScanResult.Failed)
            } catch (_: RuntimeException) {
                // Android's engine gives up on some patterns with an exception.
                result.complete(CustomScanResult.TooSlow)
            } finally {
                running.decrementAndGet()
            }
        }
        try {
            var seen = -1L
            while (true) {
                withTimeoutOrNull(STUCK_MS) { result.await() }?.let { return it }
                val now = lines.get()
                if (now == seen) return CustomScanResult.TooSlow
                seen = now
            }
        } finally {
            // Nobody waits any more: a scan that still moves stops at its next line.
            result.cancel()
        }
    }

    private fun scan(file: File, rule: ChapterRule.Custom, onLine: () -> Unit): CustomScanResult =
        TxtEpub.open(file).use { epub ->
            TxtRechapter.scan(epub, listOf(rule), onLine).second[rule]?.let(CustomScanResult::Found) ?: CustomScanResult.Nothing
        }

    private class Abandoned : RuntimeException()

    private const val STUCK_MS = 1_500L
    private const val MAX_RUNNING = 3
    private val running = AtomicInteger()
}
