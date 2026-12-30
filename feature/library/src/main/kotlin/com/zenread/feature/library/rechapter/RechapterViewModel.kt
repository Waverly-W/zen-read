package com.zenread.feature.library.rechapter

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.zenread.core.datastore.ChapterRulesRepository
import com.zenread.core.model.ChapterRule
import com.zenread.data.library.chapters.BookRechapter
import com.zenread.data.library.chapters.RechapterResult
import com.zenread.data.library.txt.ChapterPlan
import com.zenread.data.library.txt.CustomScanResult
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What a rule makes of the book. */
sealed interface RuleOutcome {
    data object Scanning : RuleOutcome
    data class Found(val plan: ChapterPlan) : RuleOutcome
    data object Nothing : RuleOutcome
    data object TooSlow : RuleOutcome
    data object Invalid : RuleOutcome
    data object Failed : RuleOutcome
}

data class RuleOption(val rule: ChapterRule, val outcome: RuleOutcome)

data class RechapterUiState(
    val loading: Boolean = true,
    /** The book's text could not be read. */
    val failed: Boolean = false,
    val options: List<RuleOption> = emptyList(),
    /** [key] of the chosen rule. */
    val selected: String? = null,
    val applying: Boolean = false,
) {
    val chosen: RuleOption? get() = options.firstOrNull { it.rule.key == selected }
    val plan: ChapterPlan? get() = (chosen?.outcome as? RuleOutcome.Found)?.plan
    val customCount: Int get() = options.count { it.rule is ChapterRule.Custom }
}

/** Identifies a rule on this screen, also after it was edited. */
internal val ChapterRule.key: String get() = if (this is ChapterRule.Custom) "custom:$id" else toString()

@HiltViewModel(assistedFactory = RechapterViewModel.Factory::class)
class RechapterViewModel @AssistedInject constructor(
    @Assisted private val bookId: Long,
    private val rechapter: BookRechapter,
    private val rules: ChapterRulesRepository,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(bookId: Long): RechapterViewModel
    }

    private val _state = MutableStateFlow(RechapterUiState())
    val state: StateFlow<RechapterUiState> = _state.asStateFlow()

    private val scanning = Mutex()

    private val _results = Channel<RechapterResult>(Channel.BUFFERED)
    val results = _results.receiveAsFlow()

    init {
        viewModelScope.launch {
            val presets = rechapter.presets(bookId)
            if (presets == null) {
                _state.update { it.copy(loading = false, failed = true) }
                return@launch
            }
            val options = ChapterRule.PRESETS.map { rule ->
                RuleOption(rule, presets[rule]?.let(RuleOutcome::Found) ?: RuleOutcome.Nothing)
            }
            // What the book has now; 自动 comes first and wins when several rules agree.
            val current = options.firstOrNull { (it.outcome as? RuleOutcome.Found)?.plan?.isCurrent == true }
            _state.update { it.copy(loading = false, options = options, selected = (current ?: options.first()).rule.key) }
            rules.rules.collect(::showCustom)
        }
    }

    private fun showCustom(custom: List<ChapterRule.Custom>) {
        val known = _state.value.options.associateBy { it.rule }
        val options = custom.map { rule ->
            // A new name does not change what the rule finds.
            known[rule] ?: known.values.firstOrNull { (it.rule as? ChapterRule.Custom)?.pattern == rule.pattern }?.copy(rule = rule)
                ?: RuleOption(rule, RuleOutcome.Scanning)
        }
        _state.update { state ->
            val all = state.options.filter { it.rule !is ChapterRule.Custom } + options
            val selected = state.selected?.takeIf { key -> all.any { it.rule.key == key } } ?: all.first().rule.key
            state.copy(options = all, selected = selected)
        }
        options.filter { it.outcome == RuleOutcome.Scanning && known[it.rule] == null }.forEach { option -> scan(option.rule as ChapterRule.Custom) }
    }

    private fun scan(rule: ChapterRule.Custom) = viewModelScope.launch {
        // One at a time: only a few threads may be left behind by slow rules.
        val outcome = when (val result = scanning.withLock { rechapter.custom(bookId, rule) }) {
            is CustomScanResult.Found -> RuleOutcome.Found(result.plan)
            CustomScanResult.Nothing -> RuleOutcome.Nothing
            CustomScanResult.TooSlow -> RuleOutcome.TooSlow
            CustomScanResult.Invalid -> RuleOutcome.Invalid
            CustomScanResult.Failed -> RuleOutcome.Failed
        }
        _state.update { state ->
            state.copy(
                options = state.options.map { option ->
                    val same = (option.rule as? ChapterRule.Custom)?.let { it.id == rule.id && it.pattern == rule.pattern } == true
                    if (same) option.copy(outcome = outcome) else option
                },
            )
        }
    }

    fun select(rule: ChapterRule) = _state.update { it.copy(selected = rule.key) }

    /** Saves the rule for all books and picks it. */
    fun saveRule(rule: ChapterRule.Custom) {
        viewModelScope.launch {
            rules.save(rule)
            // The list comes back from the store on its own time.
            state.first { state -> state.options.any { it.rule == rule } }
            select(rule)
        }
    }

    fun deleteRule(rule: ChapterRule.Custom) {
        viewModelScope.launch { rules.delete(rule.id) }
    }

    fun apply() {
        val plan = _state.value.plan ?: return
        if (_state.value.applying) return
        _state.update { it.copy(applying = true) }
        viewModelScope.launch {
            val result = rechapter.apply(bookId, plan)
            _state.update { it.copy(applying = false) }
            _results.send(result)
        }
    }

    companion object {
        /** Why [pattern] cannot be a rule. */
        internal fun problem(pattern: String): PatternProblem? = when {
            pattern.isBlank() -> PatternProblem.EMPTY
            pattern.length > ChapterRule.MAX_PATTERN -> PatternProblem.TOO_LONG
            else -> try {
                Pattern.compile(pattern)
                null
            } catch (_: PatternSyntaxException) {
                PatternProblem.SYNTAX
            }
        }
    }
}

internal enum class PatternProblem { EMPTY, TOO_LONG, SYNTAX }
