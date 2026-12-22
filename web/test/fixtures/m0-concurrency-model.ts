import { merge, recordKey } from '@zen-read/sync-core';

// M0 executable contract ONLY, NOT product store/sync implementation.
// Immutable values model future schema semantics; no I/O, transactions or network success oracle.
export type Record = Readonly<{
  kind: string; id: string; updatedAt: number; device: string; deleted: boolean;
  data: Readonly<{ location: string; progress: number }>;
}>;
export type Pending = Readonly<{ ws: string; kind: string; id: string; versionId: string; record: Record }>;
export type Token = Readonly<{ ws: string; revision: number; generation: number; entries: readonly Pending[] }>;
export type Partition = Readonly<{ ws: string; generation: number; records: readonly Record[] }>;
export type Outcome = 'confirmed' | 'failed' | 'unknown';

export function pending(ws: string, versionId: string, record: Record): Pending {
  const immutable = Object.freeze({ ...record, data: Object.freeze({ ...record.data }) });
  return Object.freeze({ ws, kind: record.kind, id: record.id, versionId, record: immutable });
}

export function capture(rows: readonly Pending[], ws: string, revision: number, generation: number): Token {
  const entries = Object.freeze(rows.filter(row => row.ws === ws).map(row => pending(ws, row.versionId, row.record)));
  return Object.freeze({ ws, revision, generation, entries });
}

export function confirm(rows: readonly Pending[], token: Token, outcome: Outcome): readonly Pending[] {
  if (outcome !== 'confirmed') return rows;
  return Object.freeze(rows.filter(row => !token.entries.some(sent =>
    sent.ws === row.ws && sent.kind === row.kind && sent.id === row.id && sent.versionId === row.versionId)));
}

// The destination is explicitly fixed by ws+generation; never redirect through a global current account.
export function apply(target: Partition, token: Token, remote: readonly Record[]) {
  if (target.ws !== token.ws || target.generation !== token.generation) {
    return { accepted: false as const, partition: target };
  }
  const records = Object.freeze([...merge(remote, new Map(target.records.map(row => [recordKey(row), row]))).values()]);
  return { accepted: true as const, partition: Object.freeze({ ...target, records }) };
}
