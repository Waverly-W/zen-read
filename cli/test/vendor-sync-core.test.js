import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { cp, lstat, mkdir, mkdtemp, readFile, readdir, rm, symlink, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { test } from 'node:test'
import { fileURLToPath } from 'node:url'

const repo = fileURLToPath(new URL('../../', import.meta.url))
const inputs = ['LICENSE', 'package.json', 'src/errors.js', 'src/index.js', 'src/layout.js', 'src/merge.js', 'src/record.js']

async function fixture(t) {
    const root = await mkdtemp(path.join(os.tmpdir(), 'zenread-sync-vendor-'))
    t.after(() => rm(root, { recursive: true, force: true }))
    await mkdir(path.join(root, 'cli/scripts'), { recursive: true })
    await mkdir(path.join(root, 'cli/vendor/foliate'), { recursive: true })
    await cp(path.join(repo, 'packages/sync-core'), path.join(root, 'packages/sync-core'), { recursive: true })
    await cp(path.join(repo, 'cli/scripts/vendor-sync-core.mjs'), path.join(root, 'cli/scripts/vendor-sync-core.mjs'))
    await cp(path.join(repo, 'LICENSE'), path.join(root, 'LICENSE'))
    await writeFile(path.join(root, 'cli/vendor/foliate/sentinel'), 'do not change')
    return root
}

function run(root, success = true) {
    const result = spawnSync(process.execPath, [path.join(root, 'cli/scripts/vendor-sync-core.mjs')], {
        cwd: os.tmpdir(), encoding: 'utf8', timeout: 30000,
    })
    assert.ifError(result.error)
    if (success) assert.equal(result.status, 0, result.stderr)
    else assert.notEqual(result.status, 0, 'must fail, not silently retain an invalid core')
    return result
}

async function snapshot(root, rel = 'cli/vendor') {
    const out = {}
    async function visit(dir, prefix = '') {
        for (const name of (await readdir(dir)).sort()) {
            const entry = path.join(dir, name)
            const key = prefix + name
            const stat = await lstat(entry)
            if (stat.isDirectory()) await visit(entry, `${key}/`)
            else if (stat.isSymbolicLink()) out[key] = 'symlink'
            else out[key] = (await readFile(entry)).toString('base64')
        }
    }
    await visit(path.join(root, rel))
    return out
}

async function assertNoDebris(root) {
    assert.deepEqual((await readdir(path.join(root, 'cli/vendor'))).sort(), ['foliate', 'sync-core'])
}

test('copies the fixed inputs, GPL license and deterministic manifest; repeated runs work', async t => {
    const root = await fixture(t)
    run(root)
    const first = await snapshot(root)
    for (const rel of inputs) {
        assert.deepEqual(await readFile(path.join(root, 'cli/vendor/sync-core', rel)),
            await readFile(path.join(root, 'packages/sync-core', rel)))
    }
    const manifest = JSON.parse(await readFile(path.join(root, 'cli/vendor/sync-core/digest-manifest.json'), 'utf8'))
    assert.equal(manifest.version, 1)
    assert.deepEqual(Object.keys(manifest.files), inputs)
    assert.deepEqual(await readFile(path.join(root, 'cli/LICENSE')), await readFile(path.join(root, 'LICENSE')))
    run(root)
    assert.deepEqual(await snapshot(root), first)
    await assertNoDebris(root)
})

test('absent sources validate and preserve built-ins without rewriting them', async t => {
    const root = await fixture(t)
    run(root)
    await rm(path.join(root, 'packages'), { recursive: true })
    await rm(path.join(root, 'LICENSE'))
    const first = await snapshot(root)
    const manifest = path.join(root, 'cli/vendor/sync-core/digest-manifest.json')
    const before = await lstat(manifest)
    run(root)
    run(root)
    assert.deepEqual(await snapshot(root), first)
    assert.equal((await lstat(manifest)).mtimeMs, before.mtimeMs)
    await assertNoDebris(root)
})

test('partial source failure does not replace the old core or sibling vendor', async t => {
    const root = await fixture(t)
    run(root)
    const first = await snapshot(root)
    await rm(path.join(root, 'packages/sync-core/src/merge.js'))
    run(root, false)
    assert.deepEqual(await snapshot(root), first)
    await assertNoDebris(root)
})

for (const damaged of ['src/merge.js', 'package.json', 'LICENSE', 'digest-manifest.json']) {
    test(`absent sources fail closed on damaged ${damaged} without deleting anything`, async t => {
        const root = await fixture(t)
        run(root)
        await rm(path.join(root, 'packages'), { recursive: true })
        await rm(path.join(root, 'LICENSE'))
        const file = path.join(root, 'cli/vendor/sync-core', damaged)
        if (damaged === 'src/merge.js') await rm(file)
        else await writeFile(file, 'corrupted')
        const broken = await snapshot(root)
        run(root, false)
        assert.deepEqual(await snapshot(root), broken)
        await assertNoDebris(root)
    })
}

test('source and built-in symlinks are rejected without following or replacing them', async t => {
    const root = await fixture(t)
    run(root)
    const first = await snapshot(root)
    const source = path.join(root, 'packages/sync-core/src/record.js')
    await rm(source)
    await symlink(path.join(root, 'LICENSE'), source)
    run(root, false)
    assert.deepEqual(await snapshot(root), first)
    await rm(path.join(root, 'packages'), { recursive: true })
    const builtin = path.join(root, 'cli/vendor/sync-core/src/record.js')
    await rm(builtin)
    await symlink(path.join(root, 'LICENSE'), builtin)
    const broken = await snapshot(root)
    run(root, false)
    assert.deepEqual(await snapshot(root), broken)
})

test('missing or mismatched standalone CLI license fails without modifying vendor', async t => {
    const root = await fixture(t)
    run(root)
    await rm(path.join(root, 'packages'), { recursive: true })
    await rm(path.join(root, 'LICENSE'))
    const first = await snapshot(root)
    await rm(path.join(root, 'cli/LICENSE'))
    run(root, false)
    assert.deepEqual(await snapshot(root), first)
    await writeFile(path.join(root, 'cli/LICENSE'), 'not the GPL text')
    run(root, false)
    assert.deepEqual(await snapshot(root), first)
})
