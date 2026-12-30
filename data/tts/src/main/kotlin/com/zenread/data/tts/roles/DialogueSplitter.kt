package com.zenread.data.tts.roles

/** Quotation marks that hold dialogue. Single quotes are left out: they nest, or are apostrophes. */
enum class QuoteMark(val open: Char, val close: Char) {
    DOUBLE('“', '”'),
    CORNER('「', '」'),
    WHITE_CORNER('『', '』'),
    STRAIGHT('"', '"'),
    ;

    companion object {
        fun openedBy(char: Char): QuoteMark? = entries.firstOrNull { it.open == char }

        /** The mark [char] closes; null for a straight quote, which does not tell its direction. */
        fun closedBy(char: Char): QuoteMark? = entries.firstOrNull { it.close == char && it.open != char }
    }
}

/** A stretch of a passage, `[start, end)`, that is either narration or (with its quotes) dialogue. */
data class QuoteSpan(val start: Int, val end: Int, val dialogue: Boolean)

/**
 * [spans] cover the whole passage in order; [open] is the quote still open at its end, and
 * [continued] says the first span goes on from the passage before.
 */
data class QuoteSplit(val spans: List<QuoteSpan>, val open: QuoteMark?, val continued: Boolean = false)

/**
 * Tells quoted dialogue from narration (docs/multi-voice.md). Pure; offsets are into the text
 * as given.
 *
 * The outermost quote decides: other marks inside it belong to it. A quote never closed runs to
 * the end of the passage; whether it goes on in the next one is up to the caller (`open`).
 * Short quoted words that are not speech (所谓“自由”) stay narration, see [isTerm].
 */
object DialogueSplitter {
    /** Longest quoted word or phrase, without sentence punctuation, that may be a mere term. */
    const val TERM_MAX_CHARS = 8
    private const val TERM_MAX_LATIN_CHARS = 24
    private const val TERM_MAX_WORDS = 3

    private const val SENTENCE_PUNCTUATION = "。！？!?…⋯，,；;：:—～~.\n"
    private const val SENTENCE_ENDS = "。！？!?….\n"

    /** The words right before a quote that say someone speaks. */
    private val speechVerb = Regex(
        "(?:[说說道问問答喊骂罵嚷吼叹嘆曰]|\\b(?:said|says|asked|asks|replied|answered|cried|shouted|yelled|whispered|muttered|exclaimed))$",
        RegexOption.IGNORE_CASE,
    )

    /** Words that only look like a speech verb: 知道, 据说, 小说… */
    private val notSpeech = Regex("(?:知道|难道|難道|味道|街道|听说|聽說|据说|據說|传说|傳說|小说|小說|所说|所說|学问|學問|疑问|疑問|顾问|顧問)$")

    /** What follows a quoted word that is being talked about, not spoken. */
    private val namingSuffix = Regex("^(?:[是的这這之、和与與或及]|一[词詞]|[两兩二三四]个?字)")

    /** Splits [text]; [open] is the quote it starts inside of, if any. */
    fun split(text: String, open: QuoteMark? = null): QuoteSplit {
        val spans = mutableListOf<QuoteSpan>()
        var narration = 0
        var i = 0
        // End of the last quote taken for a term: a list (“自由”“平等”) is all terms.
        var termEnd = -1
        if (open != null) {
            val close = text.indexOf(open.close)
            if (close < 0) return QuoteSplit(listOf(QuoteSpan(0, text.length, dialogue = true)), open, continued = true)
            spans += QuoteSpan(0, close + 1, dialogue = true)
            i = close + 1
            narration = i
        }
        while (i < text.length) {
            val mark = QuoteMark.openedBy(text[i])
            if (mark == null || (mark == QuoteMark.STRAIGHT && !opensStraight(text, i))) {
                i++
                continue
            }
            val close = text.indexOf(mark.close, i + 1)
            if (close >= 0 && isTerm(text, i, close, afterTerm = termEnd == i)) {
                i = close + 1
                termEnd = i
                continue
            }
            if (i > narration) spans += QuoteSpan(narration, i, dialogue = false)
            if (close < 0) {
                spans += QuoteSpan(i, text.length, dialogue = true)
                return QuoteSplit(spans, mark, continued = open != null)
            }
            i = close + 1
            narration = i
            spans += QuoteSpan(spans.lastOrNull()?.end ?: 0, i, dialogue = true)
        }
        if (narration < text.length) spans += QuoteSpan(narration, text.length, dialogue = false)
        return QuoteSplit(spans, open = null, continued = open != null)
    }

    /**
     * The quote a passage starts inside of, judged from [texts], the passage and the ones that
     * continue its paragraph: a closing mark with no opening one before it. For places reached
     * by a jump, where the text before is not known.
     */
    fun openAtStart(texts: List<String>): QuoteMark? {
        for (text in texts) {
            for (char in text) {
                QuoteMark.closedBy(char)?.let { return it }
                if (QuoteMark.openedBy(char).let { it != null && it != QuoteMark.STRAIGHT }) return null
            }
        }
        return null
    }

    /** A straight quote opens before a word; after a digit it is an inch mark. */
    private fun opensStraight(text: String, index: Int): Boolean {
        if (index + 1 >= text.length || text[index + 1].isWhitespace()) return false
        return index == 0 || !text[index - 1].isDigit()
    }

    /**
     * True when the quote from [open] to [close] is a word being mentioned, not a line of
     * dialogue: short, no sentence punctuation inside, and nothing around it that points to
     * speech. A colon or a speech verb before it, or standing at the start of a sentence, does,
     * unless the words after it talk about it (“自由”是…).
     */
    private fun isTerm(text: String, open: Int, close: Int, afterTerm: Boolean): Boolean {
        val inner = text.substring(open + 1, close).trim()
        if (inner.isEmpty()) return true
        if (inner.any { it in SENTENCE_PUNCTUATION } || !isShort(inner)) return false
        if (afterTerm) return true
        val before = text.substring(0, open).trimEnd()
        if (before.endsWith('：') || before.endsWith(':')) return false
        val clause = before.trimEnd('，', ',', ' ')
        if (speechVerb.containsMatchIn(clause) && !notSpeech.containsMatchIn(clause)) return false
        val startsSentence = before.isEmpty() || before.last() in SENTENCE_ENDS ||
            before.last() == '"' || QuoteMark.closedBy(before.last()) != null
        return !startsSentence || namingSuffix.containsMatchIn(text.substring(close + 1).trimStart())
    }

    private fun isShort(inner: String): Boolean =
        if (inner.any { it.code >= CJK_START }) {
            inner.length <= TERM_MAX_CHARS
        } else {
            inner.length <= TERM_MAX_LATIN_CHARS && inner.split(' ').count { it.isNotEmpty() } <= TERM_MAX_WORDS
        }

    /** From here on characters are CJK (kana, Han, Hangul); before it, alphabets. */
    private const val CJK_START = 0x2E80
}
