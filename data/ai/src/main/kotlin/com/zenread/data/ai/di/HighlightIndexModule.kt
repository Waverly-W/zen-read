package com.zenread.data.ai.di

import android.content.Context
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.zenread.data.ai.highlights.HighlightIndexDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers

@Module
@InstallIn(SingletonComponent::class)
internal object HighlightIndexModule {
    /**
     * Highlight chat index (`highlight_index.db`, docs/highlight-chat.md). A cache of the
     * library's annotations, so schema changes simply rebuild it.
     */
    @Provides
    @Singleton
    fun highlightIndexDatabase(@ApplicationContext context: Context): HighlightIndexDatabase =
        Room.databaseBuilder(
            context,
            HighlightIndexDatabase::class.java,
            context.getDatabasePath(HighlightIndexDatabase.FILE_NAME).absolutePath,
        )
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .addCallback(HighlightIndexDatabase.FtsCallback)
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
}
