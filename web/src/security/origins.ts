import { failure, type Result } from './limits.ts';
export type PublicOrigins = { appOrigin: string; readerOrigin: string };
// The app shares its origin with the landing page, so it lives under a path. The reader
// must stay on an origin of its own (a path is no isolation) and owns that whole origin.
export const APP_BASE = '/app/';
export const sideBase = (side: 'app' | 'reader'): string => side === 'app' ? APP_BASE : '/';
export function parsePublicOrigins(input: { mode: string; appOrigin?: string; readerOrigin?: string }): Result<PublicOrigins> {
  const { mode } = input;
  if (mode !== 'development' && mode !== 'production') return failure('INVALID_MODE');
  const appOrigin = input.appOrigin ?? (mode === 'development' ? 'http://localhost:4173' : '');
  const readerOrigin = input.readerOrigin ?? (mode === 'development' ? 'http://localhost:4174' : '');
  if (mode === 'development') return appOrigin === 'http://localhost:4173' && readerOrigin === 'http://localhost:4174'
    ? { ok: true, value: { appOrigin, readerOrigin } } : failure('INVALID_DEV_ORIGINS');
  try {
    for (const raw of [appOrigin, readerOrigin]) {
      if (/[\x00-\x20\x7f\\@?#]/.test(raw)) return failure('INVALID_ORIGIN');
      const url = new URL(raw);
      if (url.protocol !== 'https:' || raw !== url.origin) return failure('INVALID_ORIGIN');
    }
    if (appOrigin === readerOrigin) return failure('SAME_ORIGIN');
    return { ok: true, value: { appOrigin, readerOrigin } };
  } catch { return failure('INVALID_ORIGIN'); }
}
// Independent of payload parsing: the caller must also compare protocol/buildId and
// require exactly one transferred port on reader-init before binding that port.
export function isExpectedWindowEvent(event: { origin: string; source: unknown }, expectedOrigin: string, expectedWindow: unknown): boolean {
  return expectedWindow != null && event.origin === expectedOrigin && event.source === expectedWindow;
}
