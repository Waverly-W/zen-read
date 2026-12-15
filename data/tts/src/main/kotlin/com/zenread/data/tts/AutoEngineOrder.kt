package com.zenread.data.tts

/**
 * The order auto mode tries engines in. Edge sounds best and needs no key, so it leads while
 * online; a downloaded offline voice beats the system engine, whose quality depends on the
 * phone. Edge stays last when offline, in case the network check was wrong. OpenAI is never
 * picked: it needs a key and may cost money.
 */
object AutoEngineOrder {
    fun order(online: Boolean, offlineVoiceInstalled: Boolean): List<TtsEngineType> = buildList {
        if (online) add(TtsEngineType.EDGE)
        if (offlineVoiceInstalled) add(TtsEngineType.OFFLINE)
        add(TtsEngineType.SYSTEM)
        if (!online) add(TtsEngineType.EDGE)
    }

    /** [candidates] of a running session once an offline voice is installed: it goes before the system engine. */
    fun withOfflineVoice(candidates: List<TtsEngineType>): List<TtsEngineType> {
        if (TtsEngineType.OFFLINE in candidates || TtsEngineType.SYSTEM !in candidates) return candidates
        return candidates.toMutableList().apply { add(indexOf(TtsEngineType.SYSTEM), TtsEngineType.OFFLINE) }
    }

    /**
     * The engine to hand over to after [failed]: the next one in [candidates] not [givenUp].
     * Null when nothing is left, and the session pauses with the error.
     */
    fun next(candidates: List<TtsEngineType>, failed: TtsEngineType, givenUp: Set<TtsEngineType>): TtsEngineType? =
        candidates.drop(candidates.indexOf(failed) + 1).firstOrNull { it != failed && it !in givenUp }

    /**
     * A failure the engine may recover from later in the session (the network came back), so
     * it is tried again at the next chapter. Anything else gives the engine up for the session.
     */
    fun transient(e: TtsException): Boolean = e.reason == TtsException.Reason.NETWORK
}
