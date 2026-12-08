package com.zenread.feature.feeds.list

import com.zenread.core.model.FeedArticle
import com.zenread.core.model.FeedArticleNavigator
import com.zenread.core.model.FeedNeighbours
import com.zenread.feature.feeds.data.FeedsGateway
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 「上一篇 / 下一篇」 in the reader (docs/feeds.md §8.1). Opening an item from the 「订阅」 list
 * remembers the list as it was shown ([remember]); the reader then moves through that snapshot.
 * A snapshot rather than a query: in 「未读」, the article just read is no longer unread, and
 * 「上一篇」 should still lead back to it. Kept in memory only; after the process is killed the
 * reader simply shows no buttons.
 */
@Singleton
class FeedReadingQueue internal constructor(private val opener: ArticleOpener) : FeedArticleNavigator {
    @Inject
    internal constructor(gateway: FeedsGateway) : this(ArticleOpener(gateway))

    @Volatile
    private var ids: List<Long> = emptyList()

    /** The list the reader is being opened from, in the order shown. */
    fun remember(itemIds: List<Long>) {
        ids = itemIds.toList()
    }

    override fun neighbours(feedItemId: Long): FeedNeighbours? {
        val list = ids
        val index = list.indexOf(feedItemId).takeIf { it >= 0 } ?: return null
        return FeedNeighbours(previous = list.getOrNull(index - 1), next = list.getOrNull(index + 1))
    }

    override suspend fun open(feedItemId: Long): FeedArticle? = when (val target = opener.open(feedItemId)) {
        is OpenTarget.Book -> FeedArticle.Book(feedItemId, target.bookId)
        is OpenTarget.Preview -> FeedArticle.Preview(feedItemId, target.preview)
        OpenTarget.Unavailable -> null
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class FeedReadingQueueModule {
    @Binds
    abstract fun feedArticleNavigator(impl: FeedReadingQueue): FeedArticleNavigator
}
