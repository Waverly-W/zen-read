package com.zenread.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zenread.core.model.ComicSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val Context.comicDataStore: DataStore<Preferences> by preferencesDataStore(name = "comic_settings")

/**
 * Global comic reader defaults (docs/comic-reader.md §7). Per-book overrides live in Room
 * (`comic_book_settings`); volume-key paging and keep-screen-on stay in [ReaderSettingsRepository].
 * Not synced.
 */
@Singleton
class ComicSettingsRepository @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = context.comicDataStore

    val settings: Flow<ComicSettings> = store.data.map(ComicPreferences::read).distinctUntilChanged()

    suspend fun update(transform: (ComicSettings) -> ComicSettings) {
        store.edit { prefs -> ComicPreferences.write(prefs, transform(ComicPreferences.read(prefs))) }
    }
}

/**
 * Mapping between [ComicSettings] and its DataStore keys. Enum names are stored; unknown or
 * missing values (e.g. written by a newer version) fall back to the defaults.
 */
internal object ComicPreferences {
    private val READING_MODE = stringPreferencesKey("reading_mode")
    private val AUTO_DETECT_MODE = booleanPreferencesKey("auto_detect_mode")
    private val SCALE_TYPE = stringPreferencesKey("scale_type")
    private val ZOOM_START = stringPreferencesKey("zoom_start")
    // "double_page" held OFF, written with every other setting before double page had any UI;
    // a new key lets the AUTO default reach those installs. The old key is removed on write.
    private val DOUBLE_PAGE = stringPreferencesKey("double_page_mode")
    private val LEGACY_DOUBLE_PAGE = stringPreferencesKey("double_page")
    private val CROP_BORDERS = booleanPreferencesKey("crop_borders")
    private val WIDE_PAGE = stringPreferencesKey("wide_page")
    private val WEBTOON_GAP = stringPreferencesKey("webtoon_gap")
    private val TAP_SCHEME = stringPreferencesKey("tap_scheme")
    private val TAP_INVERT = stringPreferencesKey("tap_invert")
    private val BACKGROUND = stringPreferencesKey("background")
    private val TAP_HINT_SEEN = booleanPreferencesKey("tap_hint_seen")
    private val USE_LEGACY_READER = booleanPreferencesKey("use_legacy_reader")

    fun read(prefs: Preferences): ComicSettings {
        val defaults = ComicSettings()
        return ComicSettings(
            readingMode = prefs[READING_MODE].toEnum(defaults.readingMode),
            autoDetectMode = prefs[AUTO_DETECT_MODE] ?: defaults.autoDetectMode,
            scaleType = prefs[SCALE_TYPE].toEnum(defaults.scaleType),
            zoomStart = prefs[ZOOM_START].toEnum(defaults.zoomStart),
            doublePage = prefs[DOUBLE_PAGE].toEnum(defaults.doublePage),
            cropBorders = prefs[CROP_BORDERS] ?: defaults.cropBorders,
            widePage = prefs[WIDE_PAGE].toEnum(defaults.widePage),
            webtoonGap = prefs[WEBTOON_GAP].toEnum(defaults.webtoonGap),
            tapScheme = prefs[TAP_SCHEME].toEnum(defaults.tapScheme),
            tapInvert = prefs[TAP_INVERT].toEnum(defaults.tapInvert),
            background = prefs[BACKGROUND].toEnum(defaults.background),
            tapHintSeen = prefs[TAP_HINT_SEEN] ?: defaults.tapHintSeen,
            useLegacyReader = prefs[USE_LEGACY_READER] ?: defaults.useLegacyReader,
        )
    }

    fun write(prefs: MutablePreferences, settings: ComicSettings) {
        prefs[READING_MODE] = settings.readingMode.name
        prefs[AUTO_DETECT_MODE] = settings.autoDetectMode
        prefs[SCALE_TYPE] = settings.scaleType.name
        prefs[ZOOM_START] = settings.zoomStart.name
        prefs[DOUBLE_PAGE] = settings.doublePage.name
        prefs.remove(LEGACY_DOUBLE_PAGE)
        prefs[CROP_BORDERS] = settings.cropBorders
        prefs[WIDE_PAGE] = settings.widePage.name
        prefs[WEBTOON_GAP] = settings.webtoonGap.name
        prefs[TAP_SCHEME] = settings.tapScheme.name
        prefs[TAP_INVERT] = settings.tapInvert.name
        prefs[BACKGROUND] = settings.background.name
        prefs[TAP_HINT_SEEN] = settings.tapHintSeen
        prefs[USE_LEGACY_READER] = settings.useLegacyReader
    }

    private inline fun <reified E : Enum<E>> String?.toEnum(default: E): E =
        this?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default
}
