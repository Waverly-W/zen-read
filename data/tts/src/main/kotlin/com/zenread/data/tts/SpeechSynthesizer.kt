package com.zenread.data.tts

/** An engine that turns text into an encoded audio clip (MP3 online, WAV offline). */
interface SpeechSynthesizer {
    val type: TtsEngineType

    /** Returns encoded audio. Throws [TtsException] for failures worth showing to the user. */
    suspend fun synthesize(text: String, voice: String?, rate: Float, pitch: Float): ByteArray

    suspend fun voices(): List<TtsVoice>

    /** The playback session using this synthesizer ended; drop anything expensive it holds. */
    fun sessionEnded() = Unit
}
