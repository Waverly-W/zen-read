// Zen Read addition (see UPSTREAM.md): ZIP entry names decoded like the native reader.
//
// zip.js decodes a name without the UTF-8 flag as CP437, so a CBZ packed on Chinese Windows
// (GBK names, no flag) gets mojibake names. The native comic reader (reader:comic
// `ZipComicSource.decodeName`) decodes such names as strict UTF-8 when the bytes are valid
// UTF-8, else GB18030. Page order and the `[name]` in comic locations
// (`epubcfi(/6/8[第1话/004.jpg])`) come from these names, so both readers must agree.
//
// The rule, per entry:
// - UTF-8 flag (bit 11) set, or an Info-ZIP Unicode path extra field (0x7075) whose CRC
//   matches the raw name: UTF-8. zip.js already does this and marks the entry
//   `filenameUTF8`; commons-compress does the same (`NameSource.UNICODE_EXTRA_FIELD`).
// - otherwise the raw bytes as strict UTF-8 if they are valid UTF-8 (ASCII names unchanged);
// - otherwise GB18030 (a superset of GBK).
//
// Used for CBZ only (book.js `makeZipLoader`); EPUB and FBZ keep zip.js's CP437 default.
//
// The name zip.js gave (CP437 for unflagged entries) is kept as `entry.legacyFilename`:
// Zen Read 0.6.0 sorted those names for its page order, and locations it saved without a
// file name are resolved through that order (comic-book.js `legacyComicPageNames`). The
// native reader rebuilds the same names with the same CP437 table (`ZipJsCp437`).
//
// Known difference: the WHATWG gb18030 decoder used here and Android's GB18030 charset (ICU)
// disagree on a few bytes that do not occur in real GBK names (e.g. a lone 0x80, which the
// WHATWG decoder reads as €). Normal GBK / GB2312 names decode the same on both sides.
// Both sides share one limit of the rule: a short GBK name that happens to be valid UTF-8
// (一 is D2 BB, which is UTF-8 for U+04BB) is read as UTF-8. They still agree with each other.

const utf8Strict = new TextDecoder('utf-8', { fatal: true })
let gb18030

/** Decodes the raw bytes of a name that is not marked UTF-8. */
export const decodeZipName = raw => {
    try {
        return utf8Strict.decode(raw)
    } catch {
        gb18030 ??= new TextDecoder('gb18030')
        return gb18030.decode(raw)
    }
}

/**
 * Re-decodes, in place, the names zip.js read as CP437; every entry keeps zip.js's own name
 * as `legacyFilename`. Returns [entries].
 */
export const fixZipEntryNames = entries => {
    for (const entry of entries) {
        entry.legacyFilename = entry.filename
        if (entry.filenameUTF8 || !entry.rawFilename) continue
        entry.filename = decodeZipName(entry.rawFilename)
    }
    return entries
}
