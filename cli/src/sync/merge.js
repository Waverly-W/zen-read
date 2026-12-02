// Conflict resolution, after data/sync `SyncMerge.kt`: last writer wins per row, with a total,
// deterministic order so every device picks the same winner. First difference decides:
// 1. Annotations: a tombstone beats any live version.
// 2. Larger updatedAt.
// 3. Tombstone over live (same clock).
// 4. Identical content → equivalent.
// 5. Larger device id, then larger canonical content.
import { RecordKind, canonical, recordKey } from './record.js'

const sign = x => (x > 0 ? 1 : x < 0 ? -1 : 0)
const compareStrings = (a, b) => (a < b ? -1 : a > b ? 1 : 0)

/** Positive if `a` wins, negative if `b` wins, 0 if equivalent. */
export function compare(a, b) {
    if (recordKey(a) !== recordKey(b)) throw new Error('Comparing different rows')
    const aDeleted = !!a.deleted
    const bDeleted = !!b.deleted
    if (a.kind === RecordKind.ANNOTATION && aDeleted !== bDeleted) return aDeleted ? 1 : -1
    if (a.updatedAt !== b.updatedAt) return sign(a.updatedAt - b.updatedAt)
    if (aDeleted !== bDeleted) return aDeleted ? 1 : -1
    const aData = a.data ? canonical(a.data) : ''
    const bData = b.data ? canonical(b.data) : ''
    if (aDeleted || aData === bData) return 0
    const byDevice = compareStrings(a.device ?? '', b.device ?? '')
    if (byDevice !== 0) return byDevice
    return compareStrings(aData, bData)
}

/** Union of `records` into the map `into` (key → record), keeping the winner per key. */
export function merge(records, into = new Map()) {
    for (const record of records) {
        const key = recordKey(record)
        const previous = into.get(key)
        if (!previous || compare(record, previous) > 0) into.set(key, record)
    }
    return into
}
