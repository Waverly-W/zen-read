package com.zenread.core.database

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Database(
    entities = [
        BookEntity::class,
        AnnotationEntity::class,
        SyncTombstoneEntity::class,
        ReadingSessionEntity::class,
        BookFinishEntity::class,
        BookGroupEntity::class,
        ComicBookSettingsEntity::class,
        TagEntity::class,
        AnnotationTagEntity::class,
        ArticleEntity::class,
        BookReplacementEntity::class,
    ],
    version = 13,
    exportSchema = true,
    // 2 → 3 and 3 → 4 are the manual MIGRATION_2_3 and MIGRATION_3_4 (see Migrations.kt).
    // 4 → 5 only adds the book_groups table and two nullable/defaulted book columns;
    // 5 → 6 adds two defaulted book columns (private books); 6 → 7 only adds comic_book_settings.
    // 7 → 8 is the manual MIGRATION_7_8 (annotation tags).
    // 8 → 9 only adds the defaulted comic_book_settings.pdf_as_comic column.
    // 9 → 10 only adds book_groups.parent_uuid (nullable) and parent_updated_at (defaulted): nested folders.
    // 10 → 11 only adds the articles table (saved web articles, docs/feeds.md §6.2).
    // 11 → 12 makes reading_sessions.book_id nullable and adds article_url (Room rebuilds the
    // table): reading time of articles read in preview (docs/feeds.md §18).
    // 12 → 13 only adds the book_replacements table (docs/txt-chapters.md).
    autoMigrations = [
        AutoMigration(from = 1, to = 2),
        AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7),
        AutoMigration(from = 8, to = 9),
        AutoMigration(from = 9, to = 10),
        AutoMigration(from = 10, to = 11),
        AutoMigration(from = 11, to = 12),
        AutoMigration(from = 12, to = 13),
    ],
)
abstract class ZenReadDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun annotationDao(): AnnotationDao
    abstract fun syncDao(): SyncDao
    abstract fun readingStatsDao(): ReadingStatsDao
    abstract fun bookGroupDao(): BookGroupDao
    abstract fun comicBookSettingsDao(): ComicBookSettingsDao
    abstract fun tagDao(): TagDao
    abstract fun articleDao(): ArticleDao
    abstract fun bookReplacementDao(): BookReplacementDao

    companion object {
        const val NAME = "zenread.db"

        /** Tables whose changes must reach other devices. Reading statistics are not synced yet. */
        val SYNCED_TABLES = arrayOf("books", "annotations", "sync_tombstones", "book_groups", "annotation_tags", "book_replacements")
    }
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): ZenReadDatabase =
        Room.databaseBuilder(context, ZenReadDatabase::class.java, ZenReadDatabase.NAME)
            .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_7_8)
            .build()

    @Provides
    fun bookDao(db: ZenReadDatabase): BookDao = db.bookDao()

    @Provides
    fun annotationDao(db: ZenReadDatabase): AnnotationDao = db.annotationDao()

    @Provides
    fun syncDao(db: ZenReadDatabase): SyncDao = db.syncDao()

    @Provides
    fun readingStatsDao(db: ZenReadDatabase): ReadingStatsDao = db.readingStatsDao()

    @Provides
    fun bookGroupDao(db: ZenReadDatabase): BookGroupDao = db.bookGroupDao()

    @Provides
    fun comicBookSettingsDao(db: ZenReadDatabase): ComicBookSettingsDao = db.comicBookSettingsDao()

    @Provides
    fun tagDao(db: ZenReadDatabase): TagDao = db.tagDao()

    @Provides
    fun articleDao(db: ZenReadDatabase): ArticleDao = db.articleDao()

    @Provides
    fun bookReplacementDao(db: ZenReadDatabase): BookReplacementDao = db.bookReplacementDao()
}
