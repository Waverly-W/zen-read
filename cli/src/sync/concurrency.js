// Bounded concurrency for cloud requests.

/**
 * Runs `task(item, index)` for every item, at most `limit` at a time, starting them in order.
 * `consume(result, index)` sees the results in item order, as soon as all earlier ones are in.
 * After the first failure no further task starts (so a rate-limit cooldown stops the run);
 * the tasks already running are awaited, then the first error is thrown.
 */
export async function forEachConcurrent(items, limit, task, consume = () => {}) {
    const results = new Array(items.length)
    const ready = new Array(items.length).fill(false)
    let next = 0
    let consumed = 0
    let failure = null
    const worker = async () => {
        while (failure === null && next < items.length) {
            const index = next++
            try {
                results[index] = await task(items[index], index)
                ready[index] = true
                while (failure === null && consumed < items.length && ready[consumed]) {
                    const value = results[consumed]
                    results[consumed] = undefined
                    consume(value, consumed++)
                }
            } catch (e) {
                failure ??= { error: e }
            }
        }
    }
    await Promise.all(Array.from({ length: Math.min(limit, items.length) }, worker))
    if (failure) throw failure.error
}
