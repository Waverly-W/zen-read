package com.zenread.data.tts.roles

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import com.zenread.data.tts.TtsEngineType
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

/** The speakers worked out for each book, and the voices the reader gave them. */
interface CastStore {
    /** Worked-out text of the chapters [sections], oldest first. */
    suspend fun texts(bookId: Long, sections: Set<Int>): List<AttributedText>

    fun members(bookId: Long): Flow<List<CastMember>>

    fun voices(bookId: Long): Flow<List<CastVoice>>

    /** Saves newly worked-out [texts] and the [speakers] in them; returns the whole cast. */
    suspend fun add(bookId: Long, texts: List<AttributedText>, speakers: List<Speaker>): List<CastMember>

    suspend fun markHeard(bookId: Long, name: String)

    /** Null goes back to the automatic voice. */
    suspend fun setVoice(bookId: Long, name: String, engine: TtsEngineType, voice: String?)
}

@Singleton
internal class CastRepository @Inject constructor(private val db: CastDatabase) : CastStore {
    private val dao get() = db.cast()

    override suspend fun texts(bookId: Long, sections: Set<Int>): List<AttributedText> =
        dao.texts(bookId, sections).mapNotNull { row ->
            val lines = runCatching { json.decodeFromString<List<AttributedLine>>(row.lines) }.getOrNull() ?: return@mapNotNull null
            AttributedText(row.section, row.text, lines)
        }

    override fun members(bookId: Long): Flow<List<CastMember>> = dao.members(bookId).map { rows -> rows.map { it.toModel() } }

    override fun voices(bookId: Long): Flow<List<CastVoice>> = dao.voices(bookId).map { rows ->
        rows.mapNotNull { row ->
            val engine = TtsEngineType.entries.firstOrNull { it.name == row.engine } ?: return@mapNotNull null
            CastVoice(row.name, engine, row.voice)
        }
    }

    override suspend fun add(bookId: Long, texts: List<AttributedText>, speakers: List<Speaker>): List<CastMember> = db.withTransaction {
        dao.addTexts(
            texts.map {
                AttributedTextEntity(
                    bookId = bookId,
                    section = it.section,
                    text = it.text,
                    lines = json.encodeToString(it.lines),
                    createdAt = System.currentTimeMillis(),
                )
            },
        )
        dao.pruneTexts(KEEP_BOOKS)
        val genders = speakers.associateBy { it.name }
        var members = dao.members(bookId).first().map { it.toModel() }
        for (text in texts) {
            val names = text.lines.mapNotNull { it.speaker }.distinct()
            members = CastBook.merge(members, names.map { genders[it] ?: Speaker(it, SpeakerGender.UNKNOWN) }, text.section)
        }
        dao.saveMembers(
            members.mapIndexed { i, m -> CastMemberEntity(bookId, m.name, m.gender.name, m.ordinal, m.firstSection, m.heard, i) },
        )
        members
    }

    override suspend fun markHeard(bookId: Long, name: String) = dao.markHeard(bookId, name)

    override suspend fun setVoice(bookId: Long, name: String, engine: TtsEngineType, voice: String?) =
        if (voice == null) dao.deleteVoice(bookId, name, engine.name) else dao.saveVoice(CastVoiceEntity(bookId, name, engine.name, voice))

    private fun CastMemberEntity.toModel() = CastMember(
        name = name,
        gender = SpeakerGender.entries.firstOrNull { it.name == gender } ?: SpeakerGender.UNKNOWN,
        ordinal = ordinal,
        firstSection = firstSection,
        heard = heard,
    )

    private companion object {
        const val KEEP_BOOKS = 20
        val json = Json { ignoreUnknownKeys = true }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class CastModule {
    @Binds
    abstract fun castStore(impl: CastRepository): CastStore

    companion object {
        /** Holds voices the reader picked, so there is no destructive migration fallback. */
        @Provides
        @Singleton
        fun castDatabase(@ApplicationContext context: Context): CastDatabase =
            Room.databaseBuilder(context, CastDatabase::class.java, "tts_cast.db").build()
    }
}
