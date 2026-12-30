package com.zenread.data.tts.roles

import android.util.Log
import com.zenread.data.tts.TtsBookInfo
import com.zenread.data.tts.TtsSentence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Who speaks in the book being read aloud: looks speakers up in what is already worked out, and
 * keeps that ahead of the reading. The playback loop only ever uses what is there; asking runs
 * beside it, one request at a time, and its failures only show as [failed]. Main thread.
 */
internal class CastSession(
    private val book: TtsBookInfo,
    private val store: CastStore,
    private val attributor: DialogueAttributor,
    parent: CoroutineScope,
    private val now: () -> Long,
    private val onFailed: (Boolean) -> Unit = {},
) {
    private val scope = CoroutineScope(parent.coroutineContext + Job(parent.coroutineContext[Job]))

    private var members: Map<String, CastMember> = emptyMap()
    private var voices: List<CastVoice> = emptyList()

    /** Worked-out text by chapter; read from the store when the reading gets there. */
    private val texts = HashMap<Int, List<AttributedText>>()

    /**
     * The speakers of passages about to be spoken. They no longer change, or a voice could
     * switch after it has been synthesized, leaving a gap.
     */
    private val settled = object : LinkedHashMap<String, List<String?>>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String?>>?) = size > MAX_SETTLED
    }

    /** Text read so far, only the end of it: context for the next request. */
    private var read = ""

    /** Characters until it is worth looking ahead again, see [AttributionPlanner.Plan]. */
    private var clearChars = 0
    private var looking: Job? = null

    private var failures = 0
    private var retryAt = 0L

    /** Asking is pointless for the rest of the session. */
    private var stopped = false

    /** Reads the cast again, after the reader changed a voice. */
    suspend fun reload() = quietly {
        members = store.members(book.bookId).first().associateBy { it.name }
        voices = store.voices(book.bookId).first()
    }

    /** Loads what is known about the chapters of [passages]. */
    private suspend fun load(passages: List<TtsSentence>) {
        val missing = passages.map { ParagraphFlow.section(it.cfi) }.filter { it !in texts }.toSet()
        if (missing.isEmpty()) return
        val loaded = try {
            store.texts(book.bookId, missing).groupBy { it.section }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Saved speakers not read: ${e.javaClass.simpleName}")
            emptyMap()
        }
        // A request may have finished in the meantime.
        missing.forEach { texts.getOrPut(it) { loaded[it].orEmpty() } }
    }

    /** The speaker of each span of [passages] (null for narration and unknown speakers). */
    suspend fun speakers(passages: List<TtsSentence>, splits: List<QuoteSplit>): List<List<String?>> {
        load(passages)
        val places = AttributionLookup.locate(passages, textsOf(passages))
        val result = mutableListOf<List<String?>>()
        passages.forEachIndexed { i, passage ->
            val speakers = passage.cfi?.let(settled::get)?.takeIf { it.size == splits[i].spans.size }
                ?: splits[i].spans.map { span ->
                    when {
                        !span.dialogue -> null
                        // One line, one voice, even when its speaker became known halfway.
                        i > 0 && span.start == 0 && splits[i].continued -> result[i - 1].lastOrNull()
                        else -> places[i]?.let { AttributionLookup.speaker(passage.text, span.start, it) }
                    }
                }
            if (i <= 1) passage.cfi?.let { settled[it] = speakers }
            result += speakers
        }
        return result
    }

    private fun textsOf(passages: List<TtsSentence>) =
        passages.map { ParagraphFlow.section(it.cfi) }.distinct().flatMap { texts[it].orEmpty() }

    /** The voice of [name] with the engine of [context]; null for the general dialogue voice. */
    fun style(name: String, context: VoiceContext): VoiceStyle? {
        val member = members[name] ?: return null
        val picked = voices.firstOrNull { it.name == name && it.engine == context.engine }?.voice
        return RoleVoices.character(context, member, picked)
    }

    /**
     * [passage] is being spoken, by [speakers]: they may be shown from now on. Looks ahead with
     * [peek] when the worked-out text is running out; returns at once.
     */
    fun onSpeaking(passage: TtsSentence, speakers: List<String?>, tracker: DialogueTracker, peek: suspend (Int) -> List<TtsSentence>) {
        speakers.filterNotNull().distinct().forEach { name ->
            val member = members[name]?.takeUnless { it.heard } ?: return@forEach
            members = members + (name to member.copy(heard = true))
            scope.launch { quietly { store.markHeard(book.bookId, name) } }
        }
        clearChars -= passage.text.length
        if (!stopped && looking?.isActive != true && clearChars <= 0 && now() >= retryAt) {
            val before = read
            looking = scope.launch { quietly { lookAhead(before, tracker, peek) } }
        }
        read = (read + passage.text).takeLast(READ_CHARS)
    }

    private suspend fun lookAhead(before: String, tracker: DialogueTracker, peek: suspend (Int) -> List<TtsSentence>) {
        val wanted = AttributionPlanner.RUNWAY_CHARS + AttributionPlanner.BATCH_CHARS + LOOK_AHEAD_MARGIN
        // Passages are sentences or whole paragraphs; a first look tells how many are needed.
        val near = peek(MIN_PEEK).ifEmpty { return }
        val average = near.sumOf { it.text.length } / near.size
        val count = (wanted / average.coerceAtLeast(1)).coerceAtMost(MAX_PEEK)
        val passages = if (near.size < MIN_PEEK || count <= MIN_PEEK) near else peek(count).ifEmpty { near }
        load(passages)
        val covered = AttributionLookup.locate(passages, textsOf(passages)).map { it != null }
        val plan = AttributionPlanner.plan(passages, tracker.split(passages), covered, before)
        clearChars = plan.clearChars
        val batch = plan.batch ?: return
        val section = batch.parts.first().section
        val reply = try {
            attributor.attribute(
                AttributionRequest(
                    title = book.title,
                    author = book.author,
                    before = batch.before,
                    text = batch.text,
                    lines = batch.lines,
                    known = CastBook.known(members.values.toList(), section),
                ),
            )
        } catch (e: AttributionException) {
            onFailure(e)
            return
        }
        failures = 0
        onFailed(false)
        val attributed = batch.attributed(reply.speakers.map(CastBook::cleanName))
        val cast = reply.cast.mapNotNull { speaker -> CastBook.cleanName(speaker.name)?.let { speaker.copy(name = it) } }
        val all = store.add(book.bookId, attributed, cast)
        // Someone may have been heard while this was being saved.
        val heard = members.values.filter { it.heard }.map { it.name }.toSet()
        members = all.associate { it.name to if (it.name in heard) it.copy(heard = true) else it }
        attributed.groupBy { it.section }.forEach { (key, added) -> texts[key] = texts[key].orEmpty() + added }
    }

    private fun onFailure(e: AttributionException) {
        failures++
        Log.w(TAG, "Speakers not worked out (failure $failures, permanent ${e.permanent})")
        if (e.permanent || failures >= MAX_FAILURES) stopped = true
        // Wait longer each time; every attempt may cost money.
        retryAt = now() + (FIRST_RETRY_MS shl (2 * (failures - 1)).coerceAtMost(4))
        onFailed(true)
    }

    /** Nothing that goes wrong here may reach the playback loop. */
    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Cast: ${e.javaClass.simpleName}")
            // Not on every sentence again.
            retryAt = now() + FIRST_RETRY_MS
        }
    }

    fun close() = scope.cancel()

    private companion object {
        const val TAG = "ZenTtsCast"
        const val MAX_SETTLED = 200
        const val READ_CHARS = 400
        const val LOOK_AHEAD_MARGIN = 800
        const val MIN_PEEK = 40
        const val MAX_PEEK = 240

        /** 1, 4, then every 16 minutes. */
        const val FIRST_RETRY_MS = 60_000L
        const val MAX_FAILURES = 6
    }
}
