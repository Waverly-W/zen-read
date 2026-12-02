// Per-account circuit breaker, after data/sync `WebDavRequestPolicy.kt`.
//
// - After HTTP 429/503 no request is sent until the cooldown ends: Retry-After when given,
//   otherwise exponential backoff (60 s base, 300 s for Jianguoyun, capped at 30 min).
// - Jianguoyun's free tier allows 600 requests per 30 minutes per account; we keep a local
//   budget of 480 to leave room for other devices.
// - Requests are never replayed automatically.
//
// Unlike the app, a CLI process is short-lived, so the cooldown is persisted through
// `state` ({load(), save(value)}) and survives to the next run.
import { rateLimited } from '../sync/errors.js'

export const WINDOW_MS = 30 * 60_000
const MAX_BACKOFF_MS = 30 * 60_000
const MAX_RETRY_AFTER_MS = 7 * 24 * 3600_000

export function isJianguoyun(url) {
    const host = new URL(url).hostname.toLowerCase().replace(/\.$/, '')
    return host === 'jianguoyun.com' || host.endsWith('.jianguoyun.com')
}

export class RequestPolicy {
    #requests = []
    #blockedUntil = 0
    #lastBusy = 0
    #failures = 0

    constructor({ jianguoyun = false, now = Date.now, requestLimit = 480, state = null } = {}) {
        this.jianguoyun = jianguoyun
        this.now = now
        this.requestLimit = requestLimit
        this.state = state
        const saved = state?.load() ?? {}
        this.#blockedUntil = Number(saved.blockedUntil) || 0
        this.#lastBusy = Number(saved.lastBusy) || 0
        this.#failures = Number(saved.failures) || 0
    }

    beforeRequest() {
        const time = this.now()
        if (this.#blockedUntil > time) throw rateLimited(this.#blockedUntil - time)
        if (!this.jianguoyun) return
        while (this.#requests.length && this.#requests[0] <= time - WINDOW_MS) this.#requests.shift()
        if (this.#requests.length >= this.requestLimit) throw rateLimited(this.#requests[0] + WINDOW_MS - time)
        this.#requests.push(time)
    }

    observe(status, retryAfter) {
        if (status !== 429 && status !== 503) return
        const time = this.now()
        if (time - this.#lastBusy > WINDOW_MS) this.#failures = 0
        // Concurrent failures from one burst count once.
        if (this.#blockedUntil <= time) this.#failures++
        this.#lastBusy = time
        const base = this.jianguoyun ? 300_000 : 60_000
        let until = time + Math.min(base * 2 ** Math.min(Math.max(this.#failures - 1, 0), 5), MAX_BACKOFF_MS)
        const hinted = parseRetryAfter(retryAfter, time)
        if (hinted !== null && hinted > until) until = hinted
        if (until > this.#blockedUntil) this.#blockedUntil = until
        this.state?.save({ blockedUntil: this.#blockedUntil, lastBusy: this.#lastBusy, failures: this.#failures })
    }

    cooldownRemaining() {
        return Math.max(0, this.#blockedUntil - this.now())
    }
}

function parseRetryAfter(value, time) {
    const text = (value ?? '').trim()
    if (!text) return null
    if (/^-?\d+$/.test(text)) {
        const seconds = Number(text)
        return seconds < 0 ? null : time + Math.min(seconds * 1000, MAX_RETRY_AFTER_MS)
    }
    const date = Date.parse(text)
    return Number.isNaN(date) ? null : Math.min(date, time + MAX_RETRY_AFTER_MS)
}
