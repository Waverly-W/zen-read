package com.zenread.feature.textrules

import com.zenread.core.model.TextRule
import com.zenread.core.model.TextRules
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Tries a rule on a sample. A bad regular expression can run for ever and Java cannot stop it, so
 * each try has its own thread that is left behind after [TIMEOUT_MS], at most [MAX_RUNNING] at once.
 */
internal object RulePreview {
    /** What the page would show, or null when the rule is too slow. */
    suspend fun run(sample: String, rule: TextRule): String? {
        if (running.incrementAndGet() > MAX_RUNNING) {
            running.decrementAndGet()
            return null
        }
        val result = CompletableDeferred<String?>()
        thread(isDaemon = true, name = "text-rule-preview", priority = Thread.MIN_PRIORITY) {
            try {
                result.complete(TextRules.preview(sample, listOf(rule)))
            } catch (_: StackOverflowError) {
                result.complete(null)
            } catch (_: RuntimeException) {
                // Android's engine gives up on some patterns with an exception.
                result.complete(null)
            } finally {
                running.decrementAndGet()
            }
        }
        return withTimeoutOrNull(TIMEOUT_MS) { result.await() }
    }

    const val MAX_SAMPLE = 1000
    private const val TIMEOUT_MS = 500L
    private const val MAX_RUNNING = 3
    private val running = AtomicInteger()
}
