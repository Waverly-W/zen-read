// Zen Read Web-only host selection; Android retains its original bridge and URL entry.
let selected = null
let consumed = false
export function selectWebHost({ bridge, cssAst }) {
  if (selected || consumed) throw new Error('HOST_ALREADY_SELECTED')
  if (typeof bridge !== 'function' || !cssAst ||
      !['parse', 'walk', 'generate'].every(key => typeof cssAst[key] === 'function'))
    throw new Error('INVALID_WEB_HOST')
  selected = Object.freeze({ bridge, cssAst: Object.freeze({ ...cssAst }) })
}
export const isWebHost = () => selected !== null
export function consumeWebHost() {
  if (!selected || consumed) throw new Error('WEB_HOST_UNAVAILABLE')
  consumed = true
  return selected
}
export const webBridge = (name, data) => selected.bridge(name, data)

// SafeStyle uses CSS px; the native engine's fontSize is an em multiplier.
export function mapWebStyle(input) {
  if (!input || !Number.isFinite(input.fontSize) || input.fontSize < 12 || input.fontSize > 48 ||
      !Number.isFinite(input.lineHeight) || input.lineHeight < 1 || input.lineHeight > 3 ||
      !['paper', 'dark'].includes(input.theme) || input.allowScript !== false || input.desktopPageInput !== true)
    throw new Error('INVALID_STYLE')
  const dark = input.theme === 'dark'
  return {
    fontSize: input.fontSize / 16, spacing: input.lineHeight,
    fontName: 'book', fontPath: '', englishFontName: 'follow', englishFontPath: '',
    fontWeight: 400, simulateBold: false, letterSpacing: 0, textIndent: 0,
    paragraphSpacing: 0.5, headingFontSize: 1,
    fontColor: dark ? '#e4e0da' : '#262522', backgroundColor: dark ? '#222326' : '#f4f0e6',
    justify: false, textAlign: 'auto', hyphenate: false, writingMode: 'auto',
    backgroundImage: '', bgimgBlur: 0, bgimgOpacity: 1, bgimgFit: 'cover',
    pageTurnStyle: 'noAnimation', topMargin: 24, bottomMargin: 24, sideMargin: 5,
    maxColumnCount: 1, columnThreshold: 720, scrollPagePercent: 80, scrollAutoAlign: true,
    continuousScroll: false, desktopPageInput: true, allowScript: false, readerScriptEvents: false,
    mobileImageFit: false, mobileTouchPaging: false, tapOnlyPageTurn: false,
    selectionLocale: 'und', selectionSafeInsets: { left: 0, top: 0, right: 0, bottom: 0 },
    longPressSelectParagraph: false, keyboardShortcutTurnPage: false, desktopZoomModifier: 'ctrl',
    readerShortcuts: { '0:t': 'toc', '1:f': 'search', '0:s': 'style', '0:escape': 'closePanel' },
    customCSS: '', customCSSEnabled: false, customHighlightRules: [], customTextFilters: [],
    useBookStyles: false, codeHighlightTheme: 'off', chineseConversion: 'none',
    eInkMode: false, eInkDisableAnimations: false, readingNightMode: dark,
    verticalPageChrome: null,
  }
}
