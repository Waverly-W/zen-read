// Copies the book parsers the terminal reader shares with the app from the app's vendored
// foliate-js (reader/engine/src/main/assets/reader/src) into cli/vendor/foliate/.
//
// Runs as the `prepare` script: on `npm install` inside cli/ and before `npm pack` /
// `npm publish`. Installing the published package does not run it; the copies ship in it.
// The files are not committed twice: vendor/ is ignored by git.
import { copyFile, mkdir, readFile, rm, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const cli = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const source = path.resolve(cli, '../reader/engine/src/main/assets/reader/src')
const license = path.resolve(cli, '../feature/settings/src/main/assets/licenses/foliate-js-MIT.txt')
const target = path.join(cli, 'vendor/foliate')
const ENTRIES = ['epub.js', 'epubcfi.js', 'mobi.js', 'fb2.js']

let exists = true
try {
    await readFile(path.join(source, 'epub.js'))
} catch {
    exists = false
}
if (!exists) {
    // Installed from the registry tarball, or the app tree is missing: keep what ships.
    console.log('vendor-foliate: app sources not found; keeping vendor/foliate as is')
    process.exit(0)
}

await rm(target, { recursive: true, force: true })
await mkdir(target, { recursive: true })
const copied = new Set()
const queue = [...ENTRIES]
while (queue.length) {
    const name = queue.shift()
    if (copied.has(name)) continue
    copied.add(name)
    const text = await readFile(path.join(source, name), 'utf8')
    for (const [, dep] of text.matchAll(/^\s*import\s[^'"]*['"](\.\/[^'"]+)['"]/gm)) queue.push(path.posix.normalize(dep))
    await copyFile(path.join(source, name), path.join(target, name))
}
await copyFile(license, path.join(target, 'LICENSE'))
await writeFile(path.join(target, 'README.md'), `Copied by scripts/vendor-foliate.mjs from the Zen Read app's foliate-js
(reader/engine/src/main/assets/reader/src, see its UPSTREAM.md). Do not edit here.

Files: ${[...copied].sort().join(', ')}
`)
console.log(`vendor-foliate: ${copied.size} files`)
