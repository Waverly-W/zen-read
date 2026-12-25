import { useSyncExternalStore } from 'react';

// Only opaque ids appear in the address: no account names, paths or titles.
export type Route =
  | { page: 'library'; ws: string | null }
  | { page: 'notes'; ws: string }
  | { page: 'read'; ws: string; book: string; annotation: string | null }
  | { page: 'connect' } | { page: 'settings' } | { page: 'pair' };
const WORKSPACE = /^(?:(?:local|backup):[0-9a-f-]{36}|account:[0-9a-f]{64})$/, HASH = /^[0-9a-f]{64}$/;

export function parseRoute(hash: string): Route {
  let parts: string[];
  try { parts = hash.replace(/^#\/?/, '').split('/').map(decodeURIComponent); } catch { parts = []; }
  const [page, ws = '', book = '', annotation = ''] = parts, known = WORKSPACE.test(ws);
  if (page === 'connect' || page === 'settings' || page === 'pair') return { page };
  if (page === 'notes' && known) return { page, ws };
  if (page === 'read' && known && HASH.test(book)) return { page, ws, book, annotation: /^[0-9a-f-]{36}$/i.test(annotation) ? annotation : null };
  return { page: 'library', ws: known ? ws : null };
}
export function href(route: Route): string {
  switch (route.page) {
    case 'library': return route.ws ? `#/library/${encodeURIComponent(route.ws)}` : '#/library';
    case 'notes': return `#/notes/${encodeURIComponent(route.ws)}`;
    case 'read': return `#/read/${encodeURIComponent(route.ws)}/${route.book}${route.annotation ? `/${route.annotation}` : ''}`;
    default: return `#/${route.page}`;
  }
}
export function navigate(route: Route, replace = false): void {
  if (replace) { history.replaceState(null, '', href(route)); window.dispatchEvent(new HashChangeEvent('hashchange')); } else location.hash = href(route);
}
let cached: { hash: string; route: Route } | undefined;
function current(): Route { if (cached?.hash !== location.hash) cached = { hash: location.hash, route: parseRoute(location.hash) }; return cached.route; }
export function useRoute(): Route {
  return useSyncExternalStore(listener => { window.addEventListener('hashchange', listener); return () => window.removeEventListener('hashchange', listener); }, current);
}
