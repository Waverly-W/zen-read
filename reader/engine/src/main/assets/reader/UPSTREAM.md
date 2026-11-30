# Vendored reader engine

Copied from the Modu Reader Flutter app (`assets/foliate-js/` at commit
83e39a79), which itself forks [foliate-js](https://github.com/johnfactotum/foliate-js) (MIT).

Only the runtime files are vendored: `index.html`, `reader-bootstrap.js`, `src/`, `dist/`.
The Kotlin host injects `window.flutter_inappwebview.callHandler` (see
`ReaderBridge.kt`), so no file here needs to change. If you do patch a file,
note the change at the top of that file and list it below.

## Local changes

- `src/paginator.js` — `uncollapse()`: a collapsed range at the end of a text node now
  measures from the start of the next text node. Before, restoring a page-start CFI that
  fell on a split text node opened the previous page.
- `src/translator.js` — `#drain()`: visible paragraphs are requested up to `CONCURRENT_JOBS`
  (12) at a time instead of strictly one after another, so the host (`data:translate`
  `TranslationBatcher`) can send them to the translation service in one request. Prefetch
  requests stay sequential.
- `src/reader-fonts.js` — `readerFontCSS()`: `fontName` `serif` / `sans-serif` / `monospace` is
  emitted as an unquoted CSS generic family (no `@font-face`), and the same names as
  `englishFontName` use `local()` system faces like upstream's `system`. Upstream quoted every
  name, so `"serif"` was looked up as a font literally named serif.
- `src/paginator.js` — `View.load()`: calls `prepareReaderText(doc)` (from `chinese-convert.js`)
  right before `afterLoad`, so every view (paginated, continuous scroll, footnotes) shows the
  converted text before it is styled and paginated.
- `src/book.js` — Chinese conversion hooks, each marked `Zen Read`: imports from
  `chinese-convert.js`; `readingFeaturesDocHandler` calls `prepareReaderText` (fixed-layout and
  footnote documents; a no-op when already converted); `Reader.open` loads the table while the
  book opens, waits for it before `view.init`, and wraps `section.createDocument` so off-screen
  documents (search, read-aloud look-ahead, translation) are converted too; `changeStyle`
  re-converts the documents on screen when `style.chineseConversion` changes; `window.search`
  converts the query. Upstream's own `convertChineseHandler` (a small table that rewrote whole
  text nodes) stays unused: the host always passes `convertChineseMode: 'none'`.

The legacy bundle `dist/bundle.js` (WebView < 100) is not rebuilt and has none of the local
changes above.

## Additions

- `src/chinese-convert.js` — Zen Read's Simplified ↔ Traditional conversion. Rewrites text in
  place without changing the length of any text node, so CFIs, annotations, search hits and
  read-aloud offsets stay valid; mode changes use range-preserving `insertData` / `deleteData`.
- `opencc/s2t.txt`, `opencc/t2s.txt` — conversion tables generated from
  [OpenCC](https://github.com/BYVoid/OpenCC) (Apache-2.0) `data/dictionary/` at tag `ver.1.4.2`
  (commit `025f371dc76b598d77384fbdab90c937471844d8`): `STCharacters` + `STPhrases` and
  `TSCharacters` + `TSPhrases`. Only mappings whose source and target have the same UTF-16
  length are kept (first candidate of each entry), and phrases only where they differ from the
  character-by-character result. Regenerate with
  `python3 reader/engine/tools/build_opencc_tables.py <OpenCC>/data/dictionary reader/engine/src/main/assets/reader/opencc`;
  `ChineseConversionTablesTest` checks the length rule.
