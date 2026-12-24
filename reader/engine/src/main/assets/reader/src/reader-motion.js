// Zen Read: the reader's page-turn speed (book.js sets the attribute from
// `style.pageTurnDurationScale`): how long turns take relative to the standard speed.
export const turnDuration = (renderer, milliseconds) => {
  const scale = Number(renderer.getAttribute('turn-duration-scale'));
  return scale >= 0.1 && scale <= 4 ? milliseconds * scale : milliseconds;
};

// Only presentation changes; do not touch reading style preferences or timers.
export const reducedReaderMotionCSS = `
  *, *::before, *::after {
    animation: none !important;
    transition: none !important;
    scroll-behavior: auto !important;
    caret-color: transparent !important;
  }
`;

export function applyReaderMotion(doc, disabled) {
  let sheet = doc.getElementById('modu-reduced-motion');
  if (!disabled) { sheet?.remove(); return; }
  if (!sheet) {
    sheet = doc.createElement('style');
    sheet.id = 'modu-reduced-motion';
    (doc.head || doc.documentElement).append(sheet);
  }
  sheet.textContent = reducedReaderMotionCSS;
}
