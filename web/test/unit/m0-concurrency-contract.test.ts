import { describe, expect, it } from 'vitest';
import { compare, merge, progressRecord, recordKey } from '@zen-read/sync-core';
import { apply, capture, confirm, pending, type Partition } from '../fixtures/m0-concurrency-model';

// M0 schema/concurrency executable contract, NOT implemented product sync.
// These pure vectors do NOT prove T06 transaction atomicity or T07 store/network integration.
const hash = 'a'.repeat(64);
const account = 'account:alice';
const local = 'local';
const progress = (updatedAt: number, fraction: number, device = 'device-a') => progressRecord({
  book: hash, location: `epubcfi(/6/${updatedAt * 2})`, progress: fraction, updatedAt, device,
});

describe('M0纯合同向量（非产品store/sync，不解除T05 blocked）', () => {
  it('S捕获后同key编辑为S′：只确认S的exact version，保留S′及其他key', () => {
    const sent = pending(account, 'v1', progress(1, 0.1));
    const S = capture([sent], account, 10, 1);
    const edited = pending(account, 'v2', progress(2, 0.2));
    const other = pending(account, 'v1', { ...progress(3, 0.3), id: 'b'.repeat(64) });
    expect(recordKey(sent.record)).toBe(recordKey(edited.record));
    expect(S).toMatchObject({ ws: account, revision: 10, generation: 1, entries: [sent] });
    expect(confirm([sent, edited, other], S, 'confirmed')).toEqual([edited, other]);
    // A latest-version-only pending representation must also retain the replacement.
    expect(confirm([edited, other], S, 'confirmed')).toEqual([edited, other]);
    expect(S.entries[0].record.data.progress).toBe(0.1);
    expect(Object.isFrozen(S)).toBe(true);
    expect(Object.isFrozen(S.entries)).toBe(true);
    expect(Object.isFrozen(S.entries[0])).toBe(true);
    expect(Object.isFrozen(S.entries[0].record)).toBe(true);
    expect(Object.isFrozen(S.entries[0].record.data)).toBe(true);
  });

  it('unknown网络结果不prune：超时/丢失响应不是已确认提交', () => {
    const rows = [pending(account, 'v1', progress(1, 0.1))];
    const S = capture(rows, account, 10, 1);
    expect(confirm(rows, S, 'unknown')).toBe(rows);
    expect(rows).toEqual(S.entries);
  });

  it('失败保留，重试成功只删已捕获版本，重复确认幂等且不删后续编辑', () => {
    const sent = pending(account, 'v1', progress(1, 0.1));
    const edited = pending(account, 'v2', progress(2, 0.2));
    const rows = [sent, edited];
    const S = capture([sent], account, 10, 1);
    const failed = confirm(rows, S, 'failed');
    expect(failed).toBe(rows);
    const confirmed = confirm(failed, S, 'confirmed');
    expect(confirmed).toEqual([edited]);
    expect(confirm(confirmed, S, 'confirmed')).toEqual(confirmed);
    expect(confirm(confirmed, S, 'unknown')).toEqual([edited]);
  });

  it('镜像apply期间local newer按真实compare/merge获胜，不被旧record覆盖', () => {
    const old = progress(1, 0.123456, 'remote');
    const newer = progress(2, 0.8, 'local');
    expect(old.data.progress).toBe(0.1235); // real progressRecord schema normalization
    expect(compare(newer, old)).toBeGreaterThan(0);
    expect(compare(old, newer)).toBeLessThan(0);
    const target: Partition = { ws: account, generation: 1, records: [newer] };
    const S = capture([pending(account, 'v1', old)], account, 10, 1);
    const result = apply(target, S, [old]);
    expect(result.accepted).toBe(true);
    expect(result.partition.records).toEqual([newer]);
    expect([...merge([newer, old]).values()]).toEqual([newer]);
    expect([...merge([old, newer]).values()]).toEqual([newer]);
    expect(target.records).toEqual([newer]);
    expect(apply({ ...target, records: [old] }, S, [newer]).partition.records).toEqual([newer]);
  });

  it('旧ws/generation结果切换后reject，既不写回旧分区也不自动转投新account', () => {
    const old = progress(1, 0.1);
    const remote = progress(3, 0.9);
    const S = capture([pending(account, 'v1', old)], account, 10, 1);
    const invalidTargets: Partition[] = [
      { ws: account, generation: 2, records: [old] }, // same ws, invalidated generation
      { ws: 'account:bob', generation: 1, records: [old] }, // ws mismatch alone
      { ws: 'account:bob', generation: 2, records: [old] },
    ];
    for (const target of invalidTargets) {
      const result = apply(target, S, [remote]);
      expect(result).toEqual({ accepted: false, partition: target });
      expect(result.partition).toBe(target);
      expect(target.records).toEqual([old]);
    }
  });

  it('local与account同hash仍是独立分区：capture/confirm/apply均不跨ws合并', () => {
    const localRow = pending(local, 'v1', progress(9, 0.9));
    const accountRow = pending(account, 'v1', progress(1, 0.1));
    expect(recordKey(localRow.record)).toBe(recordKey(accountRow.record));
    const rows = [localRow, accountRow];
    const S = capture(rows, account, 10, 1);
    expect(S.entries).toEqual([accountRow]);
    expect(confirm(rows, S, 'confirmed')).toEqual([localRow]);
    const localPartition: Partition = { ws: local, generation: 1, records: [localRow.record] };
    const accountPartition: Partition = { ws: account, generation: 1, records: [accountRow.record] };
    const remote = progress(2, 0.2);
    const applied = apply(accountPartition, S, [remote]);
    expect(applied.accepted).toBe(true);
    expect(applied.partition.records).toEqual([remote]); // local's newer value was never mixed in
    expect(localPartition.records).toEqual([localRow.record]);
    expect(apply(localPartition, S, [remote])).toEqual({ accepted: false, partition: localPartition });
    expect(accountPartition.records).toEqual([accountRow.record]);
  });
});
