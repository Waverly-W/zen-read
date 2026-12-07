package com.zenread.data.feeds.save

import com.zenread.core.model.ArticlePreview
import com.zenread.core.model.ArticlePreviewPromoter
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/** Saves a previewed article through [ArticleSaver.promote], reusing the previewed content. */
@Singleton
class ArticlePreviewPromoterImpl @Inject constructor(private val saver: ArticleSaver) : ArticlePreviewPromoter {
    override suspend fun promote(preview: ArticlePreview): Long? =
        (saver.promote(preview) as? SaveResult.Saved)?.bookId
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class ArticleSaveModule {
    @Binds
    abstract fun articlePreviewPromoter(impl: ArticlePreviewPromoterImpl): ArticlePreviewPromoter
}
