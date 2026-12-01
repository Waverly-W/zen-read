package com.zenread.feature.highlightchat

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.ai.ChatClient
import com.zenread.data.ai.chat.ChatEvent
import com.zenread.data.ai.chat.ChatException
import com.zenread.data.ai.chat.ChatMessage
import com.zenread.data.ai.chat.ChatRole
import com.zenread.data.ai.chat.FinishReason
import com.zenread.data.ai.highlights.HighlightDoc
import com.zenread.data.ai.highlights.HighlightFilter
import com.zenread.data.ai.highlights.HighlightIndex
import com.zenread.data.ai.highlights.HighlightIndexState
import com.zenread.data.ai.highlights.HighlightPrompt
import com.zenread.data.ai.highlights.HighlightQuery
import com.zenread.data.ai.history.Citation
import com.zenread.data.ai.history.Conversation
import com.zenread.data.ai.history.ConversationRepository
import com.zenread.data.ai.history.MessageStatus
import com.zenread.data.ai.history.StoredMessage
import com.zenread.data.ai.history.toChatHistory
import com.zenread.data.ai.prompt.PromptAssembler
import com.zenread.data.ai.settings.AiSettingsRepository
import com.zenread.data.library.AnnotationRepository
import com.zenread.data.library.BookRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The answer being streamed, shown live before it is persisted. */
data class LiveAnswer(val messageId: Long, val text: String, val reasoning: String)

data class HighlightChatState(
    val configured: Boolean = true,
    val modelName: String? = null,
    val conversations: List<Conversation> = emptyList(),
    val conversationId: Long? = null,
    val messages: List<StoredMessage> = emptyList(),
    val live: LiveAnswer? = null,
    val generating: Boolean = false,
    val index: HighlightIndexState = HighlightIndexState(),
    /** Highlights the chat may use; null while loading. */
    val highlightCount: Int? = null,
    /** Private books now: their sources are hidden in old answers too. */
    val hiddenBookIds: Set<Long> = emptySet(),
)

/** "Chat with my highlights": questions answered from every non-private book's highlights. */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class HighlightChatViewModel @Inject constructor(
    books: BookRepository,
    annotations: AnnotationRepository,
    private val chat: ChatClient,
    private val conversations: ConversationRepository,
    private val index: HighlightIndex,
    private val settings: AiSettingsRepository,
) : ViewModel() {

    private val conversationId = MutableStateFlow<Long?>(null)
    private val live = MutableStateFlow<LiveAnswer?>(null)
    private var job: Job? = null

    /**
     * Narrows the highlights questions draw from (books, colors; tags once they exist).
     * No screen sets it yet; see docs/highlight-chat.md.
     */
    val filter = MutableStateFlow(HighlightFilter.NONE)

    private val corpus: StateFlow<List<HighlightDoc>?> = combine(books.observeBooks(), annotations.observeAll()) { bookList, all ->
        HighlightCorpus.docs(bookList, all)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val hiddenBooks = books.observeBooks().map { list -> list.filter { it.hidden }.map { it.id }.toSet() }

    private val messages = conversationId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else conversations.observeMessages(id)
    }

    private val chrome = combine(
        settings.settings,
        conversations.observeConversations(HighlightPrompt.CONVERSATION_BOOK_ID),
        index.state,
        corpus.map { it?.size },
        hiddenBooks,
    ) { s, list, indexState, count, hidden -> Chrome(s.resolvedChatModel?.model, list, indexState, count, hidden) }

    val state: StateFlow<HighlightChatState> = combine(chrome, conversationId, messages, live) { c, id, msgs, liveAnswer ->
        HighlightChatState(
            configured = c.model != null,
            modelName = c.model,
            conversations = c.conversations,
            conversationId = id,
            messages = msgs,
            live = liveAnswer,
            generating = liveAnswer != null,
            index = c.index,
            highlightCount = c.count,
            hiddenBookIds = c.hidden,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HighlightChatState())

    init {
        viewModelScope.launch {
            conversations.markInterrupted()
            if (conversationId.value == null) {
                conversationId.value = conversations.latestConversationId(HighlightPrompt.CONVERSATION_BOOK_ID)
            }
        }
        // Keep the index current while the page is open; only changed highlights are rewritten.
        viewModelScope.launch {
            corpus.filterNotNull().debounce(SYNC_DEBOUNCE_MS).collect { docs ->
                try {
                    index.sync(docs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Highlight index sync failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    fun newConversation() {
        if (live.value != null) return
        conversationId.value = null
    }

    fun openConversation(id: Long) {
        if (live.value != null) return
        conversationId.value = id
    }

    fun deleteConversation(id: Long) {
        viewModelScope.launch {
            if (conversationId.value == id) {
                stop()
                conversationId.value = null
            }
            conversations.deleteConversation(id)
        }
    }

    fun ask(text: String) {
        val question = text.trim()
        if (question.isEmpty() || live.value != null) return
        // Claim the slot synchronously so a double tap cannot start two answers.
        live.value = PENDING
        viewModelScope.launch {
            try {
                val id = conversationId.value
                    ?: conversations.createConversation(HighlightPrompt.CONVERSATION_BOOK_ID, question).also { conversationId.value = it }
                val userId = conversations.addUserMessage(id, question, quote = null, skillId = null)
                launchAnswer(id, userId, question)
            } catch (e: Exception) {
                if (live.value === PENDING) live.value = null
                if (e is CancellationException) throw e
            }
        }
    }

    fun stop() {
        job?.cancel()
    }

    /** Replaces the last answer with a new one for the same question. */
    fun regenerate() {
        if (live.value != null) return
        val id = conversationId.value ?: return
        live.value = PENDING
        viewModelScope.launch {
            val all = conversations.messages(id)
            val lastUser = all.lastOrNull { it.role == ChatRole.USER } ?: run {
                live.value = null
                return@launch
            }
            all.filter { it.id > lastUser.id }.forEach { conversations.deleteMessage(it.id) }
            launchAnswer(id, lastUser.id, lastUser.content)
        }
    }

    fun retryEmbedding() = index.scheduleEmbedding(retry = true)

    fun cancelEmbedding() = index.cancelEmbedding()

    private fun launchAnswer(conversationId: Long, userMessageId: Long, question: String) {
        job = viewModelScope.launch {
            val earlier: List<StoredMessage>
            val assistantId: Long
            try {
                earlier = conversations.messages(conversationId).filter { it.id < userMessageId }
                assistantId = conversations.startAssistantMessage(conversationId, emptyList())
            } catch (e: Exception) {
                live.value = null
                if (e is CancellationException) throw e
                return@launch
            }
            live.value = LiveAnswer(assistantId, "", "")
            val text = StringBuilder()
            val reasoning = StringBuilder()
            var citations: List<Citation> = emptyList()
            var status = MessageStatus.DONE
            var error: String? = null
            try {
                val messages = buildRequest(earlier, question).also { citations = it.second }.first
                var lastFlush = System.currentTimeMillis()
                chat.stream(messages).collect { event ->
                    when (event) {
                        is ChatEvent.Delta -> text.append(event.text)
                        is ChatEvent.Reasoning -> reasoning.append(event.text)
                        is ChatEvent.Done -> if (event.finishReason == FinishReason.FILTERED && text.isEmpty()) {
                            status = MessageStatus.ERROR
                            error = "FILTERED\n"
                        }
                    }
                    live.value = LiveAnswer(assistantId, text.toString(), reasoning.toString())
                    val now = System.currentTimeMillis()
                    if (now - lastFlush > FLUSH_INTERVAL_MS) {
                        lastFlush = now
                        conversations.updateAssistantMessage(assistantId, text.toString(), reasoning.toString(), citations, MessageStatus.STREAMING)
                    }
                }
            } catch (e: CancellationException) {
                status = MessageStatus.STOPPED
                throw e
            } catch (e: ChatException) {
                status = MessageStatus.ERROR
                error = "${e.kind.name}\n${e.message.orEmpty()}"
            } catch (e: Exception) {
                status = MessageStatus.ERROR
                error = "OTHER\n${e.message ?: e.javaClass.simpleName}"
            } finally {
                withContext(NonCancellable) {
                    // Keep only the entries the answer cites; numbers stay as the model used them.
                    val cited = PromptAssembler.citedNumbers(text.toString()).toSet()
                    val kept = citations.filter { it.number in cited }
                    conversations.updateAssistantMessage(assistantId, text.toString(), reasoning.toString(), kept, status, error)
                    live.value = null
                }
            }
        }
    }

    /** Messages to send and the numbered entries they contain. Only these entries leave the device. */
    private suspend fun buildRequest(earlier: List<StoredMessage>, question: String): Pair<List<ChatMessage>, List<Citation>> {
        index.sync(corpus.filterNotNull().first())
        val previousQuestions = earlier.filter { it.role == ChatRole.USER }.map { it.content }
        val retrieval = index.search(HighlightQuery.retrievalQuery(question, previousQuestions), filter.value)
        val fitted = retrieval.copy(hits = HighlightPrompt.fitToBudget(retrieval.hits))
        val messages = HighlightPrompt.messages(
            language = Locale.getDefault().getDisplayName(Locale.ENGLISH),
            history = earlier.toChatHistory(),
            question = question,
            retrieval = fitted,
        )
        return messages to HighlightPrompt.citations(fitted.hits)
    }

    private data class Chrome(
        val model: String?,
        val conversations: List<Conversation>,
        val index: HighlightIndexState,
        val count: Int?,
        val hidden: Set<Long>,
    )

    private companion object {
        const val TAG = "ZenHighlightChat"
        const val FLUSH_INTERVAL_MS = 1_500L
        const val SYNC_DEBOUNCE_MS = 500L

        /** Placeholder while the request is prepared; matches no message. */
        val PENDING = LiveAnswer(messageId = -1, text = "", reasoning = "")
    }
}
