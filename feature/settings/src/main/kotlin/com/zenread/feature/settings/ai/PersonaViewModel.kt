package com.zenread.feature.settings.ai

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.data.ai.comments.Archetype
import com.zenread.data.ai.comments.HotType
import com.zenread.data.ai.comments.Persona
import com.zenread.data.ai.comments.PersonaInfo
import com.zenread.data.ai.comments.PersonaPool
import com.zenread.data.ai.comments.PersonaRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The persona form: text fields as typed, everything else as values. */
data class PersonaDraft(
    val original: PersonaInfo,
    val isNew: Boolean,
    val language: String,
    val nick: String,
    val tone: String,
    val archetype: Archetype,
    val level: Int,
    val minLength: Int,
    val maxLength: Int,
    /** One per line. */
    val catchphrases: String,
    /** One per line. */
    val examples: String,
    val likes: Set<HotType>,
    val activity: Double,
    val emoji: Double,
    val typo: Double,
    val enabled: Boolean,
    val pinned: Boolean,
    /** Set by a save attempt with missing fields, so errors show only after one. */
    val showErrors: Boolean = false,
) {
    val nickError: Boolean get() = nick.trim().let { it.isEmpty() || it.length > PersonaPool.MAX_NICK }
    val toneError: Boolean get() = tone.isBlank()
    val valid: Boolean get() = !nickError && !toneError

    /** Differs from what is saved (or, for a new one, something was filled in). */
    val dirty: Boolean get() = toInfo() != of(original, isNew).toInfo()

    fun toInfo(): PersonaInfo = original.copy(
        persona = original.persona.copy(
            nick = nick.trim(),
            tone = tone.trim(),
            archetype = archetype,
            level = level,
            minLength = minLength,
            maxLength = maxLength,
            catchphrases = lines(catchphrases),
            examples = lines(examples),
            likes = likes,
            activity = activity,
            emoji = emoji,
            typo = typo,
        ),
        language = language,
        enabled = enabled,
        pinned = pinned,
    )

    companion object {
        fun of(info: PersonaInfo, isNew: Boolean): PersonaDraft {
            val p = info.persona
            return PersonaDraft(
                original = info,
                isNew = isNew,
                language = info.language,
                nick = p.nick,
                tone = p.tone,
                archetype = p.archetype,
                level = p.level,
                minLength = p.minLength,
                maxLength = p.maxLength,
                catchphrases = p.catchphrases.joinToString("\n"),
                examples = p.examples.joinToString("\n"),
                likes = p.likes,
                activity = p.activity,
                emoji = p.emoji,
                typo = p.typo,
                enabled = info.enabled,
                pinned = info.pinned,
            )
        }

        private fun lines(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
}

/** Settings › AI › 书友圈 › 马甲 (docs/ai-comments.md §6.5). */
@HiltViewModel
class PersonaViewModel @Inject constructor(private val repository: PersonaRepository) : ViewModel() {
    val personas: StateFlow<List<PersonaInfo>?> = repository.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _draft = MutableStateFlow<PersonaDraft?>(null)
    val draft: StateFlow<PersonaDraft?> = _draft.asStateFlow()

    fun edit(info: PersonaInfo) {
        _draft.value = PersonaDraft.of(info, isNew = false)
    }

    fun add(language: String) = viewModelScope.launch {
        _draft.value = PersonaDraft.of(repository.draft(language), isNew = true)
    }

    fun update(transform: (PersonaDraft) -> PersonaDraft) = _draft.update { it?.let(transform) }

    fun close() {
        _draft.value = null
    }

    fun save() {
        val draft = _draft.value ?: return
        if (!draft.valid) {
            _draft.value = draft.copy(showErrors = true)
            return
        }
        viewModelScope.launch {
            repository.save(draft.toInfo())
            _draft.value = null
        }
    }

    /** Deletes the reader's own persona, or restores a built-in one, and closes the form. */
    fun remove() {
        val draft = _draft.value ?: return
        viewModelScope.launch {
            repository.remove(draft.original.persona.id)
            _draft.value = null
        }
    }

    fun setEnabled(id: Int, enabled: Boolean) = viewModelScope.launch { repository.setEnabled(id, enabled) }

    /** The shipped version, to show what restoring gives back; null for the reader's own. */
    fun default(id: Int): Persona? = repository.default(id)
}
