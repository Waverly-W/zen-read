// Generated copies are disposable only when the complete repository source is available.
// A standalone package must validate and retain its shipped core, never guess a replacement.
import { createHash } from 'node:crypto'
import { lstat, mkdir, mkdtemp, readFile, realpath, rename, rm, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const cli = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const repo = path.resolve(cli, '..')
const source = path.join(repo, 'packages/sync-core')
const vendor = path.join(cli, 'vendor')
const target = path.join(vendor, 'sync-core')
const INPUTS = Object.freeze(['LICENSE', 'package.json', 'src/errors.js', 'src/index.js', 'src/layout.js', 'src/merge.js', 'src/record.js'])
const EXPORTS = { '.': './src/index.js', './record': './src/record.js', './merge': './src/merge.js', './layout': './src/layout.js', './errors': './src/errors.js' }
const MANIFEST = 'digest-manifest.json'

function requireValue(condition, message) {
    if (!condition) throw new Error(message)
}

async function exists(file) {
    try {
        await lstat(file)
        return true
    } catch (error) {
        if (error.code === 'ENOENT') return false
        throw error
    }
}

async function directory(dir) {
    const info = await lstat(dir)
    requireValue(info.isDirectory() && !info.isSymbolicLink(), `Not an ordinary directory: ${dir}`)
}

async function regular(root, rel) {
    await directory(root)
    const segments = rel.split('/')
    let parent = root
    for (const part of segments.slice(0, -1)) {
        parent = path.join(parent, part)
        await directory(parent)
    }
    const file = path.join(root, rel)
    const info = await lstat(file)
    requireValue(info.isFile() && !info.isSymbolicLink(), `Not an ordinary file: ${rel}`)
    const resolvedRoot = await realpath(root)
    const resolvedFile = await realpath(file)
    requireValue(resolvedFile.startsWith(`${resolvedRoot}${path.sep}`), `File outside core root: ${rel}`)
    return readFile(file)
}

function metadata(bytes) {
    const pkg = JSON.parse(bytes.toString('utf8'))
    requireValue(pkg.name === '@zen-read/sync-core' && pkg.version === '0.0.0' && pkg.private === true &&
        pkg.type === 'module' && pkg.license === 'GPL-3.0-or-later', 'Invalid sync-core package metadata')
    requireValue(pkg.exports && Object.keys(pkg.exports).sort().join('|') === Object.keys(EXPORTS).sort().join('|') &&
        Object.entries(EXPORTS).every(([key, value]) => pkg.exports[key] === value), 'Invalid sync-core exports')
    for (const key of ['scripts', 'dependencies', 'devDependencies', 'optionalDependencies', 'peerDependencies']) {
        requireValue(pkg[key] === undefined, `Unexpected sync-core ${key}`)
    }
}

async function inputs(root) {
    const files = new Map()
    for (const rel of INPUTS) files.set(rel, await regular(root, rel))
    metadata(files.get('package.json'))
    return files
}

const digest = bytes => createHash('sha256').update(bytes).digest('hex')
const manifestFor = files => ({ version: 1, files: Object.fromEntries(INPUTS.map(rel => [rel, digest(files.get(rel))])) })

async function validateBuiltin(root) {
    const files = await inputs(root)
    const manifest = JSON.parse((await regular(root, MANIFEST)).toString('utf8'))
    requireValue(manifest && Object.keys(manifest).sort().join('|') === 'files|version' && manifest.version === 1 &&
        manifest.files && typeof manifest.files === 'object' && !Array.isArray(manifest.files), 'Invalid sync-core digest manifest')
    requireValue(Object.keys(manifest.files).sort().join('|') === INPUTS.join('|'), 'Unexpected sync-core digest paths')
    for (const rel of INPUTS) requireValue(manifest.files[rel] === digest(files.get(rel)), `sync-core digest mismatch: ${rel}`)
    return files
}

async function main() {
    await directory(cli)
    // Reject a symlinked source ancestor instead of treating a broken link as an absent source.
    const packages = path.join(repo, 'packages')
    if (await exists(packages)) await directory(packages)
    if (!(await exists(source))) {
        await directory(vendor)
        const files = await validateBuiltin(target)
        const license = await regular(cli, 'LICENSE')
        requireValue(license.equals(files.get('LICENSE')), 'Standalone CLI LICENSE does not match sync-core LICENSE')
        console.log('vendor-sync-core: source absent; verified and retained built-in core')
        return
    }

    const files = await inputs(source)
    const license = await regular(repo, 'LICENSE')
    requireValue(license.equals(files.get('LICENSE')), 'sync-core LICENSE must be an exact copy of root LICENSE')
    if (await exists(vendor)) await directory(vendor)
    else await mkdir(vendor)
    if (await exists(target)) await directory(target)
    const cliLicense = path.join(cli, 'LICENSE')
    if (await exists(cliLicense)) await regular(cli, 'LICENSE')

    const staging = await mkdtemp(path.join(vendor, '.sync-core-staging-'))
    let backup
    let replaced = false
    try {
        await mkdir(path.join(staging, 'src'))
        for (const [rel, bytes] of files) await writeFile(path.join(staging, rel), bytes, { flag: 'wx' })
        await writeFile(path.join(staging, MANIFEST), `${JSON.stringify(manifestFor(files), null, 2)}\n`, { flag: 'wx' })
        await validateBuiltin(staging)
        if (await exists(target)) {
            // mkdtemp reserves a private backup container; the old tree stays recoverable inside it.
            backup = await mkdtemp(path.join(vendor, '.sync-core-backup-'))
            await rename(target, path.join(backup, 'core'))
        }
        try {
            await rename(staging, target)
            replaced = true
            // The old inline prepack copy lived here; also preparing the package is now standalone-safe.
            await writeFile(cliLicense, license)
        } catch (error) {
            if (replaced) await rm(target, { recursive: true, force: true })
            if (backup) await rename(path.join(backup, 'core'), target)
            throw error
        }
    } finally {
        await rm(staging, { recursive: true, force: true })
        // Never remove a backup whose restoration failed: retain it for explicit recovery.
        if (backup && !(await exists(path.join(backup, 'core')))) await rm(backup, { recursive: true, force: true })
    }
    if (backup) await rm(backup, { recursive: true, force: true })
    console.log('vendor-sync-core: copied 5 modules, package metadata and GPL license')
}

try {
    await main()
} catch (error) {
    console.error(`vendor-sync-core: ${error.message}`)
    process.exitCode = 1
}
