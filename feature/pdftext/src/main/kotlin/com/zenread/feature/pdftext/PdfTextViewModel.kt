package com.zenread.feature.pdftext

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.model.Book
import com.zenread.data.library.pdftext.PdfTextBooks
import com.zenread.data.library.pdftext.PdfTextException
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

internal sealed interface PdfTextState {
    /** Says what will happen before a conversion. */
    data class Confirm(val pdf: Book, val cfi: String?) : PdfTextState

    /** [progress] from 0 to 1. */
    data class Running(val progress: Float) : PdfTextState
    data class Failed(val reason: PdfTextException.Reason) : PdfTextState
}

/** A book to open, at [cfi] when the matching place is known. */
internal data class PdfTextTarget(val bookId: Long, val cfi: String?)

/** Making the text version of a PDF, and going from one of the two books to the other. */
@HiltViewModel
class PdfTextViewModel @Inject constructor(private val texts: PdfTextBooks) : ViewModel() {
    private val _state = MutableStateFlow<PdfTextState?>(null)
    internal val state = _state.asStateFlow()

    private val _open = Channel<PdfTextTarget>(Channel.BUFFERED)
    internal val open = _open.receiveAsFlow()

    private var job: Job? = null

    /** The text version of a PDF, or the PDF of a text version; null while there is none. */
    fun other(book: Book): Flow<Book?> = texts.observeOther(book)

    fun recognize(book: Book) {
        viewModelScope.launch { texts.recognize(book) }
    }

    internal fun ask(pdf: Book, cfi: String?) {
        _state.value = PdfTextState.Confirm(pdf, cfi)
    }

    /** Opens [other] at the place that [cfi] of [book] is about. */
    fun openOther(book: Book, other: Book, cfi: String?) {
        if (job?.isActive == true) return
        job = viewModelScope.launch { _open.send(PdfTextTarget(other.id, texts.placeIn(other, book, cfi))) }
    }

    fun convert(pdf: Book, cfi: String?) {
        if (job?.isActive == true) return
        _state.value = PdfTextState.Running(0f)
        job = viewModelScope.launch {
            try {
                val text = texts.convert(pdf) { _state.value = PdfTextState.Running(it) }
                _state.value = null
                _open.send(PdfTextTarget(text.id, texts.placeIn(text, pdf, cfi)))
            } catch (e: CancellationException) {
                _state.value = null
                throw e
            } catch (e: PdfTextException) {
                _state.value = PdfTextState.Failed(e.reason)
            }
        }
    }

    /** Closes the dialog; stops a conversion that is running. */
    fun dismiss() {
        job?.cancel()
        _state.value = null
    }
}
