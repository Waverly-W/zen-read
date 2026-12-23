export const LIMITS = Object.freeze({
  fileBytes: 100 * 1024 * 1024, coverBytes: 20 * 1024 * 1024,
  cfi: 16 * 1024, text: 16 * 1024, note: 64 * 1024,
  totalText: 1024 * 1024, search: 512, searchHits: 100,
  segmentBytes: 64 * 1024 * 1024, snapshotBytes: 128 * 1024 * 1024, snapshotRecords: 200_000,
  toc: 10_000, tocDepth: 16, marks: 10_000, nodes: 100_000,
  handshakeMs: 30_000, commandMs: 10_000, openMs: 30_000,
  maxSessionRequests: 10_000,
});
export type Result<T> = { ok: true; value: T } | { ok: false; code: string };
export const failure = (code: string): { ok: false; code: string } => ({ ok: false, code });
