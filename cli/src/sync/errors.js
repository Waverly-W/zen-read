// Failures of the sync layer, after data/sync `SyncException.kt`.
// Messages never contain credentials, signatures or Authorization headers.

export class SyncError extends Error {
    /**
     * @param {'config'|'unauthorized'|'forbidden'|'notFound'|'rateLimited'|'http'|'protocol'|'incompatible'|'network'} kind
     * @param {string} message
     * @param {{status?: number, retryAfterMs?: number, cause?: unknown}} [extra]
     */
    constructor(kind, message, extra = {}) {
        super(message, extra.cause === undefined ? undefined : { cause: extra.cause })
        this.name = 'SyncError'
        this.kind = kind
        this.status = extra.status
        this.retryAfterMs = extra.retryAfterMs
    }
}

export const configError = message => new SyncError('config', message)
export const protocolError = message => new SyncError('protocol', message)
export const incompatibleError = message => new SyncError('incompatible', message)
export const unauthorized = () => new SyncError('unauthorized', 'Wrong user name or password', { status: 401 })
export const rateLimited = retryAfterMs =>
    new SyncError('rateLimited', 'The server asked us to slow down', { status: 503, retryAfterMs })

export function httpError(status, detail) {
    switch (status) {
        case 401: return unauthorized()
        case 403: return new SyncError('forbidden', detail, { status })
        case 404: return new SyncError('notFound', detail, { status })
        default: return new SyncError('http', detail, { status })
    }
}
