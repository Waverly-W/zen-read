package com.zenread.data.tts.roles

import androidx.room.withTransaction
import com.zenread.core.common.BookHolder
import com.zenread.core.common.BookMove
import com.zenread.core.common.BookMoveListener
import com.zenread.data.tts.TtsPlaybackController
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Inject
import kotlinx.coroutines.flow.first

/**
 * The chapters of a TXT were redone (docs/txt-chapters.md): the cast and the voices the reader
 * picked stay, with the chapter each speaker first appears in; who says which line is a cache by
 * chapter and is worked out again.
 */
internal class CastBookMove @Inject constructor(private val db: CastDatabase) : BookMoveListener {
    override suspend fun onBookMoved(move: BookMove) = db.withTransaction {
        val dao = db.cast()
        dao.deleteTexts(move.bookId)
        for (member in dao.members(move.bookId).first()) {
            val start = move.mapLocation("epubcfi(/6/${2 * (member.firstSection + 1)}!/4)") ?: continue
            val section = SECTION.find(start)?.groupValues?.get(1)?.toIntOrNull()?.let { it / 2 - 1 } ?: continue
            if (section != member.firstSection) dao.setFirstSection(move.bookId, member.name, section)
        }
    }

    private companion object {
        val SECTION = Regex("^epubcfi\\(/6/(\\d+)!")
    }
}

/** Read-aloud keeps a page of the book open; it ends when the book gets another file. */
internal class TtsBookHolder @Inject constructor(private val controller: TtsPlaybackController) : BookHolder {
    override fun release(bookId: Long) {
        if (controller.isReading(bookId)) controller.stop()
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class TtsBookMovesModule {
    @Binds
    @IntoSet
    abstract fun castMove(listener: CastBookMove): BookMoveListener

    @Binds
    @IntoSet
    abstract fun holder(holder: TtsBookHolder): BookHolder
}
