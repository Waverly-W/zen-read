package com.zenread.data.review

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

data class ReviewSettings(
    /** Cards in the daily review, [ReviewScheduler.MIN_COUNT]..[ReviewScheduler.MAX_COUNT]. */
    val dailyCount: Int = ReviewScheduler.DEFAULT_COUNT,
)

/** Key mapping of `review_settings`; invalid or missing values fall back to the defaults. */
internal object ReviewPreferences {
    val DAILY_COUNT = intPreferencesKey("daily_count")

    fun read(prefs: Preferences): ReviewSettings {
        val defaults = ReviewSettings()
        return ReviewSettings(
            dailyCount = prefs[DAILY_COUNT]
                ?.takeIf { it in ReviewScheduler.MIN_COUNT..ReviewScheduler.MAX_COUNT }
                ?: defaults.dailyCount,
        )
    }
}

internal val Context.reviewDataStore: DataStore<Preferences> by preferencesDataStore(name = "review_settings")

/** Daily-review preferences in their own DataStore file, `review_settings`. */
@Singleton
class ReviewSettingsRepository @Inject constructor(@ApplicationContext context: Context) {
    private val store = context.reviewDataStore

    val settings: Flow<ReviewSettings> = store.data.map(ReviewPreferences::read)

    suspend fun current(): ReviewSettings = settings.first()

    suspend fun setDailyCount(count: Int) {
        store.edit { it[ReviewPreferences.DAILY_COUNT] = ReviewScheduler.clampCount(count) }
    }
}
