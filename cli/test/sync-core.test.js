import assert from 'node:assert/strict'
import { test } from 'node:test'
import * as source from '../../packages/sync-core/src/index.js'
import * as cliRecord from '../src/sync/record.js'
import * as cliMerge from '../src/sync/merge.js'
import * as cliLayout from '../src/sync/layout.js'
import * as cliErrors from '../src/sync/errors.js'
import { assertCliIdentity, runSyncCoreVectors } from './sync-core-vectors.js'

test('root source and CLI run the same frozen sync vectors', () => {
    const cli = { ...cliRecord, ...cliMerge, ...cliLayout, ...cliErrors }
    assert.deepEqual(Object.keys(source).sort(), Object.keys(cli).sort())
    runSyncCoreVectors(source)
    runSyncCoreVectors(cli)
    const raw = { kind: 'annotationtags', id: 'x', updatedAt: 1, data: { tags: ['b', 'a'] } }
    assert.deepEqual(source.encodable(source.validated(raw)), cli.encodable(cli.validated(raw)))
})

test('CLI entrypoints, vendor modules and index share functions and SyncError', async () => {
    await assertCliIdentity(new URL('../', import.meta.url))
})
