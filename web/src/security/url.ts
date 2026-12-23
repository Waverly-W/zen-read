import { failure, type Result } from './limits';
export type NormalizedAccount = Readonly<{
  identityVersion: 1; canonicalBaseURL: string; canonicalFolder: string;
  username: string; identityTuple: string;
}>;
const control = /[\x00-\x1f\x7f]/;
const badRaw = (s: string) => s.trim() !== s || control.test(s) || s.includes('\\');
function validSegment(segment: string): boolean {
  return segment.length > 0 && segment !== '.' && segment !== '..' && !/[\\/%?#]/.test(segment) && !control.test(segment);
}
// Development builds talk to the test server on this machine; no other plain HTTP is accepted.
const LOOPBACK = /^http:\/\/localhost:\d{2,5}(?:\/|$)/;
export function normalizeAccountInput(input: { baseURL: string; folder: string; username: string }, options: { loopback?: boolean } = {}): Result<NormalizedAccount> {
  const { baseURL, folder, username } = input;
  if (typeof baseURL !== 'string' || typeof folder !== 'string' || typeof username !== 'string' || baseURL.length > 4096 || folder.length > 1024 || username.length > 256 || !username || control.test(username)) return failure('INVALID_ACCOUNT');
  if (badRaw(baseURL) || /[?#]/.test(baseURL) || !(/^https:\/\//i.test(baseURL) || (options.loopback === true && LOOPBACK.test(baseURL)))) return failure('INVALID_BASE_URL');
  const authorityEnd = baseURL.indexOf('/', baseURL.indexOf('://') + 3);
  const authority = authorityEnd < 0 ? baseURL.slice(baseURL.indexOf('://') + 3) : baseURL.slice(baseURL.indexOf('://') + 3, authorityEnd);
  if (!authority || authority.includes('@')) return failure('INVALID_BASE_URL');
  const path = authorityEnd < 0 ? '/' : baseURL.slice(authorityEnd);
  if (path.includes('//')) return failure('INVALID_BASE_PATH');
  for (const segment of path.split('/')) {
    if (segment === '.' || segment === '..' || /%(?![0-9a-f]{2})/i.test(segment) || /%(?:2e|2f|5c|25|0[0-9a-f]|1[0-9a-f]|7f)/i.test(segment)) return failure('INVALID_BASE_PATH');
    try { decodeURIComponent(segment); } catch { return failure('INVALID_BASE_PATH'); }
  }
  const parts = folder === '' ? [] : folder.split('/');
  if (!parts.every(validSegment)) return failure('INVALID_FOLDER');
  try {
    const url = new URL(baseURL);
    if ((url.protocol !== 'https:' && options.loopback !== true) || url.username || url.password || !url.hostname) return failure('INVALID_BASE_URL');
    const canonicalBaseURL = url.href.replace(/%[0-9a-f]{2}/gi, s => s.toUpperCase()).replace(/\/?$/, '/');
    const canonicalFolder = parts.map(s => encodeURIComponent(s)).join('/');
    const identityTuple = JSON.stringify([canonicalBaseURL, canonicalFolder, username]);
    return { ok: true, value: { identityVersion: 1, canonicalBaseURL, canonicalFolder, username, identityTuple } };
  } catch { return failure('INVALID_ACCOUNT'); }
}
export function resolveDavPath(normalized: NormalizedAccount, segments: readonly string[]): Result<string> {
  if (!Array.isArray(segments) || segments.length > 64 || !segments.every(s => typeof s === 'string' && s.length <= 1024 && validSegment(s))) return failure('INVALID_SEGMENT');
  try {
    // Recheck the public object rather than trusting a structural TS annotation.
    const base = new URL(normalized.canonicalBaseURL);
    // An http root can only come from normalizeAccountInput's loopback option.
    const loopback = LOOPBACK.test(normalized.canonicalBaseURL);
    if ((base.protocol !== 'https:' && !loopback) || base.username || base.password || base.search || base.hash || !base.pathname.endsWith('/')) return failure('INVALID_ROOT');
    const folderParts = normalized.canonicalFolder ? normalized.canonicalFolder.split('/').map(s => decodeURIComponent(s)) : [];
    const checked = normalizeAccountInput({ baseURL: normalized.canonicalBaseURL, folder: folderParts.join('/'), username: normalized.username }, { loopback });
    if (!checked.ok || checked.value.identityTuple !== normalized.identityTuple || checked.value.canonicalFolder !== normalized.canonicalFolder || checked.value.canonicalBaseURL !== normalized.canonicalBaseURL) return failure('INVALID_ROOT');
    const root = normalized.canonicalBaseURL + (normalized.canonicalFolder ? normalized.canonicalFolder + '/' : '');
    const resolved = new URL(root + segments.map(s => encodeURIComponent(s)).join('/'));
    if (resolved.origin !== base.origin || !resolved.href.startsWith(root)) return failure('OUTSIDE_ROOT');
    return { ok: true, value: resolved.href };
  } catch { return failure('INVALID_SEGMENT'); }
}
export function parseExternalLink(raw: string): Result<string> {
  if (typeof raw !== 'string' || raw.length > 16384 || badRaw(raw) || !/^https?:\/\//i.test(raw)) return failure('INVALID_EXTERNAL_LINK');
  try {
    const authority = raw.slice(raw.indexOf('://') + 3).split(/[/?#]/, 1)[0]!;
    const url = new URL(raw);
    if (authority.includes('@') || url.username || url.password || !['http:', 'https:'].includes(url.protocol)) return failure('INVALID_EXTERNAL_LINK');
    return { ok: true, value: url.href };
  } catch { return failure('INVALID_EXTERNAL_LINK'); }
}
