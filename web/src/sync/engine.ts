// One synchronization of one account, after data/sync `SyncEngine.kt` in reduced form: read and
// verify everything, apply it in one transaction, then publish what was changed here.
//
// It publishes only rows written on this device and only of the kinds in `WRITABLE`. Rows it
// does not understand are kept and never sent back. It never deletes, compacts or repairs
// anything in the cloud, and any doubt about completeness stops before the first change.
import { FORMAT, SEGMENT_FORMAT, VERSION, segmentDigest } from '@zen-read/sync-core/layout';
import { compare, merge } from '@zen-read/sync-core/merge';
import { encodable, recordKey, validated } from '@zen-read/sync-core/record';
import type { SyncPhase, SyncSummary } from '../domain/contracts';
import type { SyncRecord } from '../domain/projection';
import { LIMITS } from '../security/limits';
import { sha256 } from '../security/digest';
import type { LibraryStorage } from '../storage/storage';
import type { Transport } from './dav';
import { SyncFailure } from './failure';
import { WRITABLE } from './writable-kinds';

const ROOT = ['ZenRead', 'v1'], LOG = [...ROOT, 'log'];
const READ_ATTEMPTS = 3, CONCURRENCY = 4;
export type EngineContext = {
  storage: LibraryStorage; transport: Transport; ws: string; signal: AbortSignal;
  clock?: () => number; onPhase?: (phase: SyncPhase, done?: number, total?: number) => void;
};

/** Reads the format marker; false when the folder holds no Zen Read data yet. Creates nothing. */
export async function checkManifest(transport: Transport): Promise<boolean> {
  const bytes = await transport.read([...ROOT, 'manifest.json'], 64 * 1024);
  if (!bytes) return false;
  const manifest = parseJson(bytes, 'manifest.json');
  if (manifest.format !== FORMAT) throw new SyncFailure('NOT_ZEN_READ');
  requireVersion(manifest.version, 'manifest.json');
  return true;
}

export async function synchronize(context: EngineContext): Promise<SyncSummary> {
  const { storage, transport, ws, signal } = context;
  const phase = context.onPhase ?? (() => {}), guard = (): void => signal.throwIfAborted();
  phase('checking');
  if (!await checkManifest(transport)) return { cloudEmpty: true, published: 0, books: 0 };

  const captured = await storage.capturePending(ws), head = await storage.head(ws);
  const remote = await readLog(context, head?.complete ? head.segments : null);
  phase('applying');
  let books: number;
  if (remote) books = (await storage.applyRemote(ws, remote, captured, guard)).books;
  else books = await storage.confirmUnchanged(ws, guard);

  // Everything the cloud already covers has left the queue; what remains has to be sent.
  const waiting = (await storage.publishable(ws, await storage.capturePending(ws))).filter(item => WRITABLE.has(item.kind));
  if (!waiting.length) return { cloudEmpty: false, published: 0, books };
  const records = [...(merge(waiting.map(item => item.record)) as Map<string, SyncRecord>).values()];
  phase('publishing');
  const segment = await publish(context, records);
  phase('confirming');
  await storage.confirmPublished(ws, segment, waiting, guard);
  return { cloudEmpty: false, published: records.length, books };
}

/** The merge of every segment, or null when the cloud lists exactly the ones already applied. */
async function readLog({ storage, transport, ws, signal, onPhase }: EngineContext, known: string[] | null): Promise<{ records: Map<string, SyncRecord>; segments: string[] } | null> {
  for (let attempt = 0; attempt < READ_ATTEMPTS; attempt++) {
    onPhase?.('listing');
    const listing = await transport.list(LOG);
    if (!listing) throw new SyncFailure('LOG_MISSING');
    const digests = listing.filter(entry => !entry.directory).map(entry => segmentDigest(entry.name)).filter((digest): digest is string => digest !== null);
    // A log that had segments never becomes empty by itself; do not mistake a fault for deletion.
    if (known?.length && !digests.length) throw new SyncFailure('LOG_MISSING');
    if (known && known.length === digests.length && digests.every(digest => known.includes(digest))) return null;
    const records = new Map<string, SyncRecord>();
    let next = 0, done = 0, total = 0, vanished = false;
    const worker = async (): Promise<void> => {
      while (next < digests.length && !vanished) {
        const digest = digests[next++]!;
        signal.throwIfAborted();
        let bytes = await storage.segment(ws, digest);
        if (!bytes) {
          bytes = await transport.read([...LOG, `${digest}.json`], LIMITS.segmentBytes);
          // Compacted by the phone while we were reading: its replacement is in the next listing.
          if (!bytes) { vanished = true; return; }
          if (await sha256(bytes) !== digest) throw new SyncFailure('SEGMENT_CORRUPT', digest.slice(0, 12));
          parseSegment(bytes, digest);
          signal.throwIfAborted();
          await storage.putSegment(ws, digest, bytes);
        }
        total += bytes.byteLength;
        if (total > LIMITS.snapshotBytes) throw new SyncFailure('SNAPSHOT_TOO_LARGE');
        merge(parseSegment(bytes, digest), records);
        if (records.size > LIMITS.snapshotRecords) throw new SyncFailure('SNAPSHOT_TOO_LARGE');
        onPhase?.('reading', ++done, digests.length);
      }
    };
    const results = await Promise.allSettled(Array.from({ length: Math.min(CONCURRENCY, digests.length) }, worker));
    const failed = results.find(result => result.status === 'rejected');
    if (failed) throw failed.reason;
    if (!vanished) return { records, segments: digests };
  }
  throw new SyncFailure('CLOUD_CHANGING');
}

async function publish({ storage, transport, ws, clock = Date.now }: EngineContext, records: SyncRecord[]): Promise<{ digest: string; records: SyncRecord[] }> {
  const workspace = await storage.workspace(ws);
  if (!workspace) throw new SyncFailure('CANCELLED');
  const sorted = records.map(record => encodable(record) as SyncRecord).sort((a, b) => a.kind < b.kind ? -1 : a.kind > b.kind ? 1 : a.id < b.id ? -1 : 1);
  const bytes = new TextEncoder().encode(JSON.stringify({ format: SEGMENT_FORMAT, version: VERSION, device: workspace.device, createdAt: clock(), records: sorted }));
  const digest = await sha256(bytes.buffer);
  await transport.add(LOG, `${digest}.json`, bytes);
  // A success status is not proof. Only what can be read back counts as being in the cloud.
  const stored = await transport.read([...LOG, `${digest}.json`], LIMITS.segmentBytes);
  if (!stored || await sha256(stored) !== digest) throw new SyncFailure('PUBLISH_UNCONFIRMED');
  await storage.putSegment(ws, digest, stored);
  const confirmed = parseSegment(stored, digest), keys = new Set(confirmed.map(recordKey));
  if (!sorted.every(record => keys.has(recordKey(record)) && confirmed.some(item => recordKey(item) === recordKey(record) && compare(item, record) === 0))) throw new SyncFailure('PUBLISH_UNCONFIRMED');
  return { digest, records: confirmed };
}

function parseJson(bytes: ArrayBuffer, name: string): Record<string, unknown> {
  try {
    const value: unknown = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(bytes));
    if (value && typeof value === 'object' && !Array.isArray(value)) return value as Record<string, unknown>;
  } catch { /* reported below */ }
  throw new SyncFailure('UNREADABLE', name);
}
function requireVersion(version: unknown, name: string): void {
  const value = version ?? VERSION;
  if (!Number.isInteger(value)) throw new SyncFailure('UNREADABLE', name);
  if ((value as number) > VERSION) throw new SyncFailure('NEWER_VERSION', name);
}
function parseSegment(bytes: ArrayBuffer, digest: string): SyncRecord[] {
  const name = digest.slice(0, 12), segment = parseJson(bytes, name);
  if (segment.format !== SEGMENT_FORMAT || !Array.isArray(segment.records)) throw new SyncFailure('UNREADABLE', name);
  requireVersion(segment.version, name);
  return segment.records.map(raw => {
    const record = validated(raw) as SyncRecord | null;
    if (!record) throw new SyncFailure('UNREADABLE', name);
    return record;
  });
}
