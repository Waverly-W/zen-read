// Zen Read Web-only extraction worker; the bundled zip implementation is unchanged.
import { configure, ZipReader, BlobReader } from './vendor/zip.js'
import { ARCHIVE_LIMITS, validateArchiveEntries } from './web-archive.js'
configure({ useWebWorkers: false })
let reader, entries, closing = false, emitted = 0
const cached = new Map()
const abort = new AbortController()
const metadata = entry => ({ filename: entry.filename, directory: entry.directory,
  compressedSize: entry.compressedSize, uncompressedSize: entry.uncompressedSize })
async function execute(message) {
  if (closing) throw new Error('ARCHIVE_CLOSED')
  if (message.type === 'open') {
    if (reader || !(message.file instanceof File) || message.file.size > ARCHIVE_LIMITS.file) throw new Error('INVALID_EPUB_FILE')
    reader = new ZipReader(new BlobReader(message.file))
    const list = []
    for await (const entry of reader.getEntriesGenerator({ signal: abort.signal })) {
      if (list.length >= ARCHIVE_LIMITS.entries) throw new Error('ARCHIVE_LIMIT')
      list.push(entry)
    }
    entries = validateArchiveEntries(list, message.file.size)
    return list.map(metadata)
  }
  if (message.type === 'get') {
    const entry = entries?.get(message.name)
    if (!entry || entry.directory) throw new Error('MISSING_ARCHIVE_ENTRY')
    if (cached.has(message.name)) return cached.get(message.name)
    const work = (async () => {
      const chunks = []
      let size = 0
      await entry.getData(new WritableStream({
        write(chunk) {
          if (closing || abort.signal.aborted) throw new DOMException('Cancelled', 'AbortError')
          size += chunk.byteLength; emitted += chunk.byteLength
          if (size > entry.uncompressedSize || size > ARCHIVE_LIMITS.resource ||
              size > Math.max(1, entry.compressedSize) * ARCHIVE_LIMITS.ratio || emitted > ARCHIVE_LIMITS.expanded)
            throw new Error('ARCHIVE_LIMIT')
          chunks.push(chunk.slice())
        },
      }), { signal: abort.signal, checkSignature: true })
      if (size !== entry.uncompressedSize) throw new Error('ARCHIVE_SIZE_MISMATCH')
      return new Blob(chunks)
    })()
    cached.set(message.name, work)
    return work
  }
  throw new Error('UNSUPPORTED_ARCHIVE_COMMAND')
}
self.onmessage = async ({ data }) => {
  if (!data || !Number.isSafeInteger(data.id) || data.id <= 0) return
  if (data.type === 'close') {
    closing = true; abort.abort(); cached.clear(); await reader?.close(); self.close(); return
  }
  try { self.postMessage({ id: data.id, ok: true, value: await execute(data) }) }
  catch (error) {
    self.postMessage({ id: data.id, ok: false, code: error.message === 'ARCHIVE_LIMIT' ? 'ARCHIVE_LIMIT' : 'ARCHIVE_READ_FAILED' })
    closing = true; abort.abort(); cached.clear(); await reader?.close(); self.close()
  }
}
