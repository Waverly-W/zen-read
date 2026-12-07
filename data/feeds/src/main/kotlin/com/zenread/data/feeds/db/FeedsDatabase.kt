package com.zenread.data.feeds.db

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.useReaderConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.Dispatchers

/**
 * `feeds.db` (docs/feeds.md §3): subscriptions, folders, cached articles and their FTS5 index.
 *
 * Not a cache: the schema is exported to `data/feeds/schemas/` and every change needs a migration.
 * It runs on [BundledSQLiteDriver] because the platform SQLite does not reliably ship FTS5
 * (ARCHITECTURE §6), so use `useWriterConnection { it.immediateTransaction { … } }` for
 * transactions, not `withTransaction`.
 */
@Database(
    entities = [
        FeedEntity::class,
        FeedFolderEntity::class,
        FeedFolderLinkEntity::class,
        FeedItemEntity::class,
        FeedTombstoneEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class FeedsDatabase : RoomDatabase() {
    abstract fun feeds(): FeedsDao

    @Volatile
    private var ftsChecked: Boolean? = null

    /** Whether `feed_items_fts` exists (FTS5 compiled into the SQLite in use). */
    suspend fun hasFts(): Boolean = ftsChecked ?: useReaderConnection { connection ->
        connection.usePrepared("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = '$FTS_TABLE'") { it.step() }
    }.also { ftsChecked = it }

    /**
     * Creates what Room cannot declare (Room only knows FTS3/4): the FTS5 table, keyed by item id,
     * and a trigger that drops an item's terms when the item goes (including by cascade on unsubscribe).
     */
    object FtsCallback : Callback() {
        override fun onOpen(connection: SQLiteConnection) {
            try {
                connection.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS $FTS_TABLE USING fts5(terms, tokenize = 'unicode61 remove_diacritics 2')",
                )
                connection.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS feed_items_fts_delete AFTER DELETE ON feed_items " +
                        "BEGIN DELETE FROM $FTS_TABLE WHERE rowid = old.id; END",
                )
            } catch (e: Exception) {
                Log.w("ZenFeeds", "FTS5 unavailable, feed search falls back to LIKE", e)
            }
        }
    }

    companion object {
        const val NAME = "feeds.db"
        const val FTS_TABLE = "feed_items_fts"

        fun build(context: Context): FeedsDatabase =
            Room.databaseBuilder(context, FeedsDatabase::class.java, context.getDatabasePath(NAME).absolutePath)
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .addCallback(FtsCallback)
                .build()
    }
}
