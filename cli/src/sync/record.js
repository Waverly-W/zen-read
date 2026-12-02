// Synced rows, after data/sync `SyncRecord.kt`. Remote format: ARCHITECTURE.md §5.2.
//
// A record is {kind, id, updatedAt, device, deleted, data?}. Records of kinds this version
// does not know (from a newer app) are kept and merged like any other, never interpreted.

export const RecordKind = Object.freeze({
    /** id = SHA-256 of the book file; data = {title, author, format, createdAt}. */
    BOOK: 'book',
    /** id = SHA-256 of the book file; data = {location (point CFI), progress (0–1)}. Never a tombstone. */
    PROGRESS: 'progress',
    ANNOTATION: 'annotation',
    GROUP: 'group',
    /** id = SHA-256 of the book file; data = {group?}. */
    BOOK_GROUP: 'bookgroup',
    /** id = SHA-256 of the book file; data = {hidden}: on the private shelf. */
    BOOK_HIDDEN: 'bookhidden',
    ANNOTATION_TAGS: 'annotationtags',
    /** id = group UUID; data = {parent?}: the folder the group sits in (app 0.10). */
    GROUP_PARENT: 'groupparent',
})

export const recordKey = record => `${record.kind}/${record.id}`

// Field specs of the typed data classes, in declaration order. Kotlin decodes with
// `ignoreUnknownKeys` and re-encodes with `encodeDefaults` / `explicitNulls = false`, so
// normalizing drops unknown fields, fills defaults and omits nulls. A missing required field
// or a wrong type means the Kotlin decode fails, and the data is then kept as it is.
const REQUIRED = Symbol('required')
const string = def => ({ check: v => typeof v === 'string', def })
const nullableString = { check: v => typeof v === 'string', def: null, nullable: true }
const long = def => ({ check: v => Number.isInteger(v), def })
const float = def => ({ check: v => typeof v === 'number' && Number.isFinite(v), def })
const bool = def => ({ check: v => typeof v === 'boolean', def })
const strings = { check: v => Array.isArray(v) && v.every(x => typeof x === 'string'), def: [] }

const SCHEMAS = {
    [RecordKind.BOOK]: { title: string(REQUIRED), author: string(REQUIRED), format: string(REQUIRED), createdAt: long(REQUIRED) },
    [RecordKind.PROGRESS]: { location: string(REQUIRED), progress: float(REQUIRED) },
    [RecordKind.ANNOTATION]: {
        book: string(REQUIRED), type: string(REQUIRED), cfi: string(REQUIRED), text: string(REQUIRED),
        chapter: string(REQUIRED), color: string(REQUIRED), note: nullableString, position: float(REQUIRED),
        createdAt: long(REQUIRED),
    },
    [RecordKind.GROUP]: { name: string(REQUIRED), createdAt: long(REQUIRED) },
    [RecordKind.BOOK_GROUP]: { group: nullableString },
    [RecordKind.BOOK_HIDDEN]: { hidden: bool(false) },
    [RecordKind.ANNOTATION_TAGS]: { tags: strings },
    [RecordKind.GROUP_PARENT]: { parent: nullableString },
}

const isPlainObject = v => v !== null && typeof v === 'object' && !Array.isArray(v)

function typed(kind, data) {
    const schema = SCHEMAS[kind]
    if (!schema) return data
    const out = {}
    for (const [field, spec] of Object.entries(schema)) {
        let value = data[field]
        if (value === undefined) {
            if (spec.def === REQUIRED) return null
            value = spec.def
        } else if (value === null) {
            if (!spec.nullable) return null
        } else if (!spec.check(value)) {
            return null
        }
        if (value === null) continue // explicitNulls = false
        out[field] = Array.isArray(value) ? [...value] : value
    }
    if (kind === RecordKind.ANNOTATION_TAGS) out.tags.sort(naturalOrder)
    return out
}

// Kotlin `sorted()` on strings: UTF-16 code unit order, which is what `<` does in JS.
const naturalOrder = (a, b) => (a < b ? -1 : a > b ? 1 : 0)

/** Re-encodes the data of known kinds through their typed form, so equal content compares equal. */
export function normalized(record) {
    if (!record.data) return record
    const data = typed(record.kind, record.data)
    if (data === null || canonical(data) === canonical(record.data)) return record
    return { ...record, data }
}

/** Deterministic JSON text with object keys sorted, for tie-breaks and content comparison. */
export function canonical(value) {
    if (Array.isArray(value)) return `[${value.map(canonical).join(',')}]`
    if (isPlainObject(value)) {
        return `{${Object.keys(value).sort(naturalOrder).map(k => `${JSON.stringify(k)}:${canonical(value[k])}`).join(',')}}`
    }
    return JSON.stringify(value)
}

/**
 * A record read from the cloud, checked and normalized; null when malformed. Same limits as
 * `SegmentLog.validated` in the app.
 */
export function validated(raw) {
    if (!isPlainObject(raw)) return null
    const { kind, id, updatedAt } = raw
    const device = raw.device ?? ''
    const deleted = raw.deleted ?? false
    const data = raw.data ?? null
    const valid = typeof kind === 'string' && kind.length > 0 && kind.length <= 32 &&
        typeof id === 'string' && id.length > 0 && id.length <= 128 &&
        ![...id].some(c => c.charCodeAt(0) < 0x20 || c === '/' || c === '\\') &&
        Number.isInteger(updatedAt) && typeof device === 'string' && typeof deleted === 'boolean' &&
        (data === null || isPlainObject(data)) && (deleted || data !== null)
    if (!valid) return null
    const record = { kind, id, updatedAt, device, deleted }
    if (data !== null) record.data = data
    return normalized(record)
}

/** The record as the app encodes it (`encodeDefaults = true`, `explicitNulls = false`). */
export function encodable(record) {
    const out = { kind: record.kind, id: record.id, updatedAt: record.updatedAt, device: record.device ?? '', deleted: record.deleted ?? false }
    if (record.data) out.data = record.data
    return out
}

/**
 * Reading progress as the app stores it: a point CFI and a fraction. The fraction is rounded
 * to 4 decimals so it survives the app's Float round trip unchanged.
 */
export function progressRecord({ book, location, progress, updatedAt, device }) {
    if (typeof location !== 'string' || !location) throw new TypeError('location must be a CFI')
    if (!(progress >= 0 && progress <= 1)) throw new RangeError('progress must be between 0 and 1')
    return {
        kind: RecordKind.PROGRESS,
        id: book,
        updatedAt,
        device,
        deleted: false,
        data: { location, progress: Math.round(progress * 10000) / 10000 },
    }
}
