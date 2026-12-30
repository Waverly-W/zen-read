package com.zenread.feature.reader.lookup

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.ai.ChatClient
import com.zenread.data.ai.chat.ChatEvent
import com.zenread.data.ai.chat.ChatException
import com.zenread.data.ai.chat.FinishReason
import com.zenread.data.ai.lookup.GlossaryCache
import com.zenread.data.ai.lookup.GlossaryEntry
import com.zenread.data.ai.lookup.GlossaryRepository
import com.zenread.data.ai.lookup.LookupContext
import com.zenread.data.ai.lookup.LookupHeadings
import com.zenread.data.ai.lookup.LookupPrompts
import com.zenread.data.ai.lookup.Occurrence
import com.zenread.data.ai.lookup.SpoilerFreeRetriever
import com.zenread.data.ai.prompt.BookInfo
import com.zenread.data.ai.rag.BookIndexManager
import com.zenread.data.library.BookRepository
import com.zenread.feature.reader.R
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What to look up and where the reader is. Text at or after [boundaryCfi] is never used. */
data class LookupRequest(
    val term: String,
    /** Position the lookup may not look past: the selection, or the page start. */
    val boundaryCfi: String,
    /** The selection, for its paragraph; null when looking up from the glossary. */
    val selectionCfi: String?,
    val chapterTitle: String?,
    val token: Long = System.nanoTime(),
)

data class LookupState(
    val request: LookupRequest,
    val scanning: Boolean = true,
    val occurrences: List<Occurrence> = emptyList(),
    val occurrenceCount: Int = 0,
    val answer: String = "",
    val generating: Boolean = false,
    /** `KIND\nmessage`, as in the AI panel. */
    val error: String? = null,
    /** True when passages from the book's index were used. */
    val usedIndex: Boolean = false,
)

data class GlossaryState(
    val loading: Boolean = false,
    val entries: List<GlossaryEntry>? = null,
    /** Progress the shown list was built at. */
    val fraction: Float = 0f,
    val stale: Boolean = false,
    val error: String? = null,
)

@HiltViewModel(assistedFactory = LookupViewModel.Factory::class)
class LookupViewModel @AssistedInject constructor(
    @Assisted private val bookId: Long,
    @param:ApplicationContext private val context: Context,
    private val books: BookRepository,
    private val chat: ChatClient,
    private val retriever: SpoilerFreeRetriever,
    private val indexManager: BookIndexManager,
    private val glossaries: GlossaryRepository,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(bookId: Long): LookupViewModel
    }

    /** Set by the host while the reader page exists. */
    var page: LookupPage? = null

    val configured: StateFlow<Boolean> = chat.isConfigured.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    private val _lookup = MutableStateFlow<LookupState?>(null)
    val lookup: StateFlow<LookupState?> = _lookup.asStateFlow()

    private val _glossary = MutableStateFlow(GlossaryState())
    val glossary: StateFlow<GlossaryState> = _glossary.asStateFlow()

    private var lookupJob: Job? = null
    private var glossaryJob: Job? = null

    private val language: String get() = glossaryLanguage()

    /** Runs [request] once per token (a rotation does not repeat it). */
    fun lookUp(request: LookupRequest) {
        if (_lookup.value?.request?.token == request.token) return
        run(request)
    }

    fun retry() {
        _lookup.value?.request?.let(::run)
    }

    fun closeLookup() {
        lookupJob?.cancel()
        _lookup.value = null
    }

    private fun run(request: LookupRequest) {
        lookupJob?.cancel()
        _lookup.value = LookupState(request)
        lookupJob = viewModelScope.launch {
            val page = page
            val term = request.term.trim()
            val paragraph = request.selectionCfi?.let { page?.paragraph(it) }
            val found = if (term.length <= MAX_SCAN_TERM) page?.occurrences(term, request.boundaryCfi) else null
            _lookup.update {
                it?.copy(scanning = false, occurrences = found?.hits.orEmpty(), occurrenceCount = found?.count ?: 0)
            }
            if (!chat.isConfigured.first()) return@launch

            _lookup.update { it?.copy(generating = true, answer = "", error = null) }
            try {
                val passages = if (indexManager.observe(bookId).first().searchable) {
                    runCatching { retriever.search(bookId, term, request.boundaryCfi, PASSAGES) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                val book = books.getBook(bookId)
                val messages = LookupPrompts.lookupMessages(
                    book = BookInfo(book?.title.orEmpty(), book?.author.orEmpty()),
                    language = language,
                    headings = LookupHeadings(
                        meaning = context.getString(R.string.lookup_section_meaning),
                        inBook = context.getString(R.string.lookup_section_in_book),
                    ),
                    context = LookupContext(
                        term = term,
                        chapterTitle = request.chapterTitle,
                        paragraphBefore = paragraph?.before.orEmpty(),
                        paragraphAfter = paragraph?.after.orEmpty(),
                        occurrences = found?.hits.orEmpty(),
                        occurrenceCount = found?.count ?: 0,
                        passages = passages,
                        recentText = page?.recentText().orEmpty(),
                    ),
                )
                _lookup.update { it?.copy(usedIndex = passages.isNotEmpty()) }
                val text = StringBuilder()
                chat.stream(messages).collect { event ->
                    when (event) {
                        is ChatEvent.Delta -> {
                            text.append(event.text)
                            _lookup.update { it?.copy(answer = text.toString()) }
                        }
                        is ChatEvent.Done -> if (event.finishReason == FinishReason.FILTERED && text.isEmpty()) {
                            _lookup.update { it?.copy(error = "FILTERED\n") }
                        }
                        is ChatEvent.Reasoning -> Unit
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ChatException) {
                _lookup.update { it?.copy(error = "${e.kind.name}\n${e.message.orEmpty()}") }
            } catch (e: Exception) {
                _lookup.update { it?.copy(error = "OTHER\n${e.message ?: e.javaClass.simpleName}") }
            } finally {
                _lookup.update { it?.copy(generating = false) }
            }
        }
    }

    /** Shows the saved list usable at [position] (never one built further on); builds one if none. */
    fun openGlossary(position: String, fraction: Float) {
        if (glossaryJob?.isActive == true) return
        glossaryJob = viewModelScope.launch {
            val choice = GlossaryCache.choose(glossaries.saved(bookId, language), position, fraction)
            if (choice != null) {
                _glossary.value = GlossaryState(entries = choice.glossary.entries, fraction = choice.glossary.fraction, stale = choice.stale)
            } else {
                _glossary.value = GlossaryState()
                if (chat.isConfigured.first()) generate(position, fraction)
            }
        }
    }

    fun refreshGlossary(position: String, fraction: Float) {
        if (glossaryJob?.isActive == true) return
        glossaryJob = viewModelScope.launch { generate(position, fraction) }
    }

    fun closeGlossary() {
        glossaryJob?.cancel()
        _glossary.update { it.copy(loading = false) }
    }

    private suspend fun generate(position: String, fraction: Float) {
        _glossary.update { it.copy(loading = true, error = null) }
        try {
            // Sampled in the page (TextSampler's rules), so only the sample leaves the WebView.
            val read = page?.sampledTextBefore(position, LookupPrompts.GLOSSARY_BUDGET)
                ?: throw IllegalStateException("The page is not ready")
            if (read.isBlank()) {
                _glossary.value = GlossaryState(entries = emptyList(), fraction = fraction)
                return
            }
            val book = books.getBook(bookId)
            val reply = chat.complete(LookupPrompts.glossaryMessages(BookInfo(book?.title.orEmpty(), book?.author.orEmpty()), language, read))
            val entries = LookupPrompts.parseGlossary(reply)
            if (entries.isEmpty()) throw IllegalStateException(context.getString(R.string.lookup_glossary_unreadable))
            glossaries.save(bookId, position, fraction, language, entries)
            _glossary.value = GlossaryState(entries = entries, fraction = fraction)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ChatException) {
            _glossary.update { it.copy(loading = false, error = "${e.kind.name}\n${e.message.orEmpty()}") }
        } catch (e: Exception) {
            _glossary.update { it.copy(loading = false, error = "OTHER\n${e.message ?: e.javaClass.simpleName}") }
        }
    }

    private companion object {
        /** Longer selections are sentences, not terms; scanning for them finds nothing useful. */
        const val MAX_SCAN_TERM = 60
        const val PASSAGES = 4
    }
}

/** The language glossaries are written in and saved under: the app's, by its English name. */
internal fun glossaryLanguage(): String = Locale.getDefault().getDisplayName(Locale.ENGLISH)
