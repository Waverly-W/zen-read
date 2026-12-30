package com.zenread.data.tts.roles

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.zenread.data.tts.TtsEngineType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CastRepositoryTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), CastDatabase::class.java).build()
    private val repository = CastRepository(db)

    @After
    fun close() = db.close()

    private fun text(section: Int, speaker: String?) = AttributedText(section, "“好。”", listOf(AttributedLine(0, 4, speaker)))

    @Test
    fun `saves the text and grows the cast`() = runBlocking {
        repository.add(1, listOf(text(4, "甲"), text(6, "乙")), listOf(Speaker("甲", SpeakerGender.MALE), Speaker("无关", SpeakerGender.MALE)))
        repository.markHeard(1, "甲")
        repository.add(1, listOf(text(6, "甲"), text(6, null)), listOf(Speaker("甲", SpeakerGender.MALE)))
        assertEquals(
            listOf(CastMember("甲", SpeakerGender.MALE, 0, 4, heard = true), CastMember("乙", SpeakerGender.UNKNOWN, -1, 6)),
            repository.members(1).first(),
        )
        assertEquals(listOf("乙", "甲", null), repository.texts(1, setOf(6)).map { it.lines.single().speaker })
        assertTrue(repository.members(2).first().isEmpty())
    }

    @Test
    fun `keeps the text of the last books only`() = runBlocking {
        for (book in 1L..21L) repository.add(book, listOf(text(4, "甲")), emptyList())
        assertTrue(repository.texts(1, setOf(4)).isEmpty())
        assertEquals(1, repository.texts(2, setOf(4)).size)
        assertEquals(1, repository.members(1).first().size)
    }

    @Test
    fun `picked voices per engine`() = runBlocking {
        repository.setVoice(1, "甲", TtsEngineType.EDGE, "a")
        repository.setVoice(1, "甲", TtsEngineType.EDGE, "b")
        repository.setVoice(1, "甲", TtsEngineType.OFFLINE, "c")
        repository.setVoice(1, "甲", TtsEngineType.OFFLINE, null)
        assertEquals(listOf(CastVoice("甲", TtsEngineType.EDGE, "b")), repository.voices(1).first())
    }
}
