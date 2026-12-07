package com.zenread.data.feeds.db

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object FeedsDatabaseModule {
    @Provides
    @Singleton
    fun feedsDatabase(@ApplicationContext context: Context): FeedsDatabase = FeedsDatabase.build(context)

    @Provides
    fun feedsDao(db: FeedsDatabase): FeedsDao = db.feeds()
}
