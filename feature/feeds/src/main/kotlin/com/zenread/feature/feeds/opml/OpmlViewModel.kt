package com.zenread.feature.feeds.opml

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.feeds.opml.OpmlParseException
import com.zenread.data.feeds.repo.OpmlImportFailure
import com.zenread.feature.feeds.data.FeedsGateway
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface OpmlState {
    data object Idle : OpmlState

    data object Working : OpmlState

    /** Import summary (docs/feeds.md §9): what was added, what was there already, what was skipped. */
    data class Imported(val added: Int, val alreadySubscribed: Int, val failed: List<OpmlImportFailure>) : OpmlState

    data object Exported : OpmlState

    data class Failed(val kind: Kind) : OpmlState {
        enum class Kind { NOT_OPML, READ, WRITE }
    }
}

/** OPML import (SAF `OpenDocument`) and export (`CreateDocument`). */
@HiltViewModel
class OpmlViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gateway: FeedsGateway,
) : ViewModel() {
    private val _state = MutableStateFlow<OpmlState>(OpmlState.Idle)
    val state: StateFlow<OpmlState> = _state.asStateFlow()

    fun import(uri: Uri) {
        _state.value = OpmlState.Working
        viewModelScope.launch {
            _state.value = try {
                val bytes = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            if (out.size() > MAX_BYTES) throw IOException("OPML file too large")
                        }
                        out.toByteArray()
                    } ?: throw IOException("Cannot open $uri")
                }
                val result = gateway.importOpml(bytes)
                // New feeds have no items yet: fetch them now, in the background.
                gateway.refreshInBackground(result.added)
                OpmlState.Imported(result.added.size, result.alreadySubscribed, result.failed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: OpmlParseException) {
                OpmlState.Failed(OpmlState.Failed.Kind.NOT_OPML)
            } catch (e: Exception) {
                OpmlState.Failed(OpmlState.Failed.Kind.READ)
            }
        }
    }

    fun export(uri: Uri) {
        _state.value = OpmlState.Working
        viewModelScope.launch {
            _state.value = try {
                val text = gateway.exportOpml()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                        ?: throw IOException("Cannot open $uri")
                }
                OpmlState.Exported
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                OpmlState.Failed(OpmlState.Failed.Kind.WRITE)
            }
        }
    }

    fun dismiss() {
        _state.value = OpmlState.Idle
    }

    private companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
    }
}
