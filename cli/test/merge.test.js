import assert from 'node:assert/strict'
import { test } from 'node:test'
import { compare, merge } from '../src/sync/merge.js'
import { canonical, normalized, progressRecord, validated } from '../src/sync/record.js'

const rec = (over = {}) => ({ kind: 'progress', id: 'a'.repeat(64), updatedAt: 10, device: 'd1', deleted: false, data: { location: 'epubcfi(/6/2!/4/2/1:0)', progress: 0.5 }, ...over })

test('later clock wins', () => {
    assert.equal(compare(rec({ updatedAt: 11 }), rec()), 1)
    assert.equal(compare(rec(), rec({ updatedAt: 11 })), -1)
})

test('same clock: tombstone wins, equal content is equivalent, then device, then content', () => {
    assert.equal(compare(rec({ deleted: true, data: undefined }), rec()), 1)
    assert.equal(compare(rec({ device: 'zz' }), rec({ device: 'zz' })), 0)
    assert.equal(compare(rec({ device: 'd2', data: { location: 'x', progress: 0.1 } }), rec()), 1)
    assert.equal(compare(rec({ data: { location: 'b', progress: 0.1 } }), rec({ data: { location: 'a', progress: 0.1 } })), 1)
})

test('annotation tombstones beat newer live versions', () => {
    const live = { kind: 'annotation', id: 'u', updatedAt: 99, device: 'd', deleted: false, data: {} }
    const dead = { kind: 'annotation', id: 'u', updatedAt: 1, device: 'd', deleted: true }
    assert.equal(compare(dead, live), 1)
    assert.equal(compare(live, dead), -1)
})

test('merge is order independent', () => {
    const other = { location: 'epubcfi(/6/8!/4/2/1:0)', progress: 0.9 }
    const records = [rec({ updatedAt: 3 }), rec({ updatedAt: 9, device: 'b', data: other }), rec({ updatedAt: 9, device: 'a' })]
    const one = merge(records)
    const two = merge([...records].reverse())
    assert.deepEqual([...one.values()], [...two.values()])
    assert.equal(one.get(`progress/${'a'.repeat(64)}`).device, 'b')
})

test('canonical sorts keys at every level', () => {
    assert.equal(canonical({ b: 1, a: [{ d: 'x', c: null }] }), '{"a":[{"c":null,"d":"x"}],"b":1}')
})

test('normalizing known kinds drops unknown fields, fills defaults and omits nulls like the app', () => {
    const book = normalized({ kind: 'book', id: 'x', updatedAt: 1, device: '', deleted: false, data: { title: 'T', author: 'A', format: 'EPUB', createdAt: 5, extra: true } })
    assert.deepEqual(book.data, { title: 'T', author: 'A', format: 'EPUB', createdAt: 5 })
    assert.deepEqual(normalized({ kind: 'bookhidden', id: 'x', updatedAt: 1, data: {} }).data, { hidden: false })
    assert.deepEqual(normalized({ kind: 'bookgroup', id: 'x', updatedAt: 1, data: { group: null } }).data, {})
    assert.deepEqual(normalized({ kind: 'annotationtags', id: 'x', updatedAt: 1, data: { tags: ['b', 'a'] } }).data, { tags: ['a', 'b'] })
    // A failed typed decode keeps the data as it is.
    const odd = { kind: 'book', id: 'x', updatedAt: 1, data: { title: 3 } }
    assert.equal(normalized(odd), odd)
    // Unknown kinds pass through.
    const future = { kind: 'shelfcolor', id: 'x', updatedAt: 1, data: { color: 'red', more: 1 } }
    assert.equal(normalized(future), future)
})

test('validated rejects malformed records and fills defaults', () => {
    assert.equal(validated({ kind: '', id: 'x', updatedAt: 1, data: {} }), null)
    assert.equal(validated({ kind: 'book', id: 'a/b', updatedAt: 1, data: {} }), null)
    assert.equal(validated({ kind: 'book', id: 'x', updatedAt: 1.5, data: {} }), null)
    assert.equal(validated({ kind: 'book', id: 'x', updatedAt: 1 }), null)
    assert.deepEqual(validated({ kind: 'x', id: 'y', updatedAt: 1, deleted: true }), { kind: 'x', id: 'y', updatedAt: 1, device: '', deleted: true })
})

test('progress is rounded so it survives the app\'s Float round trip', () => {
    const r = progressRecord({ book: 'b', location: 'epubcfi(/6/4!/4/6/2/1:0)', progress: 0.774319283, updatedAt: 1, device: 'cli' })
    assert.equal(r.data.progress, 0.7743)
    assert.throws(() => progressRecord({ book: 'b', location: 'c', progress: 1.2, updatedAt: 1, device: 'cli' }))
    assert.throws(() => progressRecord({ book: 'b', location: '', progress: 0.2, updatedAt: 1, device: 'cli' }))
})
