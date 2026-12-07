package com.zenread.feature.settings.ai

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.ai.ProviderAdmin
import com.zenread.data.ai.chat.ChatException
import com.zenread.data.ai.chat.ModelRef
import com.zenread.data.ai.comments.BookCommentProgress
import com.zenread.data.ai.comments.CommentOptions
import com.zenread.data.ai.comments.CommentTarget
import com.zenread.data.ai.comments.CommentsRepository
import com.zenread.data.ai.provider.ModelParams
import com.zenread.data.ai.provider.ProviderConfig
import com.zenread.data.ai.provider.ProviderPreset
import com.zenread.data.ai.rag.BookIndexManager
import com.zenread.data.ai.rag.IndexedBook
import com.zenread.data.ai.settings.AiSettings
import com.zenread.data.ai.settings.AiSettingsRepository
import com.zenread.data.ai.settings.IndexOptions
import com.zenread.data.ai.settings.ModelRole
import com.zenread.data.library.BookRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Result line under the provider form. */
sealed interface EditorMessage {
    /** Which model kinds answered. */
    data class TestOk(val chat: Boolean, val embedding: Boolean) : EditorMessage
    data class ModelsFetched(val chat: Int, val embedding: Int) : EditorMessage
    data class Failed(val kind: ChatException.Kind?, val detail: String) : EditorMessage
    data object NeedsModel : EditorMessage
}

data class ProviderEditorState(
    val draft: ProviderConfig,
    val isNew: Boolean,
    /** New key(s) typed by the user; blank keeps the saved key. Never pre-filled. */
    val keyInput: String = "",
    val hasSavedKey: Boolean = false,
    val clearKey: Boolean = false,
    val busy: Boolean = false,
    val message: EditorMessage? = null,
)

/** One row of the 书友圈 progress page. */
data class CommentProgressItem(val title: String, val author: String, val progress: BookCommentProgress, val target: CommentTarget)

@HiltViewModel
class AiSettingsViewModel @Inject constructor(
    private val repository: AiSettingsRepository,
    private val admin: ProviderAdmin,
    private val indexManager: BookIndexManager,
    private val comments: CommentsRepository,
    books: BookRepository,
) : ViewModel() {

    val settings: StateFlow<AiSettings?> = repository.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val indexedBooks: StateFlow<List<IndexedBook>> =
        indexManager.observeIndexedBooks().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val commentUsage: StateFlow<CommentUsage> = comments.observeToday().map { today ->
        CommentUsage(
            commentsToday = today?.comments ?: 0,
            tokensToday = (today?.inputTokens ?: 0) + (today?.outputTokens ?: 0),
            tokensPerComment = comments.tokensPerComment(),
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CommentUsage(0, 0, null))

    /** Books with 书友圈 on and how far their generation got; books no longer in the library are left out. */
    val commentProgress: StateFlow<List<CommentProgressItem>> =
        combine(comments.observeProgress(), books.observeBooks()) { progress, library ->
            // By file hash: a switch that came by sync has no local book id yet.
            val byHash = library.associateBy { it.fileHash }
            progress.mapNotNull { p ->
                byHash[p.fileHash]?.let { CommentProgressItem(it.title, it.author, p, CommentTarget(it.id, it.fileHash, it.filePath, it.format, it.title, it.author)) }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _regenerateRefused = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** A regeneration was refused: comments or the model are off. */
    val regenerateRefused: SharedFlow<Unit> = _regenerateRefused.asSharedFlow()

    /** Writes one chapter's comments again (docs/ai-comments.md §9.3). */
    fun regenerateChapter(item: CommentProgressItem, section: Int) {
        viewModelScope.launch {
            if (!comments.regenerate(item.target, section)) _regenerateRefused.tryEmit(Unit)
        }
    }

    fun updateCommentOptions(transform: (CommentOptions) -> CommentOptions) {
        viewModelScope.launch { repository.update { it.copy(comments = transform(it.comments).sanitized()) } }
    }

    private val _editor = MutableStateFlow<ProviderEditorState?>(null)
    val editor: StateFlow<ProviderEditorState?> = _editor.asStateFlow()

    fun startAdd(preset: ProviderPreset) {
        _editor.value = ProviderEditorState(
            draft = ProviderConfig(
                id = UUID.randomUUID().toString(),
                name = preset.displayName,
                kind = preset.kind,
                baseUrl = preset.baseUrl,
                embeddingModels = listOfNotNull(preset.suggestedEmbeddingModel),
            ),
            isNew = true,
        )
    }

    fun startEdit(id: String) {
        val provider = settings.value?.provider(id) ?: return
        viewModelScope.launch {
            _editor.value = ProviderEditorState(
                draft = provider,
                isNew = false,
                hasSavedKey = !repository.apiKeyField(id).isNullOrBlank(),
            )
        }
    }

    fun closeEditor() {
        _editor.value = null
    }

    fun updateDraft(transform: (ProviderConfig) -> ProviderConfig) =
        _editor.update { it?.copy(draft = transform(it.draft), message = null) }

    fun setKeyInput(value: String) = _editor.update {
        if (it == null || it.keyInput == value) it else it.copy(keyInput = value, clearKey = it.clearKey && value.isBlank(), message = null)
    }

    fun clearSavedKey() = _editor.update { it?.copy(keyInput = "", clearKey = true, message = null) }

    fun addModel(name: String, embedding: Boolean) {
        val model = name.trim().takeIf { it.isNotEmpty() } ?: return
        updateDraft { draft ->
            if (embedding) {
                draft.copy(embeddingModels = (draft.embeddingModels + model).distinct())
            } else {
                draft.copy(models = (draft.models + model).distinct())
            }
        }
    }

    fun removeModel(name: String, embedding: Boolean) = updateDraft { draft ->
        if (embedding) {
            draft.copy(embeddingModels = draft.embeddingModels - name)
        } else {
            draft.copy(models = draft.models - name, modelParams = draft.modelParams - name)
        }
    }

    fun setModelParams(model: String, params: ModelParams) = updateDraft { draft ->
        val cleaned = params.takeIf { it.temperature != null || it.maxTokens != null }
        draft.copy(modelParams = if (cleaned == null) draft.modelParams - model else draft.modelParams + (model to cleaned))
    }

    fun fetchModels() = runEditorTask { state ->
        val models = admin.listModels(state.draft, keyFor(state))
        updateDraft { draft ->
            draft.copy(
                models = (draft.models + models.chat).distinct(),
                embeddingModels = (draft.embeddingModels + models.embedding).distinct(),
            )
        }
        EditorMessage.ModelsFetched(models.chat.size, models.embedding.size)
    }

    /** Tests the models this provider serves: chat, embedding, or both (an embedding-only provider is fine). */
    fun testConnection() = runEditorTask { state ->
        val draft = state.draft
        val current = settings.value
        // Prefer the models picked as defaults so the test covers what is actually used.
        val chat = current?.chatModel?.takeIf { it.providerId == draft.id }?.model
            ?: draft.models.firstOrNull()
        val embedding = if (draft.kind.supportsEmbeddings) {
            current?.embeddingModel?.takeIf { it.providerId == draft.id }?.model ?: draft.embeddingModels.firstOrNull()
        } else {
            null
        }
        if (chat == null && embedding == null) return@runEditorTask EditorMessage.NeedsModel
        val key = keyFor(state)
        chat?.let { admin.test(draft, key, it) }
        embedding?.let { admin.testEmbedding(draft, key, it) }
        EditorMessage.TestOk(chat = chat != null, embedding = embedding != null)
    }

    fun saveEditor() {
        val state = _editor.value ?: return
        val draft = state.draft.copy(name = state.draft.name.trim().ifEmpty { "AI" }, baseUrl = state.draft.baseUrl.trim())
        viewModelScope.launch {
            val key = when {
                state.keyInput.isNotBlank() -> state.keyInput
                state.clearKey -> ""
                else -> null
            }
            repository.saveProvider(draft, key)
            _editor.value = null
        }
    }

    fun deleteProvider(id: String) {
        viewModelScope.launch {
            repository.deleteProvider(id)
            _editor.value = null
        }
    }

    /** Sets the default model for [role]; the embedding model may come from a different provider than chat. */
    fun setModel(role: ModelRole, ref: ModelRef?) = viewModelScope.launch { repository.update { it.withModel(role, ref) } }

    fun updateIndexOptions(transform: (IndexOptions) -> IndexOptions) =
        viewModelScope.launch { repository.update { it.copy(index = transform(it.index).sanitized()) } }

    fun deleteIndex(bookId: Long) = viewModelScope.launch { indexManager.delete(bookId) }

    private suspend fun keyFor(state: ProviderEditorState): String? = when {
        state.keyInput.isNotBlank() -> state.keyInput
        state.clearKey || state.isNew -> null
        else -> repository.apiKeyField(state.draft.id)
    }

    private fun runEditorTask(task: suspend (ProviderEditorState) -> EditorMessage) {
        val state = _editor.value ?: return
        if (state.busy) return
        _editor.update { it?.copy(busy = true, message = null) }
        viewModelScope.launch {
            val message = try {
                task(state)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ChatException) {
                EditorMessage.Failed(e.kind, e.message.orEmpty())
            } catch (e: Exception) {
                EditorMessage.Failed(null, e.message ?: e.javaClass.simpleName)
            }
            _editor.update { it?.copy(busy = false, message = message) }
        }
    }
}
