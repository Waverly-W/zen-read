# Vendored reader engine

Copied from the Modu Reader Flutter app (`assets/foliate-js/` at commit
83e39a79), which itself forks [foliate-js](https://github.com/johnfactotum/foliate-js) (MIT).

Only the runtime files are vendored: `index.html`, `reader-bootstrap.js`, `src/`, `dist/`.
The Kotlin host injects `window.flutter_inappwebview.callHandler` (see
`ReaderBridge.kt`), so no file here needs to change. If you do patch a file,
note the change at the top of that file and list it below.

## Local changes

- Web File-only entry: `src/book.js` exports `createWebReader()` after the trusted Web
  adapter explicitly selects `src/web-host.js`; native URL/standby startup and its
  one-shot `zenOpenBook` remain the default. The Web host provides a fixed bridge
  and css-tree AST tools; no npm dependency is imported by copied engine modules.
  Web style mapping supplies native em units and complete defaults, preserves
  sanitized publisher font faces, and disables author scripts/custom CSS/Prism.
  `bookmarkHere()` of that reader only reports the page; the Web host stores the bookmark.
  In the Web host, Escape clears a text selection.
- Web archive isolation: new `src/web-archive.js`, `src/web-archive-worker.js`, and
  `src/web-book-policy.js` add archive-only resolution, cancellable bounded ZIP
  extraction, mature-parser CSS AST rewriting, inert HTML/SVG resource cleanup,
  per-book blob ownership, and strict book CSP without shell `self` privileges.
  `src/epub.js` accepts an optional Web policy across chapter/search/footnote/image
  loaders; `src/script_policy.js` preserves its stricter CSP on repeated cleaning,
  and `src/frame-script-policy.js` ignores query script permissions in Web mode.
  These hooks are inactive for native callers; vendored component versions and
  payloads are not upgraded by this change.
- `src/progress.js`, `src/view.js`, `src/book.js` — contents positions: `TOCProgress` keeps
  the section each TOC item points into (`getSectionIndex()`), and the `toc` getter uses it.
  Before, it compared the href with the section id, which only works for EPUB: every
  chapter of an AZW3, MOBI or FB2 book was listed at 0%. Checked by
  `reader/engine/src/test/js/toc-positions.mjs`.
- `src/paginator.js` — `uncollapse()`: a collapsed range at the end of a text node now
  measures from the start of the next text node. Before, restoring a page-start CFI that
  fell on a split text node opened the previous page.
- `src/translator.js` — `#drain()`: visible paragraphs are requested up to `CONCURRENT_JOBS`
  (12) at a time instead of strictly one after another, so the host (`data:translate`
  `TranslationBatcher`) can send them to the translation service in one request. Prefetch
  requests stay sequential.
- `src/translator.js` — `hasDirectText` counts `modu-page-run` elements as the paragraph's own
  text. A preloaded chapter is observed after `text-page-layout.js` wrapped its characters, and
  each character was observed (and sent for translation) as a paragraph of its own.
  `#refreshLayoutSoon()` lays the chapter out once per frame for all translations that arrived,
  instead of once per paragraph; changing the translation mode still lays out at once.
- `src/book.js` — `setStyle()`'s `paintOnly` compares lists and objects by content: the host sends
  new ones with every style, so a theme change was never paint-only and paginated the chapter
  again. `#restoreOriginalContent()` writes only the text nodes that differ.
- `src/image-gallery.js` — `imageDataUrl` works out the type of an untyped picture from its first
  bytes (`imageType`). Pictures in EPUB and MOBI/AZW3 come out of the archive as untyped Blobs, so
  the long-press preview got a `data:text/plain` URL, which the host rejects: nothing happened.
  Checked by `reader/engine/src/test/js/image-data-url.mjs` and `web/test/unit/image-gallery.test.ts`.
- `src/mobi.js` — opening a book no longer copies everything read so far for each text record:
  `ByteCollector` (a growing buffer) replaces `concatTypedArray`, PalmDOC decompresses into a
  typed array, `read32Bits` uses numbers instead of BigInt, and MOBI6 page breaks are found
  without building a string byte by byte. Same bytes as the original decoders, checked by
  `reader/engine/src/test/js/mobi-decode.mjs`; a 2.4 MB book opens in 27 ms instead of 237 ms
  (node on a desktop).
- `src/reader-fonts.js` — `readerFontCSS()`: `fontName` `serif` / `sans-serif` / `monospace` is
  emitted as an unquoted CSS generic family (no `@font-face`), and the same names as
  `englishFontName` use `local()` system faces like upstream's `system`. Upstream quoted every
  name, so `"serif"` was looked up as a font literally named serif.
- `src/paginator.js` — `View.load()`: calls `prepareReaderText(doc)` (from `chinese-convert.js`)
  right before `afterLoad`, so every view (paginated, continuous scroll, footnotes) shows the
  converted text before it is styled and paginated.
- `src/paginator.js` — `Paginator`'s `ResizeObserver` does not re-render when the container
  still has the size `#beforeRender` last measured (not in continuous scroll). The observer's
  first notification comes on the first frame after `observe()`; while a book opens that frame
  often came only after the first chapter was laid out, so the chapter was paginated twice at
  the same size (about as long as the first layout, measured on an emulator).
- `reader-bootstrap.js`, `src/pdf.js` — on WebView ≥ 100 the bootstrap no longer loads
  `src/vendor/pdfjs/pdf.js` (568 KB) before `book.js`; `makePDF` loads it with a classic
  `<script>` on first use (`loadPdfjs`), so pdf.js still finds its worker through
  `document.currentScript`. EPUBs and articles no longer fetch and compile it. The legacy path
  still loads `dist/pdf-legacy.js` first.
- `src/book.js` — standby page: with `?standby=true` the module loads, defines
  `window.zenOpenBook(href)` and reports `onReaderStandby` instead of fetching a book.
  `zenOpenBook` makes `href` (the URL the page would have been loaded with) the page's own URL
  with `history.replaceState` and then starts exactly as before (`startReading`), so code that
  reads `location.search` (`epub.js` `allowScript`) is unchanged. Used by `ReaderWebViewPool`.
  `ttsSetBackground` returns early until a book is open (the host calls it as soon as the page
  exists, which on a standby page is before `reader.view`).
- `src/text-page-layout.js` — `preparePageRuns` splits text with `pageRunSegments`: one
  grapheme segmentation per text node, read within each CJK word, instead of a new
  `Intl.Segmenter.segment()` per word. Same runs (checked against the original loop by
  `reader/engine/src/test/js/page-run-segments.mjs`), about 50 ms less on a 14k-character
  chapter.
- `src/text-page-layout.js`, `src/paginator.js` — page alignment: `alignPaginatedText` still
  measures and computes every page's offsets but keeps them pending; `applyPageAlignment`
  writes the pages asked for. `View.alignPages(page)` writes the pages around a paginator page
  and then the rest one page per idle callback (laid out in that callback, overlay redrawn);
  `Paginator#scrollTo` calls it for the target page before scrolling or animating, and
  `#afterScroll` for the current page (native drags). Only style writes are deferred; the
  runs are still created when the chapter loads, so ranges into the text stay valid. Writing
  every page at once relaid out every run (~120 ms for 14k runs on an emulator, ~11 ms a page).
- `src/paginator.js` — no line snap after a free scroll: upstream moved the scrolled view to a
  whole line 220 ms after a drag or fling stopped (`#scheduleLineSettle`, `'line-snap'`), which
  read as a jump. The view now stays where the scroll stops; page steps (tap, volume keys,
  `scrollBy`) are still line-aligned through `#alignScrollTarget`. `settledScrollOffset` in
  `text-page-layout.js` is kept but no longer called.
- `src/paginator.js`, `src/view.js` — sliding chapter turns in paginated mode: upstream loaded
  the next chapter only on the turn and swapped it in without animation once laid out. Near a
  chapter's last two pages (or its first page while paging backward) `#schedulePreload` lays the
  neighbouring chapter out off screen; `#turnToPreparedChapter` then slides both chapters by one
  screen like a turn inside a chapter. Without a preload the turn loads it and then slides. The
  preloaded document gets the renderer's `load` event only when it is shown (listeners treat it
  as the current document); if they change the document it is laid out again before the slide.
  `view.js` sets its language on the new `prepare-document` event, before layout. Horizontal
  left-to-right text only; other text, footnotes and failed preloads take the upstream path. Any
  re-render, style change or other navigation discards the preload.
- `src/book.js` — Chinese conversion hooks, each marked `Zen Read`: imports from
  `chinese-convert.js`; `readingFeaturesDocHandler` calls `prepareReaderText` (fixed-layout and
  footnote documents; a no-op when already converted); `Reader.open` loads the table while the
  book opens, waits for it before `view.init`, and wraps `section.createDocument` so off-screen
  documents (search, read-aloud look-ahead, translation) are converted too; `changeStyle`
  re-converts the documents on screen when `style.chineseConversion` changes; `window.search`
  converts the query. Upstream's own `convertChineseHandler` (a small table that rewrote whole
  text nodes) stays unused: the host always passes `convertChineseMode: 'none'`.
- `src/comic-book.js` — CBZ fixes: pages sorted in natural order one path segment at a time
  (`Intl.Collator('en', {numeric: true})`, fixed locale so saved page indices do not depend on
  the device language) instead of plain `.sort()` (1, 10, 2…); image extensions matched
  case-insensitively (`.JPG` pages were dropped); `__MACOSX/` and dot-files (`._0001.jpg`) skipped;
  blobs typed by extension (SVG pages need `image/svg+xml`, and the cover / long-press preview
  need a `data:image/…` URL); page documents without the default 8px body margin, which cropped
  the right and bottom edge of every page. `ComicInfo.xml` (ComicRack schema) fills title,
  authors, language, publisher, summary, genres and series, and `<Manga>YesAndRightToLeft</Manga>`
  sets `book.dir = 'rtl'`, which `fixed-layout.js` already honours for spreads and paging.
  `makeComicBook` is now async (it reads `ComicInfo.xml`). Without a ComicInfo title the book
  has none, instead of `file.name`: the reader is handed the app's private copy
  (`/book/<id>.cbz`), so the importer falls back to the picked file's name.
  Page locations name their file: `epubcfi(/6/8[Vol 1/004.jpg])` (`section.cfi`), and
  `book.resolveCFI` finds the page by that name, so a saved location survives any change of page
  order. Locations without a name (0.6.x and earlier, or the legacy bundle) are mapped through the
  old order (case-sensitive filter + `.sort()`) to a file name, then to its current page.
- `src/book.js` — awaits `makeComicBook`; `onLoadEnd` carries `{dir: 'rtl' | 'ltr'}` so the host
  can mirror its tap zones for right-to-left comics. For comics (`book.zenComic`) the spine index
  of an annotation comes from `book.resolveCFI` instead of the CFI string, and a bookmark matches
  when it resolves to the current page.
- `src/book.js` — `makeZipLoader(file, { comicNames })`: for CBZ, entry names go through
  `fixZipEntryNames` (`zip-names.js`). zip.js decodes a name without the UTF-8 flag as CP437; a
  CBZ name is now decoded like the native comic reader (`ZipComicSource.decodeName`): UTF-8 flag
  or a matching Info-ZIP Unicode path field → UTF-8 (zip.js already does this and sets
  `filenameUTF8`); else strict UTF-8 when the bytes are valid; else GB18030. CBZs packed on
  Chinese Windows (GBK names, no flag) used to get mojibake names, and the names decide page
  order and the `[name]` in comic locations, so both readers must see the same ones. EPUB and
  FBZ keep the CP437 default (an EPUB zipped with CP437 names may rely on it). Each entry keeps
  zip.js's own name as `legacyFilename`, and `comic-book.js` `legacyComicPageNames(names,
  legacyNames)` filters and sorts by it (returning current names): 0.6.x sorted the CP437 names,
  so locations without a file name must go through that order.
- `src/paginator.js` — one page or two (`ColumnLayout`): `max-column-count: 2` also sets the
  portrait column count to 2, and the column divisor falls back to 1 below `MIN_SPREAD_WIDTH`
  (`page-spread.js`) so phones in portrait keep one page. `visibleColumns` reports the columns
  on screen (1 in scrolled flow).
- `src/fixed-layout.js` — `max-column-count` is observed: 1 forces single pages, 2 spreads
  whenever the page is at least `MIN_SPREAD_WIDTH` wide, 0 keeps upstream's landscape rule
  (above `SPREAD_AUTO_WIDTH`). PDFs follow it through `setPdfView` single / spread on open and
  on resize (`#syncPdfSpread`, retried while a view change is busy; the scroll view is left
  alone). `visibleColumns` as in the paginator.
- `src/paginator.js`, `src/fixed-layout.js`, `src/book.js` — page curl (`PageTurnStyle.CURL`):
  the style turns without foliate's animation and sets the `host-page-turn` attribute; a swipe
  then dispatches a composed `host-page-turn` event (`requestTurn` / `#swipeTurn`) instead of
  turning, and `book.js` reports it as `zenPageTurn` so the host (`PageCurlFrame`) can snapshot
  the page and draw the curl. `window.zenTurnPage(direction)` turns underneath the snapshot and
  returns `{moved, columns}` after two frames; `onRelocated` carries `columns`.
- `src/fixed-layout.js`, `src/pdf-region-renderer.js`, `src/pdf.js`, `src/pdf-scroll-reader.js` —
  PDF page turns without the stall. Upstream built, drew and PNG-encoded a page on the main
  thread when it was turned to, and dropped turns made meanwhile.
  - The pages next to the one on screen are laid out and drawn ahead (`#preparePdfPages`, one
    page back and up to two on), so a turn only swaps them in (`#loadPdfPages`).
  - Renderers made with `handOver` return the canvas instead of a PNG blob. It lies *under* the
    page's transparent iframe: in a frame that may not run scripts a canvas shows its fallback
    content. The canvas is kept in memory (`willReadFrequently`), so losing the GPU context
    cannot blank it. The scroll view's detail tiles still use blobs (`scrollDetailRenderer`).
  - pdf.js continues each slice in a new task (`task.onContinue`) so input and frames get in.
  - Turns made while a page loads wait in line, at most `PDF_MAX_WAITING_TURNS`.
  - PDFs slide between pages in the slide style, as other books do (`#startPdfSlide`).
  Checked by `reader/engine/src/test/js/pdf-region-renderer.mjs`.
- `src/reader-motion.js`, `src/paginator.js`, `src/fixed-layout.js`, `src/book.js` — page-turn
  speed (`PageTurnSpeed`): the style sets the `turn-duration-scale` attribute, and
  `turnDuration(renderer, ms)` applies it to every turn animation. Changing it does not lay the
  book out again. The curl is timed by the host (`PageCurlFrame.durationScale`).
- `src/continuous-section-window.js` — `autoScrollBy()` answers `'end'` only at the bottom of the
  last chapter. Upstream answered it for any step that moved nothing once the last chapter was
  loaded, and a slow auto scroll takes steps smaller than a physical pixel, which the browser
  rounds away; web articles have a single chapter, so it stopped at once. Checked by
  `reader/engine/src/test/js/auto-scroll-end.mjs`.
- `src/custom-highlight.js`, `src/book.js` — in-text highlight rules (docs/highlight-rules.md):
  - `customHighlightRules` also apply with the new style key `customHighlightEnabled`; upstream's
    `customCSSEnabled` changes the layout (page alignment). Never in PDFs. Hosts that send neither
    key, like the Web host, are unaffected.
  - Rules are paint-only in `setStyle()`. New rules replace the painted ones without a gap, and a
    change of colors alone does not match again (`restyleCustomHighlights`).
  - A rule may carry `from`, a CFI: matches before it are dropped, all of them if it cannot be
    placed. Used for names from a glossary built at that position.
  - The worker reports rule by rule, so a pattern that times out does not lose the others' matches.
  - Text is looked up through `modu-page-run` elements, ruby and note markers no longer split a
    paragraph, and highlights are matched again when their text nodes were replaced.
  - In continuous scroll the neighbouring chapters are painted too, and a preloaded chapter is
    painted as it slides in. Patterns go through the Chinese conversion like the page's text.
  - `previewHighlight()` runs one pattern over a sample for the rule editor.
  Checked by `reader/engine/src/test/js/custom-highlight.mjs`.
- Text rules (docs/text-rules.md), off unless the style has `customTextFilters`. The Web host always
  sends none, and nothing below changes a document without rules.
  - `src/text-filter.js` — rewritten. Upstream hid literal matches; a rule is now `{id, pattern,
    regex, replacement, filterMode: 'text' | 'paragraph'}` (upstream's `scope` and several patterns
    in one rule are gone). The document's text never changes: hidden text stays in a flagged span,
    and new words are generated content of an empty flagged span (`marker`) before it. Regular
    expressions run in a worker with a time limit.
  - `src/epubcfi.js` — `nodeToParts` looks through nested flagged spans (the page runs lie inside
    the filter's), so a CFI is the same with rules or without.
  - `src/paginator.js` — `View.load()` matches the rules before layout; `scrollToAnchor` moves a
    target in hidden text to the nearest text on the page (`visibleTextAnchor`).
  - `src/text-page-layout.js` — only hidden text is left out of line alignment; markers are aligned
    like runs; `invalidatePageRuns()` prepares a document again after its rules changed.
  - `src/annotation-geometry.js`, `src/overlayer.js`, `src/search-highlighter.js` — marks cover the
    new words of a replacement; `rebind()` finds the ranges of drawn marks again.
  - `src/tts.js`, `src/view.js` — hidden text is not spoken, a replacement is spoken in its place;
    positions are those of the original. `refreshTTSText()` moves the speech cursor to the new nodes.
  - `src/translator.js` — page translation sends the text shown (`displayedText`).
  - `src/book.js` — `configureTextFilters`, `refreshTextRules()` (a rule change on the open page
    keeps the place and is not reported as a reading action), selection text from
    `originalRangeText`, and `onTextRuleStatus` to the host.
  Checked by `reader/engine/src/test/js/text-rules.mjs` (matching, shared vectors with
  `TextRulesTest`) and `text-rules-dom.mjs` (positions and the whole reader in Chrome).
- `src/pdf-reading-layout.js` — trimmed PDF margins (docs/pdf-reflow.md): `widenCrop` keeps a detected
  crop at least 60% of the page wide, so a page with one short line is not blown up.
- `src/pdf.js`, `src/view.js`, `src/chinese-convert.js` — `section.createSearchDocument`: search reads
  PDFs through a document shaped like the page's text layer. The CFIs of hits used to describe the
  paragraphs of `createDocument`, so going to one failed on the page.
- `src/pdf.js` — `book.pdfDocument`, the open pdf.js document, for the host's own page scripts.
- `src/fixed-layout.js` — a CFI that does not fit a PDF page's text opens the page instead of failing.
  Checked, with the crop, by `reader/engine/src/test/js/pdf-trim.mjs`.

The legacy bundle `dist/bundle.js` (WebView < 100) is not rebuilt and has none of the local
changes above.

## Additions

- `src/zen-reading-aids.js` — reading aids (docs/reading-aids.md): `position()` reports the
  location in section bytes from `view.lastLocation.time` for the "time left" estimate;
  `setFocus()` is focus mode (dims every text block but the current one through an adopted
  stylesheet). Imported on demand by `ReadingAidsScript.kt`; no foliate-js file imports it.
- `src/zen-comments.js` — AI reader-comment bubbles (docs/ai-comments.md §12): one attribute per
  commented paragraph and an adopted stylesheet that draws the count as `::after` (no text nodes,
  so CFIs stay valid); a capture-phase click listener reports bubble taps as `onZenComments`.
  Imported on demand by `CommentsScript.kt`; no foliate-js file imports it.
- `src/page-spread.js` — `MIN_SPREAD_WIDTH` / `SPREAD_AUTO_WIDTH`, the one-or-two-pages widths
  shared by `paginator.js` and `fixed-layout.js`.
- `src/zip-names.js` — `decodeZipName` / `fixZipEntryNames`, the entry-name rule above. The
  WHATWG `gb18030` decoder and Android's GB18030 charset differ only on bytes that do not occur
  in GBK names (e.g. a lone 0x80). Checked by `reader/engine/src/test/js/comic-vectors.mjs`.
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
