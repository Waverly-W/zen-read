package com.zenread.feature.reader

import com.zenread.core.model.ArticlePreview
import com.zenread.core.model.ArticlePreviewPromoter
import com.zenread.core.model.FeedArticleNavigator
import dagger.BindsOptionalOf
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * The reader asks for `Optional<ArticlePreviewPromoter>`: `data:feeds` binds the promoter, and
 * without it the preview has no 「收进书架」 (docs/feeds.md §8).
 */
@Module
@InstallIn(SingletonComponent::class)
internal abstract class ArticlePreviewModule {
    @BindsOptionalOf
    abstract fun articlePreviewPromoter(): ArticlePreviewPromoter

    /** 「上一篇 / 下一篇」 between feed articles (docs/feeds.md §8.1); bound by `feature:feeds`. */
    @BindsOptionalOf
    abstract fun feedArticleNavigator(): FeedArticleNavigator
}

/** Saves [ArticlePreview] (a plain `core:model` class) in [ReaderKey]'s back stack state. */
object ArticlePreviewSerializer : KSerializer<ArticlePreview> {
    @Serializable
    private data class Surrogate(val url: String, val filePath: String, val title: String, val feedItemId: Long? = null)

    override val descriptor: SerialDescriptor = Surrogate.serializer().descriptor

    override fun serialize(encoder: Encoder, value: ArticlePreview) =
        encoder.encodeSerializableValue(
            Surrogate.serializer(),
            Surrogate(value.url, value.filePath, value.title, value.feedItemId),
        )

    override fun deserialize(decoder: Decoder): ArticlePreview =
        decoder.decodeSerializableValue(Surrogate.serializer()).let {
            ArticlePreview(it.url, it.filePath, it.title, it.feedItemId)
        }
}
