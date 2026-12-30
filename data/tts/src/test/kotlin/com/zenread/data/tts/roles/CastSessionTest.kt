package com.zenread.data.tts.roles

import com.zenread.data.tts.BookScript
import com.zenread.data.tts.TtsBookInfo
import com.zenread.data.tts.TtsEngineType
import com.zenread.data.tts.TtsSentence
import com.zenread.data.tts.TtsSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Robolectric only for android.util.Log. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CastSessionTest {
    private class FakeStore : CastStore {
        val saved = mutableListOf<AttributedText>()
        val members = MutableStateFlow(emptyList<CastMember>())
        val heard = mutableListOf<String>()
        override suspend fun texts(bookId: Long, sections: Set<Int>) = saved.filter { it.section in sections }
        override fun members(bookId: Long) = members
        override fun voices(bookId: Long): Flow<List<CastVoice>> = flowOf(emptyList())
        override suspend fun add(bookId: Long, texts: List<AttributedText>, speakers: List<Speaker>): List<CastMember> {
            saved += texts
            members.value = CastBook.merge(members.value, speakers, texts.first().section)
            return members.value
        }
        override suspend fun markHeard(bookId: Long, name: String) {
            heard += name
        }
        override suspend fun setVoice(bookId: Long, name: String, engine: TtsEngineType, voice: String?) = Unit
    }

    private class FakeAttributor : DialogueAttributor {
        val requests = mutableListOf<AttributionRequest>()
        var answer = CompletableDeferred<AttributionReply>()
        override val available = flowOf(true)
        override suspend fun attribute(request: AttributionRequest): AttributionReply {
            requests += request
            return answer.await()
        }
    }

    private val store = FakeStore()
    private val attributor = FakeAttributor()
    private var clock = 0L
    private var failed = false
    private val tracker = DialogueTracker()
    private val book = listOf("“你好。”", "“你也好。”", "“再见。”", "“慢走。”").mapIndexed { i, text ->
        TtsSentence(text, "epubcfi(/6/4!/4/${i * 2 + 2}/1,:0,:${text.length})")
    }
    private val reply = AttributionReply(listOf("甲", "乙", "甲", null), listOf(Speaker("甲", SpeakerGender.MALE), Speaker("乙", SpeakerGender.FEMALE)))

    private fun TestScope.session() = CastSession(TtsBookInfo(1, "书", "人", null), store, attributor, backgroundScope, { clock }) { failed = it }

    private suspend fun CastSession.speak(from: Int): List<List<String?>> {
        val passages = book.drop(from)
        val speakers = speakers(passages, tracker.split(passages))
        onSpeaking(passages.first(), speakers.first(), tracker) { passages.take(it) }
        return speakers
    }

    @Test
    fun `playback goes on without an answer and uses it once it is there`() = runTest(UnconfinedTestDispatcher()) {
        val session = session()
        assertTrue(session.speak(0).flatten().all { it == null })
        assertEquals(1, attributor.requests.size)
        attributor.answer.complete(reply)
        // The next passage was already planned (and prefetched): it keeps the general voice.
        assertEquals(listOf(listOf(null), listOf("甲"), listOf(null)), session.speak(1))
        assertEquals(listOf(listOf("甲"), listOf(null)), session.speak(2))
        assertEquals("one request covers it all", 1, attributor.requests.size)
        assertEquals("only who was heard", listOf("甲"), store.heard)

        val context = VoiceContext(TtsEngineType.EDGE, TtsSettings(), BookScript.CHINESE, RoleVoices.edgeVoices)
        assertEquals("zh-CN-YunxiNeural", session.style("甲", context)?.voice)
        assertNull(session.style("谁", context))
    }

    @Test
    fun `a later session reads the saved answer`() = runTest(UnconfinedTestDispatcher()) {
        attributor.answer.complete(reply)
        session().speak(0)
        assertEquals(listOf(listOf("甲"), listOf("乙"), listOf("甲"), listOf(null)), session().speak(0))
        assertEquals(1, attributor.requests.size)
    }

    @Test
    fun `failures wait before trying again and permanent ones end it`() = runTest(UnconfinedTestDispatcher()) {
        val session = session()
        attributor.answer.completeExceptionally(AttributionException(permanent = false, "x"))
        session.speak(0)
        assertTrue(failed)
        session.speak(1)
        assertEquals(1, attributor.requests.size)
        clock = 61_000
        attributor.answer = CompletableDeferred<AttributionReply>().apply { completeExceptionally(AttributionException(permanent = true, "x")) }
        session.speak(1)
        assertEquals(2, attributor.requests.size)
        clock = 10_000_000
        session.speak(2)
        assertEquals(2, attributor.requests.size)
    }
}
