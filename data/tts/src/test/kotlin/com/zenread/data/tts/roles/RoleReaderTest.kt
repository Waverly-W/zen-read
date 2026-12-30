package com.zenread.data.tts.roles

import com.zenread.data.tts.SpeechItem
import com.zenread.data.tts.SpeechParams
import com.zenread.data.tts.SpeechProgress
import com.zenread.data.tts.TtsEngine
import com.zenread.data.tts.TtsEngineType
import com.zenread.data.tts.TtsSentence
import com.zenread.data.tts.TtsSettings
import com.zenread.data.tts.TtsTextRewriter
import com.zenread.data.tts.TtsVoice
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoleReaderTest {
    private class FakeEngine(override val type: TtsEngineType = TtsEngineType.EDGE) : TtsEngine {
        val spoken = mutableListOf<SpeechItem>()
        val windows = mutableListOf<List<SpeechItem>>()
        var voiceRequests = 0
        override val wantsPrefetch = true
        override fun prefetchItems(upcoming: List<SpeechItem>) {
            windows += upcoming
        }
        override suspend fun speak(sentence: TtsSentence, params: SpeechParams, onProgress: (SpeechProgress) -> Unit) {
            spoken += SpeechItem(sentence.text, params)
            onProgress(SpeechProgress(fraction = 0.5f))
        }
        override suspend fun voices(): List<TtsVoice> {
            voiceRequests++
            return emptyList()
        }
        override fun release() = Unit
    }

    private val narration = SpeechParams("n", 1f, 1f)

    @Test
    fun `segments are prefetched with their own voice and spoken in order`() = runTest {
        val passages = listOf(
            TtsSentence("“走。”他说。", "epubcfi(/6/2!/4/2/1,:0,:7)"),
            TtsSentence("“去哪？”", "epubcfi(/6/2!/4/4/1,:0,:5)"),
        )
        val plan = RoleReader().plan(passages, narration, VoiceStyle("d"), TtsTextRewriter.NONE).segments
        val engine = FakeEngine()
        val progress = mutableListOf<Float>()
        RoleReader.speak(engine, passages[0], plan[0], plan[1]) { progress += it.fraction!! }

        val dialogue = narration.copy(voice = "d")
        val all = listOf(SpeechItem("“走。”", dialogue), SpeechItem("他说。", narration), SpeechItem("“去哪？”", dialogue))
        assertEquals(all.take(2), engine.spoken)
        // What is spoken next is always what was prefetched, so nothing is synthesized twice.
        assertEquals(listOf(all, all.drop(1)), engine.windows)
        assertTrue(progress[0] < 4f / 7 && progress[1] > 4f / 7)
    }

    @Test
    fun `the voice list is asked once per engine`() = runTest {
        val reader = RoleReader()
        val engine = FakeEngine(TtsEngineType.SYSTEM)
        repeat(3) { reader.context(engine, TtsSettings(), null) }
        assertEquals(1, engine.voiceRequests)
        reader.context(FakeEngine(TtsEngineType.EDGE), TtsSettings(), null)
        val next = FakeEngine(TtsEngineType.OFFLINE)
        reader.context(next, TtsSettings(), null)
        assertEquals(1, next.voiceRequests)
    }
}
