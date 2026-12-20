package com.zenread.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zenread.core.model.LibraryKind
import com.zenread.core.model.LibraryLayout
import com.zenread.core.model.LibrarySort
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.libraryDataStore: DataStore<Preferences> by preferencesDataStore(name = "library_settings")

/** Library screen preferences: the sort order, grid or list, books or articles, the private shelf's lock, and how a folder import is sorted. */
@Singleton
class LibrarySettingsRepository @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = context.libraryDataStore

    /** Unknown values (from a newer version) fall back to [LibrarySort.RECENT]. */
    val sort: Flow<LibrarySort> = store.data.map { prefs ->
        LibrarySort.entries.firstOrNull { it.name == prefs[SORT] } ?: LibrarySort.RECENT
    }

    /** Unknown values fall back to [LibraryLayout.GRID]. */
    val layout: Flow<LibraryLayout> = store.data.map { prefs ->
        LibraryLayout.entries.firstOrNull { it.name == prefs[LAYOUT] } ?: LibraryLayout.GRID
    }

    suspend fun setLayout(layout: LibraryLayout) {
        store.edit { it[LAYOUT] = layout.name }
    }

    /** Everything, only books or only web articles. Unknown values fall back to [LibraryKind.ALL]. */
    val kind: Flow<LibraryKind> = store.data.map { prefs ->
        LibraryKind.entries.firstOrNull { it.name == prefs[KIND] } ?: LibraryKind.ALL
    }

    suspend fun setKind(kind: LibraryKind) {
        store.edit { it[KIND] = kind.name }
    }

    /** Ask for the screen lock (fingerprint, face, PIN…) before showing private books. On by default. */
    val privateShelfLocked: Flow<Boolean> = store.data.map { it[PRIVATE_LOCK] ?: true }

    suspend fun setPrivateShelfLocked(locked: Boolean) {
        store.edit { it[PRIVATE_LOCK] = locked }
    }

    /**
     * Folder import: make shelf folders after the picked folder and its subfolders (true), or put
     * the books straight where the shelf is open (false). The last choice; on by default.
     */
    val folderImportByFolder: Flow<Boolean> = store.data.map { it[IMPORT_BY_FOLDER] ?: true }

    suspend fun setFolderImportByFolder(byFolder: Boolean) {
        store.edit { it[IMPORT_BY_FOLDER] = byFolder }
    }

    suspend fun setSort(sort: LibrarySort) {
        store.edit { it[SORT] = sort.name }
    }

    private companion object {
        val SORT = stringPreferencesKey("sort")
        val LAYOUT = stringPreferencesKey("layout")
        val KIND = stringPreferencesKey("kind")
        val PRIVATE_LOCK = booleanPreferencesKey("private_shelf_locked")
        val IMPORT_BY_FOLDER = booleanPreferencesKey("folder_import_by_folder")
    }
}
