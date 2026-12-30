package com.zenread.data.tts.roles

import kotlinx.coroutines.flow.Flow

enum class SpeakerGender { FEMALE, MALE, UNKNOWN }

/** Someone who speaks in a book, as named in the text. */
data class Speaker(val name: String, val gender: SpeakerGender)

/** A stretch of a book whose lines of dialogue need a speaker. */
data class AttributionRequest(
    val title: String,
    val author: String,
    /** The text just before [text], for who is talking to whom. */
    val before: String,
    val text: String,
    /** The lines of dialogue in [text], in order, as `[start, end)` offsets. */
    val lines: List<TextRange>,
    /** Speakers met up to here, so the same person keeps the same name. */
    val known: List<Speaker>,
)

data class TextRange(val start: Int, val end: Int)

/** [speakers] has the name for each line of the request, null where it is unclear. */
data class AttributionReply(val speakers: List<String?>, val cast: List<Speaker>)

/** [permanent] failures (no provider, a rejected key) are not worth trying again this session. */
class AttributionException(val permanent: Boolean, message: String) : Exception(message)

/**
 * Works out who says what. Implemented by `data:ai` with the reader's own AI provider, so this
 * module does not know about AI; every request sends book text there and may cost money.
 */
interface DialogueAttributor {
    /** Whether a provider is set up. */
    val available: Flow<Boolean>

    /** Throws [AttributionException] when it does not work out. */
    suspend fun attribute(request: AttributionRequest): AttributionReply
}
