import * as CFI from './epubcfi.js'

// Zen Read local change (see UPSTREAM.md): page order, page filter, MIME types,
// page margins, ComicInfo.xml and page locations. Upstream sorted names lexicographically
// (1, 10, 2…), matched extensions case-sensitively (dropping .JPG pages), took
// macOS resource forks (`__MACOSX/`, `._001.jpg`) as pages, served untyped
// blobs and never set `book.dir`, so manga always read left to right.

const MIME_TYPES = {
    '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.png': 'image/png', '.gif': 'image/gif',
    '.bmp': 'image/bmp', '.webp': 'image/webp', '.svg': 'image/svg+xml', '.jxl': 'image/jxl',
    '.avif': 'image/avif',
}

const extensionOf = name => {
    const base = name.slice(name.lastIndexOf('/') + 1)
    const dot = base.lastIndexOf('.')
    return dot > 0 ? base.slice(dot).toLowerCase() : ''
}

// Archive metadata and hidden files, never pages: macOS resource forks
// (`__MACOSX/…`, `._0001.jpg`), `.DS_Store`, hidden folders.
const isJunk = name => name.split('/').some(part => part === '__MACOSX' || part.startsWith('.'))

// A fixed locale, so page order (and the section indices saved in CFIs) does not
// change with the device language.
const collator = new Intl.Collator('en', { numeric: true })

const stem = name => {
    const dot = name.lastIndexOf('.')
    return dot > 0 ? name.slice(0, dot) : name
}

// Natural order, one path segment at a time: `2.jpg` before `10.jpg`,
// `Vol 2/…` before `Vol 10/…`, and `1.jpg` before `1-1.jpg` (names compare
// without their extension first).
export const compareComicPages = (a, b) => {
    const pa = a.split('/'), pb = b.split('/')
    for (let i = 0; i < Math.min(pa.length, pb.length); i++) {
        const last = i === pa.length - 1 || i === pb.length - 1
        const order = (last ? collator.compare(stem(pa[i]), stem(pb[i])) : 0)
            || collator.compare(pa[i], pb[i])
        if (order) return order
    }
    return pa.length - pb.length || (a < b ? -1 : a > b ? 1 : 0)
}

export const comicPageNames = names => names
    .filter(name => !isJunk(name) && MIME_TYPES[extensionOf(name)])
    .sort(compareComicPages)

// Page locations. Each page's CFI carries its file name as an id assertion,
// `epubcfi(/6/8[Vol 1/004.jpg])`, so it finds the same page whatever order a
// reader sorts the files in (this one, an older one, or the native comic reader
// on Android's ICU collator). The step index is still the page number, so older
// app versions open these locations too.
//
// Locations without a name were written by Zen Read 0.6.x and earlier, whose page
// order was a plain `.sort()` of the case-sensitively filtered names. They are
// mapped through that order to a file name and then to its page in the current
// order; a legacy page that is no longer a page (`__MACOSX/…`) goes to the next one
// that is.
//
// 0.6.x saw zip.js's names, which are CP437 for entries without the UTF-8 flag, while
// the names now are re-decoded (zip-names.js; GBK names sort differently as CP437). So
// the filter and the sort use each entry's 0.6.x name (`legacyNames`, same order as
// `names`), and the list holds the current names.
const escapeCFI = str => str.replace(/[\^[\](),;=]/g, '^$&')

export const comicPageCFI = (index, name) => `epubcfi(/6/${(index + 1) * 2}[${escapeCFI(name)}])`

const LEGACY_EXTENSIONS = ['.jpg', '.jpeg', '.png', '.gif', '.bmp', '.webp', '.svg', '.jxl', '.avif']

export const legacyComicPageNames = (names, legacyNames = names) => names
    .map((name, i) => [legacyNames[i], name])
    .filter(([legacy]) => LEGACY_EXTENSIONS.some(ext => legacy.endsWith(ext)))
    // As `.sort()` did: UTF-16 code units. Stable, so equal names keep archive order.
    .sort(([a], [b]) => a < b ? -1 : a > b ? 1 : 0)
    .map(([, name]) => name)

export const makeComicPageResolver = (files, legacy) => {
    const indexOf = new Map(files.map((name, index) => [name, index]))
    const clamp = index => Math.max(0, Math.min(files.length - 1, index))
    return cfi => {
        const parts = CFI.parse(cfi)
        const path = (parts.parent ?? parts)[0]
        const step = path?.at(-1)
        const index = CFI.fake.toIndex(path)
        if (step?.id) {
            const named = indexOf.get(step.id)
            if (named != null) return named
        } else if (Number.isInteger(index)) {
            for (let i = Math.max(0, index); i < legacy.length; i++) {
                const current = indexOf.get(legacy[i])
                if (current != null) return current
            }
        }
        return Number.isInteger(index) ? clamp(index) : 0
    }
}

const findComicInfo = names => {
    const candidates = names.filter(name => !isJunk(name) &&
        name.slice(name.lastIndexOf('/') + 1).toLowerCase() === 'comicinfo.xml')
    // Prefer the archive root, then the shallowest copy.
    return candidates.sort((a, b) => a.split('/').length - b.split('/').length)[0]
}

const splitList = value => value?.split(/[,;]/).map(x => x.trim()).filter(Boolean) ?? []

// ComicRack's ComicInfo.xml (also written by Komga, Kavita, Mihon, ComicTagger).
// Returns null for anything that is not a ComicInfo document.
export const parseComicInfo = xml => {
    if (typeof xml !== 'string' || !xml.trim()) return null
    const doc = new DOMParser().parseFromString(xml, 'application/xml')
    const root = doc.documentElement
    if (!root || root.localName !== 'ComicInfo' || doc.querySelector('parsererror')) return null
    const fields = new Map()
    for (const el of root.children) {
        const key = el.localName.toLowerCase()
        const value = el.textContent.trim()
        if (value && !fields.has(key)) fields.set(key, value)
    }
    const get = key => fields.get(key.toLowerCase())
    const series = get('Series'), number = get('Number'), title = get('Title')
    const seriesLabel = [series, number].filter(Boolean).join(' ')
    const authors = splitList(get('Writer'))
    return {
        title: title && seriesLabel && title !== series ? `${seriesLabel} - ${title}`
            : title || seriesLabel || null,
        author: authors.length ? authors : splitList(get('Penciller')),
        publisher: get('Publisher') ?? null,
        language: get('LanguageISO') ?? null,
        description: get('Summary') ?? null,
        subject: splitList(get('Genre')),
        series: series ? { name: series, position: number ?? null } : null,
        // `YesAndRightToLeft` is the schema's only right-to-left value; plain
        // `Yes` marks a manga that has been flipped to read left to right.
        rtl: get('Manga') === 'YesAndRightToLeft',
    }
}

const MAX_COMIC_INFO_SIZE = 1024 * 1024

const loadComicInfo = async ({ loadText, getSize }, names) => {
    const name = findComicInfo(names)
    if (!name || !(getSize(name) <= MAX_COMIC_INFO_SIZE)) return null
    try { return parseComicInfo(await loadText(name)) }
    catch (error) {
        // Optional metadata: a broken ComicInfo.xml must not stop the comic opening.
        console.warn('ComicInfo.xml ignored', error)
        return null
    }
}

export const makeComicBook = async ({ entries, loadBlob, loadText, getSize }, file) => {
    const cache = new Map()
    const urls = new Map()
    // Typed blobs: `<img>` needs `image/svg+xml` for SVG pages, and the cover and
    // long-press image preview are read back as `data:image/…` URLs.
    const loadImage = name => loadBlob(name, MIME_TYPES[extensionOf(name)])
    const load = async name => {
        if (cache.has(name)) return cache.get(name)
        const src = URL.createObjectURL(await loadImage(name))
        // No body margin: the frame is sized to the image, so the default 8px
        // margin cropped the right and bottom edges of every page.
        const page = URL.createObjectURL(new Blob([
            `<!DOCTYPE html><html><head><meta charset="utf-8"><style>html, body { margin: 0; padding: 0; } img { display: block; }</style></head><body><img src="${src}"></body></html>`,
        ], { type: 'text/html' }))
        urls.set(name, [src, page])
        cache.set(name, page)
        return page
    }
    const unload = name => {
        urls.get(name)?.forEach?.(url => URL.revokeObjectURL(url))
        urls.delete(name)
        cache.delete(name)
    }

    const names = entries.map(entry => entry.filename)
    const files = comicPageNames(names)
    if (!files.length) throw new Error('No supported image files in archive')
    const info = await loadComicInfo({ loadText, getSize }, names)

    const book = {}
    book.getCover = () => loadImage(files[0])
    // Zen Read: no title unless ComicInfo.xml has one. `file.name` is the app's private copy
    // (`/book/<id>.cbz`), so the importer falls back to the name of the file the user picked.
    book.metadata = {}
    if (info) {
        if (info.title) book.metadata.title = info.title
        if (info.author.length) book.metadata.author = info.author
        if (info.publisher) book.metadata.publisher = info.publisher
        if (info.language) book.metadata.language = info.language
        if (info.description) book.metadata.description = info.description
        if (info.subject.length) book.metadata.subject = info.subject
        if (info.series) book.metadata.belongsTo = { series: info.series }
        // fixed-layout.js lays out spreads and turns pages by `book.dir`.
        if (info.rtl) book.dir = 'rtl'
    }
    book.sections = files.map((name, index) => ({
        id: name,
        cfi: comicPageCFI(index, name),
        load: () => load(name),
        unload: () => unload(name),
        size: getSize(name),
    }))
    // Zen Read: locations name their page file, see `comicPageCFI`.
    book.zenComic = true
    // `legacyFilename`: the name zip.js gave before zip-names.js re-decoded it.
    const legacyNames = entries.map(entry => entry.legacyFilename ?? entry.filename)
    const resolve = makeComicPageResolver(files, legacyComicPageNames(names, legacyNames))
    book.resolveCFI = cfi => ({ index: resolve(cfi), anchor: () => 0, textAnchor: false })
    book.toc = files.map(name => ({ label: name, href: name }))
    book.rendition = { layout: 'pre-paginated' }
    book.resolveHref = href => ({ index: book.sections.findIndex(s => s.id === href) })
    book.splitTOCHref = href => [href, null]
    book.getTOCFragment = doc => doc.documentElement
    book.destroy = () => {
        for (const arr of urls.values())
            for (const url of arr) URL.revokeObjectURL(url)
    }
    return book
}
