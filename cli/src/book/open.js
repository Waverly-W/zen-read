// Opens a book file with the app's own parsers (foliate-js, vendored by
// scripts/vendor-foliate.mjs), so sections, sizes and CFIs are the ones the app computes.
import { createHash } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import path from 'node:path'
import { strFromU8, unzipSync, unzlibSync } from 'fflate'
import { installDom } from './dom.js'

const vendor = name => new URL(`../../vendor/foliate/${name}`, import.meta.url).href

const isZip = bytes => bytes[0] === 0x50 && bytes[1] === 0x4b && bytes[2] === 0x03 && bytes[3] === 0x04

/**
 * The book's parsers and the CFI module: {book, CFI}. Throws for formats the CLI does not read.
 * `data` is the file's content when the caller has already read it.
 */
export async function openBook(file, data) {
    installDom()
    const CFI = await import(vendor('epubcfi.js'))
    const bytes = new Uint8Array(data ?? await readFile(file))
    const name = path.basename(file).toLowerCase()
    let book = null
    if (isZip(bytes)) {
        const entries = unzipSync(bytes)
        if (name.endsWith('.fbz') || name.endsWith('.fb2.zip')) {
            const fb2 = Object.keys(entries).find(n => n.endsWith('.fb2')) ?? Object.keys(entries)[0]
            const { makeFB2 } = await import(vendor('fb2.js'))
            book = await makeFB2(new Blob([entries[fb2]]))
        } else if (name.endsWith('.cbz')) {
            throw unsupported()
        } else {
            const { EPUB } = await import(vendor('epub.js'))
            book = await new EPUB({
                loadText: n => (entries[n] ? strFromU8(entries[n]) : null),
                loadBlob: (n, type) => (entries[n] ? new Blob([entries[n]], type ? { type } : undefined) : null),
                getSize: n => entries[n]?.length ?? 0,
                sha1: async text => new Uint8Array(createHash('sha1').update(text).digest()),
            }).init()
        }
    } else if (strFromU8(bytes.subarray(0, 5), true) === '%PDF-') {
        throw unsupported()
    } else {
        const blob = new File([bytes], path.basename(file))
        const { isMOBI, MOBI } = await import(vendor('mobi.js'))
        if (await isMOBI(blob)) {
            book = await new MOBI({ unzlib: unzlibSync }).open(blob)
        } else if (name.endsWith('.fb2') || /<FictionBook[\s>]/.test(strFromU8(bytes.subarray(0, 4096), true))) {
            const { makeFB2 } = await import(vendor('fb2.js'))
            book = await makeFB2(blob)
        }
    }
    if (!book) throw unsupported()
    return { book, CFI }
}

function unsupported() {
    return Object.assign(new Error('This file cannot be read in the terminal'), { code: 'UNSUPPORTED_FORMAT' })
}
