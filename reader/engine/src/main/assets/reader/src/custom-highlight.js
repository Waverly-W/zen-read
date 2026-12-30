// Match in a parent-origin worker, never in the book iframe (script-src 'none').
// No DOM wrapping/splitting: CFI, annotations, selection and TTS retain their nodes.
//
// Zen Read local changes (see UPSTREAM.md): matches arrive rule by rule, rules may start at a
// position (`from`), a new set of rules replaces the painted one without a gap, and
// previewHighlight() for the rule editor.
export const matcherSource = `
self.onmessage = ({data}) => {
  let total = 0;
  for (let r = 0; r < data.rules.length; r++) {
    const rule = data.rules[r], matches = [];
    let regex, limited = false;
    try { regex = new RegExp(rule.pattern, 'gu'); }
    catch (e) { self.postMessage({rule: r, matches, invalid: String(e && e.message || e)}); continue; }
    for (let g = 0; g < data.groups.length && !limited; g++) {
      const group = data.groups[g];
      if (rule.scope === 'title' && !group.title || rule.scope === 'body' && group.title) continue;
      regex.lastIndex = 0;
      let match;
      while ((match = regex.exec(group.text)) !== null) {
        if (match[0].length) { matches.push([r, g, match.index, match.index + match[0].length]); total++; }
        else {
          const cp = group.text.codePointAt(regex.lastIndex);
          regex.lastIndex += cp > 65535 ? 2 : 1;
        }
        if (total >= 2000) { limited = true; break; }
      }
    }
    self.postMessage({rule: r, matches});
    if (limited) { self.postMessage({done: true, limited}); return; }
  }
  self.postMessage({done: true});
};`;

// Runs the rules in a worker: {matches, invalid: [message by rule], limited, timeout, error}, or
// null when cancelled. Rules finished before a timeout keep their matches, so one slow pattern
// does not take the others with it.
export function matchRules(rules, groups, {timeout = 1200, onStart = () => {}} = {}) {
  const url = URL.createObjectURL(new Blob([matcherSource], {type: 'text/javascript'}));
  const worker = new Worker(url);
  const result = {matches: [], invalid: []};
  return new Promise(resolve => {
    const finish = value => { clearTimeout(timer); worker.terminate(); resolve(value); };
    const timer = setTimeout(() => finish({...result, timeout: true}), timeout);
    onStart(() => finish(null));
    worker.onmessage = ({data}) => {
      if (data.done) finish({...result, limited: data.limited === true});
      else {
        for (const match of data.matches) result.matches.push(match);
        if (data.invalid) result.invalid[data.rule] = data.invalid;
      }
    };
    worker.onerror = () => finish({...result, error: true});
    worker.postMessage({rules: rules.map(({pattern, scope}) => ({pattern, scope})), groups});
  }).finally(() => URL.revokeObjectURL(url));
}

// The rule editor's check: {matches: [[start, end]], error, timeout} for one pattern in a sample,
// each line of which is a paragraph.
export async function previewHighlight(pattern, sample, {match = matchRules} = {}) {
  const groups = [], starts = [];
  let at = 0;
  for (const text of sample.split('\n')) { groups.push({text, title: false}); starts.push(at); at += text.length + 1; }
  const {matches, invalid, timeout = false} = await match([{pattern, scope: 'all'}], groups, {timeout: 800});
  return {
    matches: matches.map(([, g, start, end]) => [starts[g] + start, starts[g] + end]),
    // "Invalid regular expression: /(/gu: Unterminated group" -> "Unterminated group"
    error: invalid[0] ? invalid[0].slice(invalid[0].lastIndexOf('/gu: ') < 0 ? 0 : invalid[0].lastIndexOf('/gu: ') + 5) : null,
    timeout,
  };
}

const states = new WeakMap();
const properties = ['color', 'background-color', 'text-decoration-line',
  'text-decoration-style', 'text-decoration-color', 'text-decoration-thickness'];
const heading = 'h1,h2,h3,h4,h5,h6,[role="heading"]';
const block = `${heading},p,li,blockquote,pre,td,th,div,section,article`;
const skip = 'script,style,noscript,svg,math,textarea,select,rt,rp,[hidden],[aria-hidden="true"],[role="doc-footnote"],[role="doc-endnote"],[role="doc-endnotes"],[role="doc-noteref"]';

export function highlightDeclarations(doc, css) {
  const style = doc.createElement('span').style;
  style.cssText = String(css ?? '');
  return properties.map(p => {
    const value = style.getPropertyValue(p);
    // These properties require no external resources. Disallow custom property
    // indirection and CSS token escapes from imported declarations as well.
    return value && !/[{}\\]|url\s*\(|var\s*\(/i.test(value) ? `${p}:${value};` : '';
  }).join('');
}

export function collectHighlightGroups(doc) {
  const root = doc.body;
  if (!root) return {groups: [], limited: false};
  const walker = doc.createTreeWalker(root, 4);
  const groups = [];
  let group, node, size = 0, visited = 0, limited = false;
  const excluded = new WeakMap();
  const invisible = el => {
    if (!el || el === root.parentElement) return false;
    if (excluded.has(el)) return excluded.get(el);
    const epubType = el.getAttribute('epub:type') ?? '';
    const css = doc.defaultView.getComputedStyle(el);
    const hidden = el.matches(skip) || /\b(footnotes?|endnotes?|noteref)\b/.test(epubType) ||
      css.display === 'none' || css.visibility === 'hidden' || invisible(el.parentElement);
    excluded.set(el, hidden);
    return hidden;
  };
  while ((node = walker.nextNode())) {
    // Zen Read: text-page-layout.js puts every CJK character into an element of its own (up to
    // 50000 per chapter), so allow for that many and look at the element around them.
    if (++visited > 120000 || size >= 500000) return {groups, limited: true};
    let el = node.parentElement;
    while (el?.localName === 'modu-page-run') el = el.parentElement;
    // Zen Read: ruby and note markers do not split a paragraph, so a quote may span them.
    if (!el || invisible(el)) continue;
    const owner = el.closest(block) ?? root;
    if (!group || group.owner !== owner) {
      group = {owner, title: !!el.closest(heading), text: '', nodes: []};
      groups.push(group);
    }
    const text = node.data.slice(0, 500000 - size);
    limited ||= text.length < node.data.length;
    group.nodes.push({node, start: group.text.length, end: group.text.length + text.length});
    group.text += text;
    size += text.length;
  }
  return {groups, limited};
}

export function clearCustomHighlights(doc) {
  const state = states.get(doc);
  if (!state) return;
  state.cancel();
  unpaint(doc, state.painted);
  doc.defaultView?.removeEventListener('pagehide', state.cleanup);
  states.delete(doc);
}

const unpaint = (doc, painted) => {
  painted?.style.remove();
  for (const name of painted?.names ?? []) doc.defaultView?.CSS?.highlights?.delete(name);
};

const usable = input => (Array.isArray(input) ? input : []).slice(0, 32).filter(r =>
  typeof r.pattern === 'string' && r.pattern.length > 0 && r.pattern.length <= 512);
const matchKey = rules => JSON.stringify(rules.map(({pattern, scope, from}) => [pattern, scope, from]));
const styleText = (doc, rules) => rules.map((rule, i) =>
  `::highlight(modu-custom-rule-${i}){${highlightDeclarations(doc, rule.css)}}`).join('\n');

// Whether the text the highlights were made for has been replaced since (page runs, text filters).
export function customHighlightsStale(doc) {
  const state = states.get(doc);
  return !!state?.painted && !state.running && state.painted.nodes.some(node => !node.isConnected);
}

// New colors for the same matches (a theme change): true when that was all there was to do.
export function restyleCustomHighlights(doc, input) {
  const painted = states.get(doc)?.painted, rules = usable(input);
  if (!painted || states.get(doc).running || painted.key !== matchKey(rules) || customHighlightsStale(doc)) return false;
  painted.style.textContent = styleText(doc, rules);
  return true;
}

// A match may start at `start`: null means the whole document, false none of it, else a Range.
export const startsInside = (range, start) =>
  start === null || start !== false && range.compareBoundaryPoints(0 /* START_TO_START */, start) >= 0;

// `startOf(from)` says where a rule with `from` starts in this document (see startsInside).
export async function applyCustomHighlights(doc, input, {
  onStatus = () => {}, startOf = () => false, timeout = 1200, match = matchRules,
} = {}) {
  const rules = usable(input);
  if (!rules.length) { clearCustomHighlights(doc); return; }
  const win = doc.defaultView;
  if (!win?.CSS?.highlights || !win.Highlight || typeof Worker === 'undefined') {
    clearCustomHighlights(doc);
    onStatus('unsupported'); return;
  }
  // The old highlights stay on the page until the new ones are ready.
  const previous = states.get(doc);
  previous?.cancel();
  const state = {painted: previous?.painted ?? null, running: true, cancel: () => {},
    cleanup: previous?.cleanup ?? (() => clearCustomHighlights(doc))};
  states.set(doc, state);
  if (!previous) win.addEventListener('pagehide', state.cleanup, {once: true});
  try {
    let groups, nodes, result, limited;
    // The page may be laid out for the first time meanwhile, which replaces its text nodes.
    for (let attempt = 0; attempt < 3; attempt++) {
      ({groups, limited} = collectHighlightGroups(doc));
      nodes = groups.flatMap(group => group.nodes.map(({node}) => node));
      result = await match(rules, groups.map(({text, title}) => ({text, title})),
        {timeout, onStart: cancel => { state.cancel = cancel; }});
      if (!result || states.get(doc) !== state) return;
      if (nodes.every(node => node.isConnected)) break;
    }
    const starts = new Map();
    const startFor = from => {
      if (typeof from !== 'string') return null;
      if (!starts.has(from)) starts.set(from, startOf(from));
      return starts.get(from);
    };
    const highlights = rules.map(() => new win.Highlight());
    for (const [r, g, start, end] of result.matches) {
      const first = groups[g].nodes.find(n => n.start <= start && n.end > start);
      const last = groups[g].nodes.find(n => n.start < end && n.end >= end);
      if (!first || !last || !first.node.isConnected || !last.node.isConnected) continue;
      const range = doc.createRange();
      range.setStart(first.node, start - first.start);
      range.setEnd(last.node, end - last.start);
      if (startsInside(range, startFor(rules[r].from))) highlights[r].add(range);
    }
    unpaint(doc, state.painted);
    const style = doc.createElement('style');
    style.textContent = styleText(doc, rules);
    const names = rules.map((_, i) => {
      const name = `modu-custom-rule-${i}`;
      // Keep search/interactive highlights (default priority 0) on top.
      highlights[i].priority = -100 + i;
      win.CSS.highlights.set(name, highlights[i]);
      return name;
    });
    (doc.head ?? doc.documentElement).append(style);
    state.painted = {names, style, nodes, key: matchKey(rules)};
    if (result.timeout || result.error) onStatus(result.timeout ? 'timeout' : 'error');
    else if (result.invalid.some(Boolean)) onStatus('invalid');
    else if (limited || result.limited) onStatus('limited');
  } catch (_) {
    if (states.get(doc) === state) onStatus('error');
  } finally {
    state.running = false;
  }
}
