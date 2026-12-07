package com.zenread.data.feeds.save

import com.zenread.core.model.ArticlePreview
import com.zenread.core.model.ArticlePreviewPromoter
import com.zenread.data.feeds.repo.FeedRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Saves a previewed article through [ArticleSaver.promote], reusing the previewed content. A preview
 * of a feed item also records the book on the item, so the 「订阅」 list opens the book next time.
 */
@Singleton
class ArticlePreviewPromoterImpl @Inject constructor(
    private val saver: ArticleSaver,
    private val feeds: FeedRepository,
) : ArticlePreviewPromoter {
    override suspend fun promote(preview: ArticlePreview): Long? {
        val bookId = (saver.promote(preview) as? SaveResult.Saved)?.bookId ?: return null
        preview.feedItemId?.let { feeds.setSavedBook(it, bookId) }
        return bookId
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class ArticleSaveModule {
    @Binds
    abstract fun articlePreviewPromoter(impl: ArticlePreviewPromoterImpl): ArticlePreviewPromoter
}
