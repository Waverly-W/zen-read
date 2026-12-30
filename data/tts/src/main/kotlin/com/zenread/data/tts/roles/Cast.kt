package com.zenread.data.tts.roles

import com.zenread.data.tts.TtsEngineType

/** A character of a book who speaks. */
data class CastMember(
    val name: String,
    val gender: SpeakerGender,
    /**
     * Counts the characters of one gender in the order they became known, -1 while the gender
     * is unknown. Never changes afterwards; the automatic voice follows from it.
     */
    val ordinal: Int,
    /** The first chapter the character speaks in, see [ParagraphFlow.section]. */
    val firstSection: Int,
    /**
     * A line of theirs has been read aloud. Lines are worked out ahead of the reading, and
     * nothing about a character may be shown before they turn up.
     */
    val heard: Boolean = false,
)

/** A voice the reader gave a character, for one engine. */
data class CastVoice(val name: String, val engine: TtsEngineType, val voice: String)

/** Keeps a book's cast consistent from one attribution to the next. Pure. */
object CastBook {
    /** Known names sent along with a request. */
    private const val MAX_KNOWN = 40
    private const val MAX_NAME = 40

    private val nobody = setOf("", "?", "？", "unknown", "none", "null", "narrator", "未知", "不明", "旁白", "无", "無")

    /** [name] as it is stored; null when it says that the speaker is not clear. */
    fun cleanName(name: String?): String? = name?.trim()?.take(MAX_NAME)?.takeUnless { it.lowercase() in nobody }

    /**
     * [members] with the [speakers] of new lines in chapter [section]. New ones go to the end.
     * A gender, once known, stays: changing it would change a voice the reader is used to.
     */
    fun merge(members: List<CastMember>, speakers: List<Speaker>, section: Int): List<CastMember> {
        val result = members.toMutableList()
        fun nextOrdinal(gender: SpeakerGender) =
            if (gender == SpeakerGender.UNKNOWN) -1 else (result.filter { it.gender == gender }.maxOfOrNull { it.ordinal } ?: -1) + 1
        for (speaker in speakers) {
            val index = result.indexOfFirst { it.name == speaker.name }
            if (index < 0) {
                result += CastMember(speaker.name, speaker.gender, nextOrdinal(speaker.gender), section)
                continue
            }
            val old = result[index]
            val gender = if (old.gender == SpeakerGender.UNKNOWN) speaker.gender else old.gender
            result[index] = old.copy(
                gender = gender,
                ordinal = if (gender == old.gender) old.ordinal else nextOrdinal(gender),
                firstSection = minOf(old.firstSection, section),
            )
        }
        return result
    }

    /** The names to send with text of chapter [section]: nobody who first speaks later on. */
    fun known(members: List<CastMember>, section: Int): List<Speaker> {
        val met = members.filter { it.firstSection <= section }
        // The main characters turn up early, the ones of this chapter are the latest.
        val picked = if (met.size <= MAX_KNOWN) met else met.take(MAX_KNOWN / 2) + met.takeLast(MAX_KNOWN / 2)
        return picked.map { Speaker(it.name, it.gender) }
    }

    /** Whom the reader may see while in chapter [section]: heard, and not only further on. */
    fun shown(members: List<CastMember>, section: Int): List<CastMember> =
        members.filter { it.heard && it.firstSection <= section }
}
