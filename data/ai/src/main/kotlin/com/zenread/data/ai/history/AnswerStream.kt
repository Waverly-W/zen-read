package com.zenread.data.ai.history

import com.zenread.data.ai.chat.ChatEvent
import com.zenread.data.ai.chat.ChatException
import com.zenread.data.ai.chat.ChatMessage
import com.zenread.data.ai.chat.FinishReason
import com.zenread.data.ai.prompt.PromptAssembler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The answer being streamed, shown live before it is persisted. */
data class LiveAnswer(val messageId: Long, val text: String, val reasoning: String)

/** What an answer sends and the numbered sources it carries. Only these leave the device. */
class AnswerRequest(val messages: List<ChatMessage>, val citations: List<Citation>)

/**
 * Streams one assistant answer into an already started message: shows it live, saves it
 * periodically while it streams and once at the end with the outcome (done, error, stopped).
 * Shared by the reader's AI panel and the highlight chat.
 */
object AnswerStream {
    /** Live updates are coalesced to at most one per this many ms; the last one is never dropped. */
    const val LIVE_INTERVAL_MS = 64L

    /** Periodic saves keep most of a long answer if the process dies. */
    const val FLUSH_INTERVAL_MS = 1_500L

    /**
     * Runs in the caller's context; [publish] is called from it (never concurrently). It gets
     * an empty answer first, the accumulated text at most every [liveIntervalMs], the complete
     * text once the stream ends however it ends, then `null` after the final [save].
     * Cancellation is rethrown after the answer was saved as stopped.
     */
    suspend fun run(
        messageId: Long,
        publish: (LiveAnswer?) -> Unit,
        prepare: suspend () -> AnswerRequest,
        stream: (List<ChatMessage>) -> Flow<ChatEvent>,
        save: suspend (text: String, reasoning: String, citations: List<Citation>, status: MessageStatus, error: String?) -> Unit,
        liveIntervalMs: Long = LIVE_INTERVAL_MS,
        flushIntervalMs: Long = FLUSH_INTERVAL_MS,
        clock: () -> Long = { System.nanoTime() / 1_000_000 },
    ) {
        publish(LiveAnswer(messageId, "", ""))
        val text = StringBuilder()
        val reasoning = StringBuilder()
        var citations: List<Citation> = emptyList()
        var status = MessageStatus.DONE
        var error: String? = null
        // Whether text/reasoning changed since the last publish.
        var dirty = false
        var lastLive = 0L
        var published = false

        fun emit() {
            dirty = false
            published = true
            lastLive = clock()
            publish(LiveAnswer(messageId, text.toString(), reasoning.toString()))
        }

        try {
            val request = prepare()
            citations = request.citations
            coroutineScope {
                var trailing: Job? = null
                var lastFlush = clock()
                stream(request.messages).collect { event ->
                    when (event) {
                        is ChatEvent.Delta -> text.append(event.text)
                        is ChatEvent.Reasoning -> reasoning.append(event.text)
                        is ChatEvent.Done -> if (event.finishReason == FinishReason.FILTERED && text.isEmpty()) {
                            status = MessageStatus.ERROR
                            error = "FILTERED\n"
                        }
                    }
                    dirty = true
                    val now = clock()
                    val wait = if (published) liveIntervalMs - (now - lastLive) else 0L
                    if (wait <= 0L) {
                        trailing?.cancel()
                        trailing = null
                        emit()
                    } else if (trailing == null) {
                        // Show the latest text even if the stream pauses inside the interval.
                        trailing = launch {
                            delay(wait)
                            trailing = null
                            if (dirty) emit()
                        }
                    }
                    if (now - lastFlush > flushIntervalMs) {
                        lastFlush = now
                        save(text.toString(), reasoning.toString(), citations, MessageStatus.STREAMING, null)
                    }
                }
                trailing?.cancel()
            }
        } catch (e: CancellationException) {
            status = MessageStatus.STOPPED
            throw e
        } catch (e: ChatException) {
            status = MessageStatus.ERROR
            error = "${e.kind.name}\n${e.message.orEmpty()}"
        } catch (e: Exception) {
            status = MessageStatus.ERROR
            error = "OTHER\n${e.message ?: e.javaClass.simpleName}"
        } finally {
            withContext(NonCancellable) {
                if (dirty) emit()
                // Keep only sources the answer actually cites; numbers stay as the model used them.
                val cited = PromptAssembler.citedNumbers(text.toString()).toSet()
                val kept = citations.filter { it.number in cited }
                save(text.toString(), reasoning.toString(), kept, status, error)
                publish(null)
            }
        }
    }
}
