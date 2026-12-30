package com.zenread.feature.reader.textrules

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zenread.core.model.Book
import com.zenread.core.model.BookFormat
import com.zenread.core.model.TextRule
import com.zenread.core.model.TextRuleBook
import com.zenread.core.model.TextRules
import com.zenread.feature.reader.R
import com.zenread.feature.textrules.TextRuleFromSelection
import com.zenread.feature.textrules.TextRulesViewModel
import com.zenread.reader.engine.ReaderEvent
import com.zenread.reader.engine.ReaderEvent.TextRuleProblem.Kind

/** The text rules of the open book (docs/text-rules.md). */
@Stable
class ReaderTextRules internal constructor() {
    /** The rules at work, in order; null until they are read, and the page waits for them. */
    var active by mutableStateOf<List<TextRule>?>(null)
        internal set

    /** The book as a rule refers to it; null for a preview, which is not a book yet. */
    var book by mutableStateOf<TextRuleBook?>(null)
        internal set

    /** Pages of PDFs and comics are pictures: no rules. */
    var available by mutableStateOf(false)
        internal set

    /** Selected text a new rule is being written for. */
    internal var selection by mutableStateOf<String?>(null)
    internal var problem by mutableStateOf<ReaderEvent.TextRuleProblem?>(null)

    fun newRule(selection: String) {
        this.selection = selection
    }

    /** The page could not apply a rule as written. */
    fun onProblem(event: ReaderEvent.TextRuleProblem) {
        problem = event
    }
}

@Composable
internal fun rememberReaderTextRules(book: Book?): ReaderTextRules {
    val all by hiltViewModel<TextRulesViewModel>().rules.collectAsStateWithLifecycle()
    val state = remember { ReaderTextRules() }
    val ref = remember(book?.fileHash, book?.title) {
        book?.takeIf { it.fileHash.isNotEmpty() }?.let { TextRuleBook(it.fileHash, it.title) }
    }
    state.book = ref
    state.available = book != null && book.format != BookFormat.PDF && book.format != BookFormat.CBZ
    state.active = remember(all, ref) { all?.let { TextRules.forBook(it, ref?.fileHash.orEmpty()) } }
    return state
}

/** The editor opened from the selection menu, and the message about a rule that does not work. */
@Composable
internal fun ReaderTextRulesHost(state: ReaderTextRules, snackbar: SnackbarHostState) {
    state.selection?.let { selection ->
        TextRuleFromSelection(selection, state.book, onDismiss = { state.selection = null })
    }
    val resources = LocalResources.current
    val problem = state.problem
    LaunchedEffect(problem) {
        if (problem == null) return@LaunchedEffect
        val rule = state.active?.firstOrNull { it.id == problem.ruleId }?.let { it.name.ifBlank { it.pattern } }.orEmpty()
        snackbar.showSnackbar(
            when (problem.kind) {
                Kind.INVALID -> resources.getString(R.string.reader_text_rule_invalid, rule)
                Kind.TIMEOUT -> resources.getString(R.string.reader_text_rule_timeout, rule)
                Kind.LIMITED -> resources.getString(R.string.reader_text_rule_limited)
                Kind.UNSUPPORTED -> resources.getString(R.string.reader_text_rule_unsupported)
            },
        )
        state.problem = null
    }
}
