package com.zenread.data.tts.roles

import com.zenread.data.tts.BookScript
import com.zenread.data.tts.SpeechItem
import com.zenread.data.tts.SpeechParams
import com.zenread.data.tts.SpeechProgress
import com.zenread.data.tts.TtsEngine
import com.zenread.data.tts.TtsException
import com.zenread.data.tts.TtsSentence
import com.zenread.data.tts.TtsSettings
import com.zenread.data.tts.TtsTextRewriter
import com.zenread.data.tts.TtsVoice
import kotlinx.coroutines.CancellationException

/**
 * Reads passages in several voices for the playback loop. The loop, the text source and the
 * page keep working in whole passages; only the engine sees the segments. Main thread.
 */
internal class RoleReader {
    private val tracker = DialogueTracker()

    private var catalogOwner: TtsEngine? = null
    private var catalog: List<TtsVoice> = emptyList()

    /** The voices of a session's engine; asked once per engine. */
    suspend fun context(engine: TtsEngine, settings: TtsSettings, script: BookScript?): VoiceContext {
        val voices = RoleVoices.catalog(engine.type, settings) ?: run {
            if (catalogOwner !== engine) {
                catalog = try {
                    engine.voices()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: TtsException) {
                    // The engine did not start: let the loop hand over, as when speaking fails.
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                catalogOwner = engine
            }
            catalog
        }
        return VoiceContext(engine.type, settings, script, voices)
    }

    /** How many passages, the current one first, are needed to plan [current]. */
    fun lookAhead(current: TtsSentence): Int = if (tracker.knows(current)) UPCOMING else JUMP_LOOK_AHEAD

    /** The segments of each of [passages], which follow each other in the book. */
    fun plan(
        passages: List<TtsSentence>,
        narration: SpeechParams,
        dialogue: VoiceStyle,
        rewriter: TtsTextRewriter,
    ): List<List<SpeechSegment>> {
        val spoken = dialogue.applyTo(narration)
        return passages.zip(tracker.split(passages)) { passage, split ->
            val spans = split.spans.map { StyledSpan(it.start, it.end, if (it.dialogue) spoken else narration) }
            SpeechPlan.segments(passage.text, spans, rewriter)
        }
    }

    companion object {
        /** Passages planned at a time: the current one and those to synthesize ahead. */
        const val UPCOMING = 4

        /** After a jump into the middle of a paragraph: enough to find the end of a long speech. */
        const val JUMP_LOOK_AHEAD = 24

        /**
         * Speaks [current] segment by segment, keeping the following ones and [upcoming]
         * synthesized ahead. [onProgress] gets positions in the whole passage.
         */
        suspend fun speak(
            engine: TtsEngine,
            passage: TtsSentence,
            current: List<SpeechSegment>,
            upcoming: List<SpeechSegment>,
            onProgress: (SpeechProgress) -> Unit,
        ) {
            current.forEachIndexed { index, segment ->
                if (engine.wantsPrefetch) {
                    engine.prefetchItems((current.drop(index) + upcoming).map { SpeechItem(it.text, it.params) })
                }
                engine.speak(passage.copy(text = segment.text), segment.params) { onProgress(segment.inPassage(it)) }
            }
        }
    }
}
