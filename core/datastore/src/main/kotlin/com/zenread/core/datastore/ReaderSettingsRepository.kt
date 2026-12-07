package com.zenread.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.zenread.core.model.ArticleTypography
import com.zenread.core.model.PageTurnStyle
import com.zenread.core.model.ReaderFont
import com.zenread.core.model.ReaderSettings
import com.zenread.core.model.ReadingTheme
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.readerDataStore: DataStore<Preferences> by preferencesDataStore(name = "reader_settings")

@Singleton
class ReaderSettingsRepository @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = context.readerDataStore

    val settings: Flow<ReaderSettings> = store.data.map { it.toSettings() }

    /**
     * What web articles read with: [settings] with the article typography on top
     * ([ArticleTypography.apply]). Theme and the other shared options come from the book settings.
     */
    val articleSettings: Flow<ReaderSettings> =
        store.data.map { ArticleTypography.apply(it.toSettings(), it.toArticleTypography()) }

    /**
     * Changes the article typography. [transform] gets and returns full settings as
     * [articleSettings] shows them; only the article fields are kept, so a change to a shared
     * option (theme, reading aids…) made from an article goes to the book settings.
     */
    suspend fun updateArticle(transform: (ReaderSettings) -> ReaderSettings) {
        store.edit { prefs ->
            val book = prefs.toSettings()
            val current = ArticleTypography.apply(book, prefs.toArticleTypography())
            val next = transform(current)
            prefs[ARTICLE_FONT_SCALE] = next.fontScale
            prefs[ARTICLE_LINE_HEIGHT] = next.lineHeight
            prefs[ARTICLE_PARAGRAPH_SPACING] = next.paragraphSpacing
            prefs[ARTICLE_SIDE_MARGIN] = next.sideMargin
            prefs[ARTICLE_FONT] = next.font.id
            prefs[ARTICLE_LATIN_FONT] = next.latinFont?.id.orEmpty()
            prefs[ARTICLE_FONT_WEIGHT] = next.fontWeight
            // Shared options changed from an article apply to books too; the book's own
            // typography, page turn and columns stay as they were.
            val shared = next.copy(
                fontScale = book.fontScale,
                lineHeight = book.lineHeight,
                paragraphSpacing = book.paragraphSpacing,
                sideMargin = book.sideMargin,
                font = book.font,
                latinFont = book.latinFont,
                fontWeight = book.fontWeight,
                textIndent = book.textIndent,
                pageTurn = book.pageTurn,
                columnLayout = book.columnLayout,
            )
            prefs[THEME] = shared.theme.name
            prefs[SCREEN_ON_MINUTES] = shared.screenOnMinutes
            prefs[VOLUME_KEY_PAGING] = shared.volumeKeyPaging
            ReaderDisplayPreferences.write(prefs, shared)
            ReaderAidPreferences.write(prefs, shared)
        }
    }

    private fun Preferences.toArticleTypography(): ReaderSettings {
        val d = ArticleTypography.DEFAULTS
        return d.copy(
            fontScale = (this[ARTICLE_FONT_SCALE] ?: d.fontScale)
                .coerceIn(ReaderSettings.FONT_SCALE_MIN, ReaderSettings.FONT_SCALE_MAX),
            lineHeight = (this[ARTICLE_LINE_HEIGHT] ?: d.lineHeight)
                .coerceIn(ReaderSettings.LINE_HEIGHT_MIN, ReaderSettings.LINE_HEIGHT_MAX),
            paragraphSpacing = (this[ARTICLE_PARAGRAPH_SPACING] ?: d.paragraphSpacing)
                .coerceIn(ReaderSettings.PARAGRAPH_SPACING_MIN, ReaderSettings.PARAGRAPH_SPACING_MAX),
            sideMargin = (this[ARTICLE_SIDE_MARGIN] ?: d.sideMargin)
                .coerceIn(ReaderSettings.SIDE_MARGIN_MIN, ReaderSettings.SIDE_MARGIN_MAX),
            font = ReaderFont.parse(this[ARTICLE_FONT]) ?: d.font,
            latinFont = ReaderFont.parse(this[ARTICLE_LATIN_FONT]).takeUnless { it == ReaderFont.Book },
            fontWeight = (this[ARTICLE_FONT_WEIGHT] ?: d.fontWeight)
                .coerceIn(ReaderSettings.FONT_WEIGHT_MIN, ReaderSettings.FONT_WEIGHT_MAX),
        )
    }

    suspend fun update(transform: (ReaderSettings) -> ReaderSettings) {
        store.edit { prefs ->
            val next = transform(prefs.toSettings())
            prefs[FONT_SCALE] = next.fontScale
            prefs[LINE_HEIGHT] = next.lineHeight
            prefs[PARAGRAPH_SPACING] = next.paragraphSpacing
            prefs[TEXT_INDENT] = next.textIndent
            prefs[SIDE_MARGIN] = next.sideMargin
            prefs[PAGE_TURN] = next.pageTurn.name
            prefs[THEME] = next.theme.name
            prefs[FONT] = next.font.id
            prefs[LATIN_FONT] = next.latinFont?.id.orEmpty()
            prefs[FONT_WEIGHT] = next.fontWeight
            prefs[SCREEN_ON_MINUTES] = next.screenOnMinutes
            prefs[VOLUME_KEY_PAGING] = next.volumeKeyPaging
            ReaderDisplayPreferences.write(prefs, next)
            ReaderAidPreferences.write(prefs, next)
        }
    }

    private fun Preferences.toSettings(): ReaderSettings {
        val defaults = ReaderSettings()
        val settings = ReaderSettings(
            fontScale = this[FONT_SCALE] ?: defaults.fontScale,
            lineHeight = this[LINE_HEIGHT] ?: defaults.lineHeight,
            paragraphSpacing = this[PARAGRAPH_SPACING] ?: defaults.paragraphSpacing,
            textIndent = this[TEXT_INDENT] ?: defaults.textIndent,
            sideMargin = this[SIDE_MARGIN] ?: defaults.sideMargin,
            pageTurn = this[PAGE_TURN].toEnum(defaults.pageTurn),
            theme = this[THEME].toEnum(defaults.theme),
            font = ReaderFont.parse(this[FONT]) ?: defaults.font,
            latinFont = ReaderFont.parse(this[LATIN_FONT]).takeUnless { it == ReaderFont.Book },
            fontWeight = (this[FONT_WEIGHT] ?: defaults.fontWeight)
                .coerceIn(ReaderSettings.FONT_WEIGHT_MIN, ReaderSettings.FONT_WEIGHT_MAX),
            screenOnMinutes = this[SCREEN_ON_MINUTES]
                ?.takeIf { it in ReaderSettings.SCREEN_ON_OPTIONS } ?: defaults.screenOnMinutes,
            volumeKeyPaging = this[VOLUME_KEY_PAGING] ?: defaults.volumeKeyPaging,
        )
        return ReaderDisplayPreferences.read(this, settings)
            .let { ReaderAidPreferences.read(this, it) }
    }

    private companion object {
        val FONT_SCALE = floatPreferencesKey("font_scale")
        val LINE_HEIGHT = floatPreferencesKey("line_height")
        val PARAGRAPH_SPACING = floatPreferencesKey("paragraph_spacing")
        val TEXT_INDENT = floatPreferencesKey("text_indent")
        val SIDE_MARGIN = floatPreferencesKey("side_margin")
        val PAGE_TURN = stringPreferencesKey("page_turn")
        val THEME = stringPreferencesKey("theme")
        val FONT = stringPreferencesKey("font")
        val LATIN_FONT = stringPreferencesKey("latin_font")
        val FONT_WEIGHT = intPreferencesKey("font_weight")
        val SCREEN_ON_MINUTES = intPreferencesKey("screen_on_minutes")
        val VOLUME_KEY_PAGING = booleanPreferencesKey("volume_key_paging")

        // Article typography (ArticleTypography), kept apart from the book's.
        val ARTICLE_FONT_SCALE = floatPreferencesKey("article_font_scale")
        val ARTICLE_LINE_HEIGHT = floatPreferencesKey("article_line_height")
        val ARTICLE_PARAGRAPH_SPACING = floatPreferencesKey("article_paragraph_spacing")
        val ARTICLE_SIDE_MARGIN = floatPreferencesKey("article_side_margin")
        val ARTICLE_FONT = stringPreferencesKey("article_font")
        val ARTICLE_LATIN_FONT = stringPreferencesKey("article_latin_font")
        val ARTICLE_FONT_WEIGHT = intPreferencesKey("article_font_weight")
    }
}

private inline fun <reified E : Enum<E>> String?.toEnum(default: E): E =
    this?.let { name -> enumValues<E>().firstOrNull { it.name == name } } ?: default
