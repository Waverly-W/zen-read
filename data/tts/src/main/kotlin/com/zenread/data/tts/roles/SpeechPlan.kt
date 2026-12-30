package com.zenread.data.tts.roles

import com.zenread.data.tts.RewrittenText
import com.zenread.data.tts.SpeechParams
import com.zenread.data.tts.SpeechProgress
import com.zenread.data.tts.TtsText
import com.zenread.data.tts.TtsTextRewriter

/** A stretch `[start, end)` of a passage and the voice it is read with. */
internal data class StyledSpan(val start: Int, val end: Int, val params: SpeechParams)

/** Part of a passage spoken in one go, in one voice. */
internal class SpeechSegment(
    /** What the engine hears, replacement rules applied. */
    val text: String,
    val params: SpeechParams,
    /** Where [text] starts in the rewritten passage. */
    private val offset: Int,
    private val passage: RewrittenText,
    /** Length of the original passage. */
    private val length: Int,
) {
    /**
     * The engine's position in this segment as a position in the original passage, which is all
     * the page knows about.
     */
    fun inPassage(progress: SpeechProgress): SpeechProgress {
        val start = passage.sourceOffset(offset)
        val end = passage.sourceOffset(offset + text.length)
        return SpeechProgress(
            offset = progress.offset?.let { passage.sourceOffset(offset + it) },
            fraction = progress.fraction?.let { (start + it.coerceIn(0f, 1f) * (end - start)) / length.coerceAtLeast(1) },
        )
    }
}

/** Cuts passages into segments. Pure. */
internal object SpeechPlan {
    /**
     * Segments of [text] for [spans], which cover it in order. The replacement rules see the
     * whole passage, as they do without dialogue voices, and the result is cut where the
     * original changes voice; so no rule (dropping the quotes, say) can move the cuts. Text
     * inserted by a rule goes with the start of what it replaced. Parts without anything to
     * pronounce join their neighbour. Empty when nothing is left to say.
     */
    fun segments(text: String, spans: List<StyledSpan>, rewriter: TtsTextRewriter): List<SpeechSegment> {
        val passage = rewriter.rewrite(text)
        if (!TtsText.isSpeakable(passage.text)) return emptyList()

        class Run(val start: Int, var end: Int, var params: SpeechParams)

        val runs = mutableListOf<Run>()
        var at = 0
        for (span in spans) {
            var end = at
            while (end < passage.text.length && passage.sourceOffset(end) < span.end) end++
            if (end > at) runs += Run(at, end, span.params)
            at = end
        }
        if (at < passage.text.length) {
            if (runs.isEmpty()) return emptyList()
            runs.last().end = passage.text.length
        }

        val merged = mutableListOf<Run>()
        for (run in runs) {
            val last = merged.lastOrNull()
            when {
                last == null -> merged += run
                last.params == run.params || !TtsText.isSpeakable(passage.text.substring(run.start, run.end)) -> last.end = run.end
                !TtsText.isSpeakable(passage.text.substring(last.start, last.end)) -> {
                    last.end = run.end
                    last.params = run.params
                }
                else -> merged += run
            }
        }
        return merged.map { SpeechSegment(passage.text.substring(it.start, it.end), it.params, it.start, passage, text.length) }
    }
}
