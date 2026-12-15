// Zen Read: one page or two side by side (ReaderStyle.maxColumnCount → `max-column-count`).
// Shared by paginator.js (text columns) and fixed-layout.js (fixed-layout spreads, PDF).

// Narrowest page (CSS px) that `max-column-count: 2` splits into two pages; phones in portrait
// stay below it and keep one page.
export const MIN_SPREAD_WIDTH = 560

// `max-column-count: 0` (auto) shows two fixed-layout pages in landscape above this width,
// like the paginator's column threshold (ReaderStyle.COLUMN_THRESHOLD_PX).
export const SPREAD_AUTO_WIDTH = 720
