package com.zenread.data.ai.history

import com.zenread.data.ai.chat.ChatEvent
import com.zenread.data.ai.chat.ChatException
import com.zenread.data.ai.chat.FinishReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerStreamTest {
    private data class Saved(val text: String, val reasoning: String, val citations: List<Citation>, val status: MessageStatus, val error: String?)

    private class Recorder {
        val published = mutableListOf<LiveAnswer?>()
        val saved = mutableListOf<Saved>()
    }

    private val citations = listOf(Citation(1, "c", "cfi1", "one"), Citation(2, "c", "cfi2", "two"))

    /** Frozen clock: every event after the first falls inside the live interval. */
    private suspend fun run(recorder: Recorder, events: Flow<ChatEvent>, clock: () -> Long = { 0L }, liveIntervalMs: Long = 60_000L) =
        AnswerStream.run(
            messageId = 7,
            publish = { recorder.published += it },
            prepare = { AnswerRequest(emptyList(), citations) },
            stream = { events },
            save = { text, reasoning, cited, status, error -> recorder.saved += Saved(text, reasoning, cited, status, error) },
            liveIntervalMs = liveIntervalMs,
            flushIntervalMs = Long.MAX_VALUE,
            clock = clock,
        )

    private fun tokens(n: Int) = (1..n).map { "t$it " }

    @Test
    fun coalescesUpdatesButAlwaysPublishesTheFinalText() = runBlocking {
        val recorder = Recorder()
        val parts = tokens(500) + "see [2]"
        run(
            recorder,
            flow {
                emit(ChatEvent.Reasoning("think"))
                parts.forEach { emit(ChatEvent.Delta(it)) }
                emit(ChatEvent.Done(FinishReason.STOP))
            },
        )
        val full = parts.joinToString("")
        // Empty start, the first event at once, then nothing until the end.
        assertTrue("published ${recorder.published.size} times", recorder.published.size <= 4)
        assertEquals(LiveAnswer(7, "", ""), recorder.published.first())
        assertEquals(LiveAnswer(7, full, "think"), recorder.published[recorder.published.size - 2])
        assertNull(recorder.published.last())
        assertEquals(listOf(Saved(full, "think", listOf(citations[1]), MessageStatus.DONE, null)), recorder.saved)
    }

    @Test
    fun trailingUpdateShowsTextWhenTheStreamPauses() = runBlocking {
        val recorder = Recorder()
        val seen = CompletableDeferred<LiveAnswer?>()
        val job = launch {
            run(
                recorder,
                flow {
                    emit(ChatEvent.Delta("a"))
                    emit(ChatEvent.Delta("b"))
                    delay(300)
                    seen.complete(recorder.published.lastOrNull())
                    emit(ChatEvent.Done(FinishReason.STOP))
                },
                clock = { System.nanoTime() / 1_000_000 },
                liveIntervalMs = 50,
            )
        }
        assertEquals(LiveAnswer(7, "ab", ""), seen.await())
        job.join()
        assertEquals(MessageStatus.DONE, recorder.saved.single().status)
    }

    @Test
    fun errorKeepsAndSavesTheTextSoFar() = runBlocking {
        val recorder = Recorder()
        run(
            recorder,
            flow {
                tokens(50).forEach { emit(ChatEvent.Delta(it)) }
                throw ChatException(ChatException.Kind.NETWORK, "down")
            },
        )
        val full = tokens(50).joinToString("")
        assertEquals(LiveAnswer(7, full, ""), recorder.published[recorder.published.size - 2])
        assertNull(recorder.published.last())
        assertEquals(Saved(full, "", emptyList(), MessageStatus.ERROR, "NETWORK\ndown"), recorder.saved.single())
    }

    @Test
    fun cancelSavesStoppedWithTheFullText() = runBlocking {
        val recorder = Recorder()
        val streamed = CompletableDeferred<Unit>()
        val job = launch {
            run(
                recorder,
                flow {
                    tokens(20).forEach { emit(ChatEvent.Delta(it)) }
                    streamed.complete(Unit)
                    awaitCancellation()
                },
            )
        }
        streamed.await()
        job.cancel()
        job.join()
        val full = tokens(20).joinToString("")
        assertEquals(LiveAnswer(7, full, ""), recorder.published[recorder.published.size - 2])
        assertNull(recorder.published.last())
        assertEquals(Saved(full, "", emptyList(), MessageStatus.STOPPED, null), recorder.saved.single())
    }

    @Test
    fun filteredEmptyAnswerIsAnError() = runBlocking {
        val recorder = Recorder()
        run(recorder, flow { emit(ChatEvent.Done(FinishReason.FILTERED)) })
        assertEquals(Saved("", "", emptyList(), MessageStatus.ERROR, "FILTERED\n"), recorder.saved.single())
    }

    @Test
    fun cancellationIsRethrown() {
        var thrown: Throwable? = null
        runBlocking {
            val recorder = Recorder()
            try {
                run(recorder, flow { throw CancellationException("stop") })
            } catch (e: CancellationException) {
                thrown = e
            }
            assertEquals(MessageStatus.STOPPED, recorder.saved.single().status)
        }
        assertTrue(thrown is CancellationException)
    }
}
