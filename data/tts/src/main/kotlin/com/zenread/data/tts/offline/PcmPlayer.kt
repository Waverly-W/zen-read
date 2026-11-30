package com.zenread.data.tts.offline

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import com.zenread.data.tts.TtsException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * Streams synthesized speech into one long-lived [AudioTrack], so sentences follow each other
 * without the gap of preparing a player per clip, and a sentence starts playing with its first
 * chunk. Audio focus and the media session are handled by the playback controller.
 * Main thread only.
 */
internal class PcmPlayer {
    private var track: AudioTrack? = null
    private var sampleRate = 0
    private var bufferFrames = 0

    /** Frames written to [track] since it was created. */
    private var written = 0L
    private val paused = MutableStateFlow(false)

    /**
     * Plays [audio] until its last frame has been heard. [totalFrames] returns the sentence's
     * length once synthesis has finished, for [onFraction] progress reports. Cancelling drops
     * whatever is still buffered.
     */
    suspend fun play(audio: ReceiveChannel<PcmChunk>, totalFrames: () -> Long?, onFraction: (Float) -> Unit) {
        var start = -1L
        var finished = false
        var lastReport = -1f
        fun report() {
            val total = totalFrames() ?: return
            if (start < 0 || total <= 0) return
            val fraction = ((played() - start).toFloat() / total).coerceIn(0f, 0.999f)
            if (fraction - lastReport >= REPORT_STEP) {
                lastReport = fraction
                onFraction(fraction)
            }
        }
        try {
            for (chunk in audio) {
                val track = trackFor(chunk.sampleRate)
                if (start < 0) start = written
                var offset = 0
                while (offset < chunk.samples.size) {
                    val n = track.write(chunk.samples, offset, chunk.samples.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                    if (n < 0) throw TtsException(TtsException.Reason.INVALID_AUDIO, "Audio output failed ($n)")
                    offset += n
                    written += n
                    if (offset < chunk.samples.size) {
                        // The buffer is full: wait for some of it to play.
                        awaitPlaying()
                        delay(POLL_MS)
                        report()
                    }
                }
            }
            if (start < 0) return
            drain(written) { report() }
            finished = true
        } finally {
            // Skipped or stopped: what is still buffered belongs to the abandoned sentence.
            if (!finished) reset()
        }
    }

    /** Waits until everything up to [end] has played, nudging a track that will not start. */
    private suspend fun drain(end: Long, onTick: () -> Unit) {
        var last = played()
        var stalledMs = 0L
        while (played() < end) {
            if (awaitPlaying()) stalledMs = 0
            delay(POLL_MS)
            onTick()
            val now = played()
            stalledMs = if (now != last) 0 else stalledMs + POLL_MS
            last = now
            // Before Android 12 a stream track only starts once its buffer has been filled; a
            // short sentence (or one after a long wait for synthesis) may not fill it. Pad it with
            // silence, which plays after the sentence and so does not delay its end.
            if (stalledMs >= STALL_MS) {
                val track = track ?: return
                val silence = FloatArray(bufferFrames)
                val n = track.write(silence, 0, silence.size, AudioTrack.WRITE_NON_BLOCKING)
                if (n > 0) written += n
                stalledMs = 0
            }
        }
    }

    /** Suspends while paused instead of polling; true when it had to wait. */
    private suspend fun awaitPlaying(): Boolean {
        if (!paused.value) return false
        paused.first { !it }
        return true
    }

    private fun played(): Long = track?.playbackHeadPosition?.toLong()?.and(0xFFFF_FFFFL) ?: 0L

    private fun trackFor(rate: Int): AudioTrack {
        track?.let { if (sampleRate == rate) return it else reset() }
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minBytes = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        // A whole number of frames, or the builder rejects it (22050 Hz × 250 ms is not).
        val frames = maxOf(minBytes / BYTES_PER_FRAME + 1, rate * BUFFER_MS / 1000)
        val bytes = frames * BYTES_PER_FRAME
        val created = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bytes)
            .build()
        if (created.state != AudioTrack.STATE_INITIALIZED) {
            created.release()
            throw TtsException(TtsException.Reason.ENGINE_UNAVAILABLE, "Audio output unavailable")
        }
        bufferFrames = created.bufferSizeInFrames
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Start with the first few milliseconds instead of waiting for a full buffer.
            created.startThresholdInFrames = minOf(bufferFrames, rate * START_MS / 1000)
        }
        if (!paused.value) created.play()
        track = created
        sampleRate = rate
        written = 0
        return created
    }

    fun pause() {
        paused.value = true
        track?.pause()
    }

    fun resume() {
        paused.value = false
        track?.play()
    }

    /** Drops the track and anything buffered in it; the next sentence creates a new one. */
    private fun reset() {
        track?.let {
            it.pause()
            it.flush()
            it.release()
        }
        track = null
        written = 0
    }

    fun release() = reset()

    private companion object {
        const val BYTES_PER_FRAME = 4 // mono float
        const val BUFFER_MS = 250
        const val START_MS = 20
        const val POLL_MS = 40L
        const val STALL_MS = 400L
        const val REPORT_STEP = 0.05f
    }
}
