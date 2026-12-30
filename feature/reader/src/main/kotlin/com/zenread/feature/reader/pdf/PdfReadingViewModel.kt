package com.zenread.feature.reader.pdf

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.datastore.PdfBookRepository
import com.zenread.reader.engine.ReaderController
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 「裁掉白边」 of the open PDF (docs/pdf-reflow.md §1). */
@HiltViewModel
class PdfReadingViewModel @Inject constructor(private val pdfBooks: PdfBookRepository) : ViewModel() {
    private var applying: Job? = null

    fun trimMargins(hash: String): Flow<Boolean> = pdfBooks.trimMargins(hash)

    /** The choice as the page needs it when it opens the book. */
    suspend fun trimMarginsNow(hash: String?): Boolean = hash != null && pdfBooks.trimMargins(hash).first()

    /** Remembers the choice and changes the open page. */
    fun setTrimMargins(hash: String, trim: Boolean, controller: ReaderController?) {
        applying?.cancel()
        applying = viewModelScope.launch {
            pdfBooks.setTrimMargins(hash, trim)
            // Refused while a page is loading; if it never works, the next opening has it.
            repeat(APPLY_ATTEMPTS) {
                val done = try {
                    controller == null || controller.setPdfTrimMargins(trim)
                } catch (_: ReaderController.ScriptException) {
                    false
                }
                if (done) return@launch
                delay(APPLY_RETRY_MS)
            }
        }
    }

    private companion object {
        const val APPLY_ATTEMPTS = 5
        const val APPLY_RETRY_MS = 400L
    }
}
