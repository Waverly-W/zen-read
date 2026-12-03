package com.zenread.data.ai.di

import android.content.Context
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.zenread.data.ai.comments.CommentsDatabase
import com.zenread.data.ai.comments.CommentsSync
import com.zenread.data.sync.engine.SyncExtension
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers

@Module
@InstallIn(SingletonComponent::class)
internal object CommentsModule {
    /**
     * AI reader comments (`ai_comments.db`, docs/ai-comments.md §10). Holds the reader's own
     * comments and switches, so there is deliberately no destructive migration fallback.
     */
    @Provides
    @Singleton
    fun commentsDatabase(@ApplicationContext context: Context): CommentsDatabase =
        Room.databaseBuilder(
            context,
            CommentsDatabase::class.java,
            context.getDatabasePath(CommentsDatabase.FILE_NAME).absolutePath,
        )
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .build()
}

/** 书友圈 syncs through the library's WebDAV / S3 sync (`data:sync` collects the set). */
@Module
@InstallIn(SingletonComponent::class)
internal abstract class CommentsSyncModule {
    @Binds
    @IntoSet
    abstract fun commentsSync(sync: CommentsSync): SyncExtension
}
