import assert from 'node:assert/strict'

export function runSyncCoreVectors(core) {
    const { normalized, canonical, validated, encodable, progressRecord, compare, merge } = core
    const row = (over = {}) => ({ kind: 'progress', id: 'book', updatedAt: 10, device: 'a', deleted: false, data: { location: 'cfi', progress: 0.5 }, ...over })
    assert.equal(core.recordKey(row()), 'progress/book')
    assert.deepEqual(normalized(row({ kind: 'book', data: { title: 'T', author: 'A', format: 'EPUB', createdAt: 1, extra: true } })).data,
        { title: 'T', author: 'A', format: 'EPUB', createdAt: 1 })
    assert.deepEqual(normalized(row({ kind: 'bookhidden', data: {} })).data, { hidden: false })
    assert.deepEqual(normalized(row({ kind: 'bookgroup', data: { group: null } })).data, {})
    assert.deepEqual(normalized(row({ kind: 'groupparent', data: { parent: null } })).data, {})
    assert.deepEqual(normalized(row({ kind: 'annotationtags', data: { tags: ['b', 'a', 'a', '😀', '\ue000'] } })).data,
        { tags: ['a', 'a', 'b', '😀', '\ue000'] })
    for (const data of [{ title: 3 }, { title: 'T', author: 'A', format: 'EPUB', createdAt: '1' }]) {
        const odd = row({ kind: 'book', data })
        assert.equal(normalized(odd), odd)
    }
    assert.equal(canonical({ b: 1, a: [{ d: 'x', c: null }] }), '{"a":[{"c":null,"d":"x"}],"b":1}')
    assert.equal(canonical({ '\ue000': 1, '😀': 2 }), '{"😀":2,"\ue000":1}')
    assert.equal(canonical([2, 1]), '[2,1]')
    const future = row({ kind: 'futurekind', data: { extension: { z: [2, 1], a: true }, nullable: null } })
    assert.equal(normalized(future), future)
    assert.deepEqual(encodable(validated(future)), future)
    assert.deepEqual([...merge([future]).values()], [future])
    assert.deepEqual(validated({ kind: 'futurekind', id: 'x', updatedAt: 1, deleted: true }),
        { kind: 'futurekind', id: 'x', updatedAt: 1, deleted: true, device: '' })
    for (const bad of [row({ kind: '' }), row({ id: 'a/b' }), row({ updatedAt: 1.5 }), row({ data: [] }), row({ data: null })]) {
        assert.equal(validated(bad), null)
    }
    // Retain the existing decoder's permissive typed-data fallback, not a new schema policy.
    assert.deepEqual(validated(row({ kind: 'book', data: { title: 3 } })).data, { title: 3 })
    for (const [input, expected] of [[0, 0], [1, 1], [0.774319283, 0.7743], [0.123449, 0.1234], [0.123451, 0.1235]]) {
        const args = { book: 'book', location: 'epubcfi(/6/4!/4/2/1:0)', progress: input, updatedAt: 1, device: 'cli' }
        const first = progressRecord(args)
        assert.equal(first.data.progress, expected)
        assert.deepEqual(progressRecord({ ...args, progress: Math.fround(first.data.progress) }), first)
    }
    assert.throws(() => progressRecord({ location: '', progress: 0.5 }), TypeError)
    assert.throws(() => progressRecord({ location: 'cfi', progress: 1.1 }), RangeError)
    assert.equal(compare(row({ updatedAt: 11 }), row()), 1)
    assert.equal(compare(row(), row({ updatedAt: 11 })), -1)
    const dead = row({ deleted: true, data: undefined })
    assert.equal(compare(dead, row()), 1)
    assert.equal(compare(row({ device: 'z' }), row()), 0)
    assert.equal(compare(row({ device: 'b', data: { location: 'different', progress: 0.5 } }), row()), 1)
    assert.equal(compare(row({ data: { location: 'z', progress: 0.5 } }), row()), 1)
    assert.equal(compare(row({ kind: 'annotation', deleted: true, updatedAt: 1 }), row({ kind: 'annotation', updatedAt: 99 })), 1)
    assert.equal(compare(row({ deleted: true, updatedAt: 1 }), row({ updatedAt: 99 })), -1)
    assert.equal(compare(dead, row({ deleted: true, data: { ignored: true }, device: 'z' })), 0)
    assert.throws(() => compare(row(), row({ id: 'another' })))
    const records = [row({ updatedAt: 1 }), row({ updatedAt: 20 }), row({ updatedAt: 15 })]
    assert.deepEqual([...merge(records)], [...merge([...records].reverse())])
    const into = new Map()
    assert.equal(merge(records, into), into)
    assert.equal(into.get('progress/book').updatedAt, 20)
    const hash = 'a'.repeat(64)
    assert.equal(core.bookPath(hash, 'epub'), `ZenRead/v1/books/${hash}.epub`)
    assert.equal(core.segmentDigest(`${hash}.json`), hash)
    assert.equal(core.segmentDigest('../bad.json'), null)
}

export async function assertCliIdentity(packageRoot) {
    const index = await import(new URL('vendor/sync-core/src/index.js', packageRoot))
    for (const name of ['record', 'merge', 'layout', 'errors']) {
        const entry = await import(new URL(`src/sync/${name}.js`, packageRoot))
        const vendor = await import(new URL(`vendor/sync-core/src/${name}.js`, packageRoot))
        assert.deepEqual(Object.keys(entry), Object.keys(vendor))
        for (const key of Object.keys(entry)) {
            assert.equal(entry[key], vendor[key], `${name}.${key} shares vendor identity`)
            assert.equal(entry[key], index[key], `${name}.${key} shares index identity`)
        }
    }
    const errors = await import(new URL('src/sync/errors.js', packageRoot))
    const layout = await import(new URL('src/sync/layout.js', packageRoot))
    const cause = new Error('test cause')
    const all = [new errors.SyncError('network', 'test', { cause }), errors.configError('test'), errors.protocolError('test'),
        errors.incompatibleError('test'), errors.unauthorized(), errors.rateLimited(100),
        ...[401, 403, 404, 500].map(status => errors.httpError(status, 'test'))]
    for (const error of all) {
        assert.ok(error instanceof errors.SyncError)
        assert.ok(error instanceof index.SyncError)
        assert.equal(error.name, 'SyncError')
    }
    assert.equal(all[0].cause, cause)
    assert.throws(() => layout.bookPath('bad', 'epub'), error => error instanceof errors.SyncError && error.kind === 'protocol')
    runSyncCoreVectors(index)
}
