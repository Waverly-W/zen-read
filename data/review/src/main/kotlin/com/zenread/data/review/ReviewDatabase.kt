package com.zenread.data.review

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/**
 * Review state per highlight, keyed by the annotation's sync uuid. No foreign key: the
 * annotation lives in another database. A deleted annotation leaves its row behind, which is
 * simply never read again (rows are a few dozen bytes).
 */
@Entity(tableName = "review_items")
data class ReviewItemEntity(
    @PrimaryKey val uuid: String,
    val level: Int,
    val never: Boolean,
    @ColumnInfo(name = "last_shown_day") val lastShownDay: Long?,
    @ColumnInfo(name = "times_shown") val timesShown: Int,
    /** UTC millis of the last change; the clock for a future sync (docs/daily-review.md). */
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/** A day's queue for one filter ([ReviewFilter.key]), so it does not change when reopened. */
@Entity(tableName = "review_queue", primaryKeys = ["day", "queue_key", "position"])
data class ReviewQueueEntity(
    val day: Long,
    @ColumnInfo(name = "queue_key") val queueKey: String,
    val position: Int,
    val uuid: String,
    val done: Boolean,
)

/** Days on which the daily review was finished (for the streak). */
@Entity(tableName = "review_days")
data class ReviewDayEntity(
    @PrimaryKey val day: Long,
    @ColumnInfo(name = "completed_at") val completedAt: Long,
    val count: Int,
)

@Dao
interface ReviewDao {
    @Query("SELECT * FROM review_items")
    suspend fun items(): List<ReviewItemEntity>

    @Query("SELECT * FROM review_items WHERE uuid = :uuid")
    suspend fun item(uuid: String): ReviewItemEntity?

    @Upsert
    suspend fun upsertItem(item: ReviewItemEntity)

    @Query("DELETE FROM review_items WHERE uuid = :uuid")
    suspend fun deleteItem(uuid: String)

    @Query("SELECT COUNT(*) FROM review_items WHERE never = 1")
    fun observeNeverCount(): Flow<Int>

    @Query("UPDATE review_items SET never = 0, updated_at = :now WHERE never = 1")
    suspend fun clearNever(now: Long)

    @Query("SELECT * FROM review_queue WHERE day = :day AND queue_key = :key ORDER BY position")
    suspend fun queue(day: Long, key: String): List<ReviewQueueEntity>

    @Query("SELECT * FROM review_queue WHERE day = :day AND queue_key = :key ORDER BY position")
    fun observeQueue(day: Long, key: String): Flow<List<ReviewQueueEntity>>

    @Query("DELETE FROM review_queue WHERE day = :day AND queue_key = :key")
    suspend fun deleteQueue(day: Long, key: String)

    @Query("DELETE FROM review_queue WHERE day < :day")
    suspend fun deleteQueuesBefore(day: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertQueue(entries: List<ReviewQueueEntity>)

    @Query("UPDATE review_queue SET done = :done WHERE day = :day AND queue_key = :key AND uuid = :uuid")
    suspend fun setDone(day: Long, key: String, uuid: String, done: Boolean)

    @Transaction
    suspend fun replaceQueue(day: Long, key: String, entries: List<ReviewQueueEntity>) {
        deleteQueue(day, key)
        insertQueue(entries)
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertDay(day: ReviewDayEntity)

    @Query("DELETE FROM review_days WHERE day = :day")
    suspend fun deleteDay(day: Long)

    @Query("SELECT day FROM review_days")
    fun observeCompletedDays(): Flow<List<Long>>
}

@Database(
    entities = [ReviewItemEntity::class, ReviewQueueEntity::class, ReviewDayEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class ReviewDatabase : RoomDatabase() {
    abstract fun reviewDao(): ReviewDao

    companion object {
        const val NAME = "review.db"
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal object ReviewDatabaseModule {
    /**
     * `review.db`, separate from the main library database (ARCHITECTURE.md §7.1). It holds the
     * reader's own choices, not a cache, so later schema versions need real migrations.
     */
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): ReviewDatabase =
        Room.databaseBuilder(context, ReviewDatabase::class.java, ReviewDatabase.NAME).build()

    @Provides
    fun dao(db: ReviewDatabase): ReviewDao = db.reviewDao()
}

internal fun ReviewItemEntity.asState() = ReviewItemState(uuid, level, never, lastShownDay, timesShown)

internal fun ReviewItemState.asEntity(now: Long) = ReviewItemEntity(uuid, level, never, lastShownDay, timesShown, now)
