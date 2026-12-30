package com.zenread.data.ai

import com.zenread.core.common.BookMove
import com.zenread.core.common.BookMoveListener
import com.zenread.data.ai.comments.CommentsRepository
import com.zenread.data.ai.history.ConversationRepository
import com.zenread.data.ai.lookup.GlossaryRepository
import com.zenread.data.ai.rag.BookIndexManager
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Inject

/**
 * The chapters of a TXT were redone (docs/txt-chapters.md): conversations, glossaries and 书友圈
 * follow the book. The search index is by chapter and is built again when it is next needed.
 */
internal class AiBookMove @Inject constructor(
    private val conversations: ConversationRepository,
    private val glossaries: GlossaryRepository,
    private val comments: CommentsRepository,
    private val index: BookIndexManager,
) : BookMoveListener {
    override suspend fun onBookMoved(move: BookMove) {
        conversations.moveBook(move)
        glossaries.moveBook(move)
        comments.moveBook(move)
        index.delete(move.bookId)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class AiBookMoveModule {
    @Binds
    @IntoSet
    abstract fun listener(listener: AiBookMove): BookMoveListener
}
