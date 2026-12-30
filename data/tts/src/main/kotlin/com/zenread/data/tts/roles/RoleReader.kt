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

/** What to speak for each passage, and who speaks in the first one. */
internal class RolePlan(val segments: List<List<SpeechSegment>>, val speakers: List<String?>)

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

    /**
     * The segments of each of [passages], which follow each other in the book. With a [cast],
     * characters whose lines are worked out get the voice [styleOf] gives them; every other line
     * of dialogue is read in [dialogue].
     */
    suspend fun plan(
        passages: List<TtsSentence>,
        narration: SpeechParams,
        dialogue: VoiceStyle,
        rewriter: TtsTextRewriter,
        cast: CastSession? = null,
        styleOf: (String) -> VoiceStyle? = { null },
    ): RolePlan {
        val splits = tracker.split(passages)
        val speakers = cast?.speakers(passages, splits)
        val spoken = dialogue.applyTo(narration)
        val segments = passages.mapIndexed { i, passage ->
            val spans = splits[i].spans.mapIndexed { j, span ->
                val params = when {
                    !span.dialogue -> narration
                    else -> speakers?.get(i)?.get(j)?.let(styleOf)?.applyTo(narration) ?: spoken
                }
                StyledSpan(span.start, span.end, params)
            }
            SpeechPlan.segments(passage.text, spans, rewriter)
        }
        return RolePlan(segments, speakers?.first().orEmpty())
    }

    /** Tells [cast] that [passage] is being spoken, by [speakers]. */
    fun onSpeaking(cast: CastSession, passage: TtsSentence, speakers: List<String?>, peek: suspend (Int) -> List<TtsSentence>) =
        cast.onSpeaking(passage, speakers, tracker, peek)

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
