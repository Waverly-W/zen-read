package com.zenread.feature.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.zenread.core.model.Book
import com.zenread.data.library.chapters.BookRechapter
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** Tells the contents drawer whether to offer 重新分章 (docs/txt-chapters.md). */
@HiltViewModel
internal class RechapterEntryViewModel @Inject constructor(private val rechapter: BookRechapter) : ViewModel() {
    suspend fun canRedo(book: Book) = rechapter.canRedo(book)
}

/** Whether [book] was made from a TXT; false until that is known. */
@Composable
internal fun rememberCanRechapter(book: Book?, viewModel: RechapterEntryViewModel = hiltViewModel()): Boolean {
    val can by produceState(false, book?.filePath) { value = book != null && viewModel.canRedo(book) }
    return can
}
