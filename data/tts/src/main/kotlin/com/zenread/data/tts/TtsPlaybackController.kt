package com.zenread.data.tts

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.zenread.data.tts.offline.OfflineModelStore
import com.zenread.data.tts.offline.PackState
import com.zenread.data.tts.roles.CastSession
import com.zenread.data.tts.roles.CastStore
import com.zenread.data.tts.roles.DialogueAttributor
import com.zenread.data.tts.roles.RoleReader
import com.zenread.data.tts.roles.RoleVoices
import com.zenread.data.tts.roles.VoiceContext
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class TtsStatus { IDLE, PREPARING, PLAYING, PAUSED }

/**
 * Auto mode switched to [to]: after a failure, or back to a better engine ([restored]) once it
 * works again.
 */
data class TtsNotice(val to: TtsEngineType, val restored: Boolean)

data class TtsPlaybackState(
    val status: TtsStatus = TtsStatus.IDLE,
    val book: TtsBookInfo? = null,
    /** Chapter of the sentence being read (from foliate-js `onTtsChapter`). */
    val chapter: String? = null,
    val sentence: TtsSentence? = null,
    val engine: TtsEngineType = TtsEngineType.SYSTEM,
    val rate: Float = 1f,
    /** Armed sleep timer, see [SleepTimerOption]. */
    val sleepTimerMinutes: Int = SleepTimerOption.OFF,
    val sleepRemainingMillis: Long? = null,
    /** Last failure; playback is paused on the sentence that failed so play retries it. */
    val error: TtsException? = null,
    /** Auto mode just changed the engine by itself; shown for a few seconds. */
    val notice: TtsNotice? = null,
) {
    val active: Boolean get() = status != TtsStatus.IDLE
    val playing: Boolean get() = status == TtsStatus.PLAYING || status == TtsStatus.PREPARING
}

/** The cast of [bookId] in a running session (docs/multi-voice.md). */
data class CastState(
    val bookId: Long,
    /** The book's script, when voices follow it. */
    val script: BookScript?,
    /** The last attempt to work out who is speaking failed. */
    val failed: Boolean = false,
)

/**
 * The read-aloud session: pulls sentences from a [TtsTextSource] (the reader's WebView), speaks
 * them with the configured [TtsEngine], and publishes state for the reader UI and the media
 * session ([TtsPlaybackService]). One session at a time; everything runs on the main thread.
 *
 * Transport commands are serialized with a mutex. The playback loop itself is not under the
 * mutex: commands cancel and join it, then move the cursor and relaunch it.
 */
@Singleton
class TtsPlaybackController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: TtsSettingsRepository,
    private val engines: TtsEngineFactory,
    private val offlineModels: OfflineModelStore,
    private val offlineOffer: OfflineVoiceOffer,
    private val castStore: CastStore,
    private val attributor: DialogueAttributor,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()

    private val _state = MutableStateFlow(TtsPlaybackState())
    val state: StateFlow<TtsPlaybackState> = _state.asStateFlow()

    private var settings = TtsSettings()

    /** Built-in and user replacement rules; edits apply from the next sentence. */
    private var rewriter = TtsTextRewriter.NONE
    private var source: TtsTextSource? = null
    private var engine: TtsEngine? = null
    private var loop: Job? = null
    private var current: TtsSentence? = null

    /** Engines this session may use, best first; one for a hand-picked engine. */
    private var candidates: List<TtsEngineType> = emptyList()

    /** The session picks engines by itself (auto mode when it started). */
    private var auto = false

    /** Engines that failed for a lasting reason; not tried again this session. */
    private val givenUp = mutableSetOf<TtsEngineType>()

    /** The book's script, judged from the first passages; picks the voice's language. */
    private var script: BookScript? = null

    /** Tells dialogue from narration when it has its own voice. */
    private var roles = RoleReader()

    /** Who speaks in the book, when each character has a voice; null otherwise. */
    private var cast: CastSession? = null

    private val _castState = MutableStateFlow<CastState?>(null)

    /** The running session's cast; null while characters have no voices of their own. */
    val castState: StateFlow<CastState?> = _castState.asStateFlow()

    /** Section of the last sentence spoken, to notice a new chapter. */
    private var lastSection: Int? = null
    private var noticeTimer: Job? = null

    /** The engine paused mid-sentence and [loop] is still suspended in `speak`. */
    private var pausedInEngine = false
    private var resumeOnFocusGain = false

    private val sleepTimer = SleepTimer()
    private var sleepTicker: Job? = null

    /** A session whose WebView is being rebuilt (configuration change). */
    private data class Detached(val bookId: Long, val cfi: String?, val wasPlaying: Boolean)

    private var detached: Detached? = null

    private val environment by lazy {
        PlaybackEnvironment(
            context,
            onFocusChange = ::onFocusChange,
            onNoisy = { pause() },
        )
    }

    init {
        scope.launch {
            settingsRepository.settings.collect { next ->
                settings = next
                _state.update { it.copy(rate = next.rate) }
            }
        }
        scope.launch {
            settingsRepository.spokenRules.collect { rewriter = TtsTextRewriter(it) }
        }
        scope.launch {
            // A voice downloaded mid-session (from the bar's suggestion) backs up Edge at once.
            offlineModels.states
                .map { states -> states.values.any { it == PackState.Installed } }
                .distinctUntilChanged()
                .collect { installed -> if (installed) command { candidates = AutoEngineOrder.withOfflineVoice(candidates) } }
        }
    }

    // --- Commands ------------------------------------------------------------------------------

    /**
     * Starts reading [book] from [fromCfi] (or the visible page), replacing any other session.
     * Call from the foreground: it starts [TtsPlaybackService].
     */
    fun start(source: TtsTextSource, book: TtsBookInfo, fromCfi: String? = null) = command {
        stopLocked()
        roles = RoleReader()
        settings = settingsRepository.current()
        auto = settings.autoEngine
        candidates = engines.candidates(settings)
        givenUp.clear()
        lastSection = null
        val engine = engines.create(settings, candidates.first()).also { engine = it }
        this.source = source
        resumeOnFocusGain = false
        sleepTimer.set(settings.sleepTimerMinutes, now(), playing = true, chapter = null)
        _state.value = TtsPlaybackState(
            status = TtsStatus.PREPARING,
            book = book,
            engine = engine.type,
            rate = settings.rate,
            sleepTimerMinutes = settings.sleepTimerMinutes,
            sleepRemainingMillis = sleepTimer.remaining(now()),
        )
        startService()
        updateSleepTicker()
        // Denied during a call, for example: place the cursor and wait for play.
        val focused = environment.requestFocus()
        if (!placeCursor(source, fromCfi, engine)) return@command
        script = detectScript(source)
        onEngineChosen(engine.type)
        if (focused) {
            launchLoop()
        } else {
            Log.w(TAG, "Audio focus denied")
            sleepTimer.onPause(now())
            _state.update { it.copy(status = TtsStatus.PAUSED) }
        }
    }

    /**
     * Puts the page's speech cursor at [fromCfi] (or the visible page) and makes it [current].
     * On failure the session stays paused with an error, so play retries and stop dismisses.
     */
    private suspend fun placeCursor(source: TtsTextSource, fromCfi: String?, engine: TtsEngine): Boolean {
        val first = try {
            source.start(fromCfi, paragraphMode = engine.type.online)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not place the read-aloud cursor: ${e.javaClass.simpleName}")
            null
        }
        current = first
        if (first == null) {
            sleepTimer.onPause(now())
            _state.update {
                it.copy(status = TtsStatus.PAUSED, error = TtsException(TtsException.Reason.ENGINE_UNAVAILABLE, "No text"))
            }
        }
        return first != null
    }

    fun play() = command { playLocked() }

    fun pause() = command {
        resumeOnFocusGain = false
        pauseLocked(abandonFocus = true)
    }

    fun togglePlayPause() = command {
        resumeOnFocusGain = false
        if (_state.value.playing) pauseLocked(abandonFocus = true) else playLocked()
    }

    fun next() = command { moveLocked(forward = true) }

    fun previous() = command { moveLocked(forward = false) }

    fun stop() = command { stopLocked() }

    fun setRate(rate: Float) {
        val value = rate.coerceIn(TtsSettings.RATE_RANGE)
        _state.update { it.copy(rate = value) }
        scope.launch { settingsRepository.update { it.copy(rate = value) } }
    }

    fun setSleepTimer(minutes: Int) {
        sleepTimer.set(minutes, now(), playing = _state.value.status == TtsStatus.PLAYING, chapter = current?.section?.toString())
        _state.update { it.copy(sleepTimerMinutes = minutes, sleepRemainingMillis = sleepTimer.remaining(now())) }
        updateSleepTicker()
    }

    fun clearError() = _state.update { it.copy(error = null) }

    /**
     * Applies changed voice settings to the running session now instead of at the next start:
     * re-reads them, switches engine if the best one changed, and restarts the current sentence
     * so the new voice is heard at once. Does nothing without a session.
     */
    fun reconfigure() = command {
        if (source == null || !_state.value.active) return@command
        settings = settingsRepository.current()
        auto = settings.autoEngine
        candidates = engines.candidates(settings)
        givenUp.clear()
        val wasPlaying = _state.value.playing
        loop?.cancelAndJoin()
        loop = null
        pausedInEngine = false
        // The offline voices may have changed too.
        roles = RoleReader()
        if (settings.dialogueVoice && settings.castVoices) cast?.reload() else closeCast()
        val target = candidates.first()
        if (engine?.type != target) {
            if (!switchEngine(target, restored = false, announce = false)) return@command stopLocked()
        }
        if (wasPlaying) {
            engine?.resume()
            launchLoop()
        } else {
            _state.update { it.copy(sentence = current) }
        }
    }

    /** Chapter title reported by the page for the sentence being read. */
    fun onChapter(bookId: Long, title: String) {
        if (_state.value.book?.bookId == bookId && _state.value.active) _state.update { it.copy(chapter = title.ifBlank { null }) }
    }

    /** True when [source]'s book is the one being read (playing or paused). */
    fun isReading(bookId: Long): Boolean = _state.value.active && _state.value.book?.bookId == bookId

    /**
     * The page behind [source] is going away. With [resumable] (a configuration change, or the
     * session moving between the reader and a background page) the session waits up to
     * [timeoutMs] for [attach] with a new page of the same book; otherwise it stops.
     */
    fun detach(source: TtsTextSource, resumable: Boolean, timeoutMs: Long = REATTACH_TIMEOUT_MS) = command {
        if (this.source !== source) return@command
        val status = _state.value.status
        if (!resumable || status == TtsStatus.IDLE) {
            stopLocked()
            return@command
        }
        val marker = Detached(source.bookId, current?.cfi, wasPlaying = status == TtsStatus.PLAYING || status == TtsStatus.PREPARING)
        detached = marker
        loop?.cancelAndJoin()
        loop = null
        pausedInEngine = false
        this.source = null
        environment.onNotPlaying()
        sleepTimer.onPause(now())
        _state.update { it.copy(status = TtsStatus.PAUSED) }
        scope.launch {
            delay(timeoutMs)
            mutex.withLock { if (detached === marker) stopLocked() }
        }
    }

    /** Re-binds a session detached by a configuration change to the rebuilt page. */
    fun attach(source: TtsTextSource) = command {
        val marker = detached ?: return@command
        if (marker.bookId != source.bookId) return@command
        detached = null
        this.source = source
        val engine = engine ?: return@command stopLocked()
        val first = try {
            source.start(marker.cfi, paragraphMode = engine.type.online)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not resume read-aloud: ${e.javaClass.simpleName}")
            null
        }
        if (first == null) return@command stopLocked()
        current = first
        if (marker.wasPlaying && environment.requestFocus()) {
            engine.resume()
            launchLoop()
        } else {
            _state.update { it.copy(status = TtsStatus.PAUSED, sentence = first) }
        }
    }

    // --- Internals -----------------------------------------------------------------------------

    private fun command(block: suspend () -> Unit) {
        scope.launch { mutex.withLock { block() } }
    }

    private fun launchLoop() {
        pausedInEngine = false
        loop = scope.launch { runLoop() }
    }

    /**
     * Speaks sentence after sentence. A failure hands the session to the next candidate engine
     * (auto mode) and carries on from the same sentence; with none left it pauses with the error.
     */
    private suspend fun runLoop() {
        while (true) {
            try {
                speakUntilDone()
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = e as? TtsException ?: TtsException(TtsException.Reason.ENGINE_UNAVAILABLE, e.javaClass.simpleName)
                if (handOver(error)) continue
                Log.w(TAG, "Read-aloud paused after ${e.javaClass.simpleName}: ${error.reason}")
                pausedInEngine = false
                environment.onNotPlaying()
                sleepTimer.onPause(now())
                _state.update { it.copy(status = TtsStatus.PAUSED, error = error) }
                return
            }
        }
    }

    private suspend fun speakUntilDone() {
        while (true) {
            val src = source ?: return
            val sentence = current ?: run {
                // End of the book. Stop outside this job: stop() joins the loop.
                scope.launch(Dispatchers.Main) { stop() }
                return
            }
            if (sleepTimer.onChapter(sentence.section?.toString())) {
                // End-of-chapter timer: hold on the first sentence of the next chapter.
                sleepTimer.cancel()
                finishBySleepTimer(sentence)
                return
            }
            val newChapter = sentence.section != null && lastSection != null && sentence.section != lastSection
            lastSection = sentence.section
            if (newChapter && restorePreferred(sentence)) continue
            val eng = engine ?: return
            // The engine hears the rewritten text; the page keeps the original (highlight, CFI).
            val spoken = rewriter.rewrite(sentence.text)
            if (!TtsText.isSpeakable(spoken.text)) {
                current = src.next()
                continue
            }
            _state.update { it.copy(status = TtsStatus.PLAYING, sentence = sentence, error = null) }
            environment.onPlaying()
            sleepTimer.onPlay(now())
            val params = settings.speechParams(eng.type, script)
            if (settings.dialogueVoice && speakInRoles(src, eng, sentence, params)) {
                current = src.next()
                continue
            }
            if (eng.wantsPrefetch) {
                val upcoming = try {
                    src.peek(PREFETCH_COUNT)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    listOf(sentence)
                }
                eng.prefetch(upcoming.ifEmpty { listOf(sentence) }.map(::rewritten), params)
            }
            var lastFollow = 0L
            eng.speak(sentence.copy(text = spoken.text), params) { progress ->
                // Word callbacks can be very frequent; the page only needs a few per second.
                val time = now()
                if (time - lastFollow >= FOLLOW_INTERVAL_MS) {
                    lastFollow = time
                    val offset = progress.offset?.let(spoken::sourceOffset)
                    src.followProgress(sentence, progress.copy(offset = offset))
                }
            }
            current = src.next()
        }
    }

    /**
     * Reads [sentence] with dialogue in its own voice (docs/multi-voice.md). False, having said
     * nothing, when [eng] cannot sound different from the narrator: it is then read plainly.
     */
    private suspend fun speakInRoles(src: TtsTextSource, eng: TtsEngine, sentence: TtsSentence, params: SpeechParams): Boolean {
        val voices = roles.context(eng, settings, script)
        val dialogue = RoleVoices.dialogue(voices) ?: return false
        val following = try {
            src.peek(roles.lookAhead(sentence)).drop(1)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        val narration = params.copy(voice = voices.narrator)
        val cast = castFor(voices)
        val plan = roles.plan(listOf(sentence) + following, narration, dialogue, rewriter, cast) { cast?.style(it, voices) }
        cast?.let { roles.onSpeaking(it, sentence, plan.speakers, src::peek) }
        var lastFollow = 0L
        RoleReader.speak(eng, sentence, plan.segments.first(), plan.segments.drop(1).flatten()) { progress ->
            val time = now()
            if (time - lastFollow >= FOLLOW_INTERVAL_MS) {
                lastFollow = time
                src.followProgress(sentence, progress)
            }
        }
        return true
    }

    /** The session's cast, when characters get their own voices and [voices] has some to give. */
    private suspend fun castFor(voices: VoiceContext): CastSession? {
        val book = _state.value.book
        if (!settings.castVoices || book == null || !RoleVoices.supportsCast(voices)) {
            closeCast()
            return null
        }
        _castState.update { CastState(book.bookId, voices.matchedScript, failed = it?.failed == true) }
        return cast ?: CastSession(book, castStore, attributor, scope, ::now) { failed ->
            _castState.update { it?.copy(failed = failed) }
        }.also {
            cast = it
            it.reload()
        }
    }

    private fun closeCast() {
        cast?.close()
        cast = null
        _castState.value = null
    }

    /** After [error], moves the session to the next candidate engine. False when there is none. */
    private suspend fun handOver(error: TtsException): Boolean {
        val failed = engine?.type ?: return false
        if (!AutoEngineOrder.transient(error)) givenUp += failed
        val next = AutoEngineOrder.next(candidates, failed, givenUp) ?: return false
        Log.w(TAG, "Read-aloud moves from $failed to $next after ${error.reason}")
        return switchEngine(next, restored = false)
    }

    /**
     * At a chapter boundary, returns to the best engine still worth trying (Edge once the
     * network is back, even if the session started offline). True when the engine changed and
     * the cursor was placed again.
     */
    private suspend fun restorePreferred(sentence: TtsSentence): Boolean {
        val type = engine?.type ?: return false
        if (!auto) return false
        // The network may have come or gone since the session started.
        candidates = engines.candidates(settings.copy(autoEngine = true))
        val best = candidates.firstOrNull { it !in givenUp } ?: return false
        if (best == type || candidates.indexOf(best) > candidates.indexOf(type)) return false
        current = sentence
        return switchEngine(best, restored = true)
    }

    /**
     * Replaces the engine and places the cursor again at the current sentence: online engines
     * read paragraphs, the others sentences, so the unit to read changes with the engine.
     */
    private suspend fun switchEngine(type: TtsEngineType, restored: Boolean, announce: Boolean = true): Boolean {
        val src = source ?: return false
        engine?.release()
        val created = engines.create(settings, type)
        engine = created
        val placed = try {
            src.start(current?.cfi, paragraphMode = type.online)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not place the cursor for $type: ${e.javaClass.simpleName}")
            null
        } ?: return false
        current = placed
        if (announce) showNotice(TtsNotice(type, restored))
        onEngineChosen(type)
        _state.update { it.copy(engine = type) }
        return true
    }

    /** Auto mode's engine choice decides whether to suggest the offline voice. */
    private suspend fun onEngineChosen(type: TtsEngineType) {
        if (!auto) return
        when (type) {
            TtsEngineType.SYSTEM -> offlineOffer.noteSystemFallback()
            TtsEngineType.EDGE -> offlineOffer.offerIfDue()
            else -> Unit
        }
    }

    private suspend fun detectScript(source: TtsTextSource): BookScript? = try {
        BookScript.detect(source.peek(SCRIPT_SAMPLE).map { it.text })
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun showNotice(notice: TtsNotice) {
        _state.update { it.copy(notice = notice) }
        noticeTimer?.cancel()
        noticeTimer = scope.launch {
            delay(NOTICE_MILLIS)
            _state.update { if (it.notice === notice) it.copy(notice = null) else it }
        }
    }

    fun clearNotice() = _state.update { it.copy(notice = null) }

    private fun rewritten(sentence: TtsSentence): TtsSentence {
        val spoken = rewriter.rewrite(sentence.text)
        return if (spoken.changed) sentence.copy(text = spoken.text) else sentence
    }

    private fun finishBySleepTimer(sentence: TtsSentence) {
        pausedInEngine = false
        environment.onNotPlaying()
        environment.abandonFocus()
        _state.update {
            it.copy(status = TtsStatus.PAUSED, sentence = sentence, sleepTimerMinutes = SleepTimerOption.OFF, sleepRemainingMillis = null)
        }
        updateSleepTicker()
    }

    private suspend fun playLocked() {
        if (_state.value.status != TtsStatus.PAUSED || source == null) return
        if (!environment.requestFocus()) {
            Log.w(TAG, "Audio focus denied")
            return
        }
        val eng = engine ?: return
        val src = source ?: return
        // A failed start left no cursor: try placing it again from the visible page.
        if (current == null && !placeCursor(src, null, eng)) return
        sleepTimer.onPlay(now())
        if (pausedInEngine && loop?.isActive == true) {
            pausedInEngine = false
            eng.resume()
            environment.onPlaying()
            _state.update { it.copy(status = TtsStatus.PLAYING, error = null) }
        } else {
            eng.resume()
            loop?.cancelAndJoin()
            launchLoop()
        }
    }

    private suspend fun pauseLocked(abandonFocus: Boolean) {
        if (!_state.value.playing) return
        if (loop?.isActive == true && engine?.pause() == true) {
            pausedInEngine = true
        } else {
            loop?.cancelAndJoin()
            loop = null
            pausedInEngine = false
        }
        sleepTimer.onPause(now())
        environment.onNotPlaying()
        if (abandonFocus) environment.abandonFocus()
        _state.update { it.copy(status = TtsStatus.PAUSED, sleepRemainingMillis = sleepTimer.remaining(now())) }
    }

    private suspend fun moveLocked(forward: Boolean) {
        val src = source ?: return
        if (!_state.value.active) return
        val wasPlaying = _state.value.playing
        loop?.cancelAndJoin()
        loop = null
        pausedInEngine = false
        val moved = try {
            if (forward) src.next() else src.prev()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Read-aloud navigation failed: ${e.javaClass.simpleName}")
            null
        }
        if (moved == null && forward) {
            stopLocked()
            return
        }
        if (moved != null) current = moved
        if (wasPlaying) {
            engine?.resume()
            launchLoop()
        } else {
            _state.update { it.copy(status = TtsStatus.PAUSED, sentence = current) }
        }
    }

    private suspend fun stopLocked() {
        loop?.cancelAndJoin()
        loop = null
        pausedInEngine = false
        engine?.release()
        engine = null
        source?.stop()
        source = null
        current = null
        detached = null
        candidates = emptyList()
        auto = false
        script = null
        closeCast()
        givenUp.clear()
        lastSection = null
        noticeTimer?.cancel()
        environment.onNotPlaying()
        environment.abandonFocus()
        sleepTimer.cancel()
        _state.value = TtsPlaybackState(rate = settings.rate, error = _state.value.error)
        updateSleepTicker()
    }

    private fun onFocusChange(change: FocusChange) = command {
        when (change) {
            FocusChange.LOSS -> {
                resumeOnFocusGain = false
                pauseLocked(abandonFocus = true)
            }
            FocusChange.LOSS_TRANSIENT -> if (_state.value.playing) {
                resumeOnFocusGain = true
                pauseLocked(abandonFocus = false)
            }
            FocusChange.GAIN -> if (resumeOnFocusGain) {
                resumeOnFocusGain = false
                playLocked()
            }
        }
    }

    private fun updateSleepTicker() {
        if (!sleepTimer.armed || sleepTimer.endOfChapter || !_state.value.active) {
            sleepTicker?.cancel()
            sleepTicker = null
            return
        }
        if (sleepTicker?.isActive == true) return
        sleepTicker = scope.launch {
            while (isActive) {
                delay(1_000)
                val remaining = sleepTimer.remaining(now())
                _state.update { it.copy(sleepRemainingMillis = remaining) }
                if (remaining == 0L) {
                    sleepTimer.cancel()
                    _state.update { it.copy(sleepTimerMinutes = SleepTimerOption.OFF, sleepRemainingMillis = null) }
                    pause()
                    break
                }
            }
        }
    }

    private fun startService() {
        try {
            context.startService(Intent(context, TtsPlaybackService::class.java))
        } catch (e: IllegalStateException) {
            // Background start restrictions; the session still works while the app is visible.
            Log.w(TAG, "Could not start playback service: ${e.javaClass.simpleName}")
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    private companion object {
        const val TAG = "ZenTts"
        const val PREFETCH_COUNT = 4
        const val REATTACH_TIMEOUT_MS = 10_000L
        const val FOLLOW_INTERVAL_MS = 400L
        const val NOTICE_MILLIS = 6_000L

        /** Passages read to judge the book's script: a few paragraphs, or a dozen sentences. */
        const val SCRIPT_SAMPLE = 12
    }
}
