package com.zenread.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zenread.core.model.LibrarySort
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.libraryDataStore: DataStore<Preferences> by preferencesDataStore(name = "library_settings")

/** Library screen preferences: the sort order. */
@Singleton
class LibrarySettingsRepository @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = context.libraryDataStore

    /** Unknown values (from a newer version) fall back to [LibrarySort.RECENT]. */
    val sort: Flow<LibrarySort> = store.data.map { prefs ->
        LibrarySort.entries.firstOrNull { it.name == prefs[SORT] } ?: LibrarySort.RECENT
    }

    suspend fun setSort(sort: LibrarySort) {
        store.edit { it[SORT] = sort.name }
    }

    private companion object {
        val SORT = stringPreferencesKey("sort")
    }
}
