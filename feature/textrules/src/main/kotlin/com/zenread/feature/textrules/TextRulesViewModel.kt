package com.zenread.feature.textrules

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.datastore.TextRulesRepository
import com.zenread.core.model.TextRule
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class TextRulesViewModel @Inject constructor(private val repository: TextRulesRepository) : ViewModel() {
    /** Every rule, in order; null until read from disk. */
    val rules: StateFlow<List<TextRule>?> =
        repository.rules.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun save(rule: TextRule) {
        viewModelScope.launch { repository.save(rule) }
    }

    fun delete(rule: TextRule) {
        viewModelScope.launch { repository.delete(rule.id) }
    }

    /** Undoes [delete]; [beforeId] is the rule that followed it. */
    fun restore(rule: TextRule, beforeId: String?) {
        viewModelScope.launch { repository.restore(rule, beforeId) }
    }

    fun move(rule: TextRule, to: TextRule) {
        viewModelScope.launch { repository.move(rule.id, to.id) }
    }
}
