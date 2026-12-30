package com.zenread.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.pdfBookDataStore: DataStore<Preferences> by preferencesDataStore(name = "pdf_books")

/**
 * What the reader remembers about single PDFs (docs/pdf-reflow.md), by the SHA-256 of the file, so
 * it survives deleting and importing the book again. On this device only; not synced.
 */
@Singleton
class PdfBookRepository internal constructor(private val store: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.pdfBookDataStore)

    /** Whether the pages of the PDF [hash] are shown without their white margins. */
    fun trimMargins(hash: String): Flow<Boolean> =
        store.data.map { hash in it[TRIMMED].orEmpty() }.distinctUntilChanged()

    suspend fun setTrimMargins(hash: String, trim: Boolean) {
        store.edit { prefs ->
            val trimmed = prefs[TRIMMED].orEmpty()
            prefs[TRIMMED] = if (trim) trimmed + hash else trimmed - hash
        }
    }

    /** The hash of the text version made from the PDF [pdfHash]; it may have been deleted since. */
    fun textVersion(pdfHash: String): Flow<String?> = store.data.map { it[textKey(pdfHash)] }.distinctUntilChanged()

    /** The hash of the PDF that the EPUB [textHash] was made from. */
    fun pdfOf(textHash: String): Flow<String?> = store.data.map { prefs ->
        prefs.asMap().entries.firstOrNull { (key, value) -> key.name.startsWith(TEXT) && value == textHash }
            ?.key?.name?.removePrefix(TEXT)
    }.distinctUntilChanged()

    /** Every PDF hash with the hash of its text version. */
    suspend fun textVersions(): Map<String, String> = store.data.first().asMap().entries
        .filter { it.key.name.startsWith(TEXT) }
        .associate { it.key.name.removePrefix(TEXT) to it.value as String }

    suspend fun setTextVersion(pdfHash: String, textHash: String) {
        store.edit { it[textKey(pdfHash)] = textHash }
    }

    private fun textKey(pdfHash: String) = stringPreferencesKey(TEXT + pdfHash)

    private companion object {
        const val TEXT = "text:"
        val TRIMMED = stringSetPreferencesKey("trim_margins")
    }
}
