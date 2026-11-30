package com.zenread.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

private val Context.updateDataStore: DataStore<Preferences> by preferencesDataStore(name = "update_check")

/** When the app last checked for a new release on its own, so it does so once a day. */
@Singleton
class UpdateCheckRepository @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = context.updateDataStore

    /** The local date (ISO `yyyy-MM-dd`) of the last successful automatic check, if any. */
    suspend fun lastAutoCheckDay(): String? = store.data.first()[LAST_AUTO_CHECK_DAY]

    suspend fun setLastAutoCheckDay(day: String) {
        store.edit { it[LAST_AUTO_CHECK_DAY] = day }
    }

    private companion object {
        val LAST_AUTO_CHECK_DAY = stringPreferencesKey("last_auto_check_day")
    }
}
