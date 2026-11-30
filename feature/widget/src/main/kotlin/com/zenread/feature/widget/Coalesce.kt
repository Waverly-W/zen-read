package com.zenread.feature.widget

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Merges bursts of change sets into one set, emitted after [quietMs] without changes, but at least
 * every [maxWaitMs] while changes keep coming (so reading for an hour still updates the widgets
 * now and then). Items are kept in a shared set, not in the signal channel, so a timeout racing
 * with a new change never loses it: the change is in the batch being sent, or in the next one.
 */
internal fun <T> Flow<Set<T>>.coalesce(quietMs: Long, maxWaitMs: Long): Flow<Set<T>> = channelFlow {
    val pending = AtomicReference<Set<T>>(emptySet())
    val signal = Channel<Unit>(Channel.CONFLATED)
    launch {
        collect { items ->
            if (items.isNotEmpty()) {
                pending.getAndUpdate { it + items }
                signal.send(Unit)
            }
        }
        signal.close()
    }
    while (signal.receiveCatching().isSuccess) {
        withTimeoutOrNull(maxWaitMs) {
            // Keep waiting while changes arrive less than quietMs apart.
            while (withTimeoutOrNull(quietMs) { signal.receiveCatching() }?.isSuccess == true) Unit
        }
        val batch = pending.getAndSet(emptySet())
        if (batch.isNotEmpty()) send(batch)
    }
    pending.getAndSet(emptySet()).takeIf { it.isNotEmpty() }?.let { send(it) }
}
