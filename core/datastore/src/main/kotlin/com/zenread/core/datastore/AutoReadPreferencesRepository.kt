package com.zenread.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

private val Context.autoReadDataStore: DataStore<Preferences> by preferencesDataStore(name = "auto_read")

/** The speed auto reading was last used at (docs/auto-read.md); one speed for all books. */
@Singleton
class AutoReadPreferencesRepository @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = context.autoReadDataStore

    /** Null until the speed was changed once. */
    suspend fun speed(): Float? = store.data.first()[SPEED]

    suspend fun setSpeed(speed: Float) {
        store.edit { it[SPEED] = speed }
    }

    private companion object {
        val SPEED = floatPreferencesKey("speed")
    }
}
