// Explicit integration gate: packs the real CLI and installs dependencies only in a temp tree.
// Not imported by npm test. Run only with the integration owner's installation authorization.
import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { cp, mkdir, mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const repo = fileURLToPath(new URL('../../', import.meta.url))
const temp = await mkdtemp(path.join(os.tmpdir(), 'zenread-sync-pack-'))
const env = { ...process.env, HOME: path.join(temp, 'home'), USERPROFILE: path.join(temp, 'home'),
    XDG_CONFIG_HOME: path.join(temp, 'config'), XDG_DATA_HOME: path.join(temp, 'data'),
    XDG_CACHE_HOME: path.join(temp, 'cache'), ZENREAD_HOME: path.join(temp, 'zenread'),
    npm_config_cache: path.join(temp, 'npm-cache'), npm_config_prefix: path.join(temp, 'npm-prefix') }
delete env.NODE_PATH
delete env.NODE_OPTIONS
delete env.ZENREAD_PASSWORD
delete env.ZENREAD_UPDATE_FIXTURES
await mkdir(env.HOME, { recursive: true })
console.log(`pack-sync-core evidence/temp: ${temp}`)

function run(command, args, cwd, success = true) {
    console.log(`> ${command} ${args.join(' ')} (cwd=${cwd})`)
    const result = spawnSync(command, args, { cwd, env, encoding: 'utf8', timeout: 300000, maxBuffer: 16 * 1024 * 1024 })
    if (result.stdout) process.stdout.write(result.stdout)
    if (result.stderr) process.stderr.write(result.stderr)
    assert.ifError(result.error)
    if (success) assert.equal(result.status, 0, `${command} failed`)
    else assert.notEqual(result.status, 0, `${command} unexpectedly accepted broken vendor`)
    return result.stdout
}

async function pack(cwd, destination, args = []) {
    await mkdir(destination, { recursive: true })
    run('npm', ['pack', ...args, '--pack-destination', destination], cwd)
    const archives = (await readdir(destination)).filter(name => name.endsWith('.tgz'))
    assert.equal(archives.length, 1)
    return path.join(destination, archives[0])
}

async function vendorBytes(pkg) {
    const root = path.join(pkg, 'vendor')
    const out = {}
    async function visit(dir, prefix = '') {
        for (const item of (await readdir(dir, { withFileTypes: true })).sort((a, b) => a.name.localeCompare(b.name))) {
            const name = prefix + item.name
            if (item.isDirectory()) await visit(path.join(dir, item.name), `${name}/`)
            else out[name] = (await readFile(path.join(dir, item.name))).toString('base64')
        }
    }
    await visit(root)
    return out
}

// Retain this temp directory on success or failure for the integration owner's evidence review.
const archive = await pack(repo, path.join(temp, 'initial-pack'), ['./cli'])
const entries = run('tar', ['-tzf', archive], temp).trim().split('\n')
assert.ok(entries.every(name => name.startsWith('package/') && !name.split('/').includes('..')))
for (const rel of ['scripts/vendor-foliate.mjs', 'scripts/vendor-sync-core.mjs', 'LICENSE',
    'vendor/sync-core/package.json', 'vendor/sync-core/LICENSE', 'vendor/sync-core/digest-manifest.json',
    ...['index', 'record', 'merge', 'layout', 'errors'].map(name => `vendor/sync-core/src/${name}.js`)]) {
    assert.ok(entries.includes(`package/${rel}`), `tarball must include ${rel}`)
}
const extracted = path.join(temp, 'extracted')
await mkdir(extracted)
run('tar', ['-xzf', archive, '-C', extracted], temp)
const pkg = path.join(extracted, 'package')
const before = await vendorBytes(pkg)
// Third-party lifecycle scripts are intentionally disabled. Only the two reviewed hooks run below.
run('npm', ['install', '--ignore-scripts', '--omit=dev', '--no-audit', '--no-fund'], pkg)
await cp(new URL('./sync-core-vectors.js', import.meta.url), path.join(temp, 'vectors.mjs'))
await writeFile(path.join(temp, 'pure.mjs'), `import { pathToFileURL } from 'node:url'\nimport { assertCliIdentity } from './vectors.mjs'\nawait assertCliIdentity(pathToFileURL(process.argv[2] + '/'))\nconsole.log('standalone pure vectors and SyncError identity passed')\n`)
for (let round = 1; round <= 2; round++) {
    run('npm', ['run', 'prepare'], pkg)
    run('npm', ['run', 'prepack'], pkg)
    const help = run(process.execPath, ['bin/zenread.js', '--help'], pkg)
    assert.match(help, /zenread/i)
    run(process.execPath, [path.join(temp, 'pure.mjs'), pkg], temp)
    assert.deepEqual(await vendorBytes(pkg), before)
    assert.deepEqual(await readFile(path.join(pkg, 'LICENSE')), await readFile(path.join(pkg, 'vendor/sync-core/LICENSE')))
    await pack(pkg, path.join(temp, `repack-${round}`))
}
for (const [name, damage] of [
    ['missing-module', async root => rm(path.join(root, 'vendor/sync-core/src/merge.js'))],
    ['changed-module', async root => writeFile(path.join(root, 'vendor/sync-core/src/record.js'), 'corrupt')],
    ['broken-manifest', async root => writeFile(path.join(root, 'vendor/sync-core/digest-manifest.json'), '{}')],
]) {
    const destination = path.join(temp, name)
    await mkdir(destination)
    run('tar', ['-xzf', archive, '-C', destination], temp)
    const broken = path.join(destination, 'package')
    await damage(broken)
    const snapshot = await vendorBytes(broken)
    run('npm', ['run', 'prepare'], broken, false)
    assert.deepEqual(await vendorBytes(broken), snapshot)
    run('npm', ['run', 'prepack'], broken, false)
    assert.deepEqual(await vendorBytes(broken), snapshot)
}
console.log(`pack-sync-core passed; retained evidence/temp: ${temp}`)
