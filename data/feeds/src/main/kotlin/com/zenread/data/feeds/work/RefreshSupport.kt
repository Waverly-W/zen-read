package com.zenread.data.feeds.work

import android.content.Context
import android.net.ConnectivityManager
import com.zenread.data.feeds.extract.ArticleExtractor
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject

/** Whether the current connection is unmetered (Wi-Fi), where full-text extraction may run. */
fun interface NetworkState {
    fun isUnmetered(): Boolean
}

class AndroidNetworkState @Inject constructor(@ApplicationContext private val context: Context) : NetworkState {
    override fun isUnmetered(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return manager.activeNetwork != null && !manager.isActiveNetworkMetered
    }
}

/** The article HTML of a page for feeds with 「抓取全文」 (docs/feeds.md §7), or null when none is found. */
fun interface FullTextSource {
    suspend fun extract(url: String): String?
}

class ReadabilityFullTextSource @Inject constructor(private val extractor: ArticleExtractor) : FullTextSource {
    override suspend fun extract(url: String): String? {
        if (!extractor.isSupported) return null
        return extractor.extract(url)?.contentHtml?.takeIf { it.isNotBlank() }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class FeedRefreshModule {
    @Binds
    abstract fun networkState(impl: AndroidNetworkState): NetworkState

    @Binds
    abstract fun fullTextSource(impl: ReadabilityFullTextSource): FullTextSource
}
