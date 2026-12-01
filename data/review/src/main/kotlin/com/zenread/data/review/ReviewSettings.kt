package com.zenread.data.review

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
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
    val reminderEnabled: Boolean = false,
    /** Local time of the reminder, minutes after midnight. */
    val reminderMinuteOfDay: Int = ReminderTime.DEFAULT_MINUTE_OF_DAY,
)

/** Key mapping of `review_settings`; invalid or missing values fall back to the defaults. */
internal object ReviewPreferences {
    val DAILY_COUNT = intPreferencesKey("daily_count")
    val REMINDER_ENABLED = booleanPreferencesKey("reminder_enabled")
    val REMINDER_MINUTE = intPreferencesKey("reminder_minute")

    /** Epoch day of the last reminder shown, so one day never gets two. */
    val REMINDED_DAY = longPreferencesKey("reminded_day")

    fun read(prefs: Preferences): ReviewSettings {
        val defaults = ReviewSettings()
        return ReviewSettings(
            dailyCount = prefs[DAILY_COUNT]
                ?.takeIf { it in ReviewScheduler.MIN_COUNT..ReviewScheduler.MAX_COUNT }
                ?: defaults.dailyCount,
            reminderEnabled = prefs[REMINDER_ENABLED] ?: defaults.reminderEnabled,
            reminderMinuteOfDay = prefs[REMINDER_MINUTE]?.takeIf(ReminderTime::isValid) ?: defaults.reminderMinuteOfDay,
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

    suspend fun setReminder(enabled: Boolean, minuteOfDay: Int? = null) {
        store.edit { prefs ->
            prefs[ReviewPreferences.REMINDER_ENABLED] = enabled
            minuteOfDay?.takeIf(ReminderTime::isValid)?.let { prefs[ReviewPreferences.REMINDER_MINUTE] = it }
        }
    }

    /** True the first time it is called for [day]; false if that day already had a reminder. */
    internal suspend fun claimReminderDay(day: Long): Boolean {
        var claimed = false
        store.edit { prefs ->
            if (prefs[ReviewPreferences.REMINDED_DAY] != day) {
                prefs[ReviewPreferences.REMINDED_DAY] = day
                claimed = true
            }
        }
        return claimed
    }
}
