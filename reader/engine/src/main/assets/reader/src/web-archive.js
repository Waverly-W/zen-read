// Zen Read Web-only archive boundary. Never resolves against the shell/network origin.
export const ARCHIVE_LIMITS = Object.freeze({ file: 100 * 1024 ** 2, expanded: 500 * 1024 ** 2,
  resource: 20 * 1024 ** 2, entries: 10000, ratio: 100 })
const fail = code => { throw new Error(code) }
export const checkAbort = signal => { if (signal?.aborted) throw new DOMException('Cancelled', 'AbortError') }
export function resolveArchivePath(raw, base = '') {
  if (typeof raw !== 'string' || raw.length > 16384 || /[\x00-\x1f\x7f\\?]/.test(raw) || raw !== raw.trim() ||
      /^(?:[a-z][a-z0-9+.-]*:|\/)/i.test(raw) || /%(?:2f|5c|25|00)/i.test(raw)) fail('INVALID_ARCHIVE_PATH')
  const path = raw.split('#', 1)[0]
  let decoded
  try { decoded = decodeURIComponent(path) } catch { fail('INVALID_ARCHIVE_PATH') }
  if (/[\x00-\x1f\x7f\\?#]/.test(decoded) || /^(?:[a-z][a-z0-9+.-]*:|\/)/i.test(decoded)) fail('INVALID_ARCHIVE_PATH')
  const parts = path ? base.split('/').slice(0, -1) : base.split('/')
  if (path) for (const part of decoded.split('/')) {
    if (!part || part === '.') continue
    if (part === '..') { if (!parts.length) fail('ARCHIVE_ESCAPE'); parts.pop() }
    else parts.push(part)
  }
  const result = parts.join('/')
  if (!result) fail('INVALID_ARCHIVE_PATH')
  return result
}
export function validateArchiveEntries(entries, fileSize) {
  const L = ARCHIVE_LIMITS
  if (!Number.isSafeInteger(fileSize) || fileSize <= 0 || fileSize > L.file || entries.length > L.entries) fail('ARCHIVE_LIMIT')
  let total = 0, compressed = 0
  const map = new Map()
  for (const entry of entries) {
    const { filename, uncompressedSize: size, compressedSize: zipped } = entry
    if (typeof filename !== 'string' || filename.includes('#') || filename.includes('%') ||
        filename.startsWith('/') || filename.split('/').some(p => p === '.' || p === '..') ||
        /[\x00-\x1f\x7f\\?]/.test(filename)) fail('INVALID_ARCHIVE_ENTRY')
    const name = entry.directory ? filename.replace(/\/$/, '') : filename
    // ZIP names are decoded by zip.js, not URL-encoded. Spaces are legitimate entry names.
    if (!name || name.split('/').some(p => !p) || /^[a-z][a-z0-9+.-]*:/i.test(name) || map.has(name)) fail('INVALID_ARCHIVE_ENTRY')
    if (![size, zipped].every(n => Number.isSafeInteger(n) && n >= 0) || size > L.resource ||
        size > Math.max(1, zipped) * L.ratio) fail('ARCHIVE_LIMIT')
    total += size; compressed += zipped
    if (total > L.expanded || total > fileSize * L.ratio || compressed > fileSize) fail('ARCHIVE_LIMIT')
    map.set(name, entry)
  }
  return map
}
export async function createArchive(file, { signal, workerFactory } = {}) {
  checkAbort(signal)
  if (!(file instanceof File) || !/\.epub$/i.test(file.name) ||
      !['', 'application/epub+zip'].includes(file.type) || file.size <= 0 || file.size > ARCHIVE_LIMITS.file) fail('INVALID_EPUB_FILE')
  const signature = new Uint8Array(await file.slice(0, 4).arrayBuffer())
  if (signature.join(',') !== '80,75,3,4') fail('INVALID_EPUB_ZIP')
  const worker = workerFactory ? workerFactory() : new Worker(new URL('./web-archive-worker.js', import.meta.url), { type: 'module' })
  const pending = new Map()
  let nextId = 0, closed = false
  const dispose = () => {
    if (closed) return
    closed = true
    signal?.removeEventListener('abort', dispose)
    worker.terminate()
    for (const { reject } of pending.values()) reject(new DOMException('Cancelled', 'AbortError'))
    pending.clear()
  }
  signal?.addEventListener('abort', dispose, { once: true })
  worker.onmessage = ({ data }) => {
    if (closed || !data || !Number.isSafeInteger(data.id)) return
    const request = pending.get(data.id)
    if (!request) return
    pending.delete(data.id)
    if (data.ok) request.resolve(data.value)
    else { request.reject(new Error(data.code === 'ARCHIVE_LIMIT' ? 'ARCHIVE_LIMIT' : 'ARCHIVE_READ_FAILED')); dispose() }
  }
  worker.onerror = () => {
    for (const { reject } of pending.values()) reject(new Error('ARCHIVE_WORKER_FAILED'))
    pending.clear(); dispose()
  }
  const rpc = (type, payload) => new Promise((resolve, reject) => {
    if (closed || signal?.aborted) { reject(new DOMException('Cancelled', 'AbortError')); return }
    const id = ++nextId
    pending.set(id, { resolve, reject })
    worker.postMessage({ id, type, ...payload })
  })
  try {
    const list = await rpc('open', { file })
    const entries = validateArchiveEntries(list, file.size)
    const get = async name => {
      checkAbort(signal)
      if (!entries.has(name) || entries.get(name).directory) return null
      const blob = await rpc('get', { name })
      if (!(blob instanceof Blob) || blob.size > ARCHIVE_LIMITS.resource) fail('ARCHIVE_READ_FAILED')
      return blob
    }
    return { entries, has: name => entries.has(name) && !entries.get(name).directory, get,
      loadBlob: get, loadText: async name => (await get(name))?.text() ?? null,
      getSize: name => entries.get(name)?.uncompressedSize ?? 0, destroy: dispose }
  } catch (error) { dispose(); throw error }
}
