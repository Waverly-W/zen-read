package com.zenread.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfBookRepositoryTest {
    private val repository = PdfBookRepository(object : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences) =
            transform(data.value).also { data.value = it }
    })

    @Test
    fun marginsAreRememberedPerBook() = runBlocking {
        repository.setTrimMargins("a", true)
        assertTrue(repository.trimMargins("a").first())
        assertFalse(repository.trimMargins("b").first())
        repository.setTrimMargins("a", false)
        assertFalse(repository.trimMargins("a").first())
    }

    @Test
    fun textVersionsAreFoundFromBothSides() = runBlocking {
        repository.setTrimMargins("pdf", true)
        repository.setTextVersion("pdf", "old")
        repository.setTextVersion("pdf", "text")
        assertEquals("text", repository.textVersion("pdf").first())
        assertEquals("pdf", repository.pdfOf("text").first())
        assertNull(repository.pdfOf("old").first())
        assertNull(repository.textVersion("other").first())
    }
}
