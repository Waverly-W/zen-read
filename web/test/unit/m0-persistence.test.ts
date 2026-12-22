import { describe, expect, it, vi } from 'vitest';
import { queryPersistence, requestPersistence } from '../../app/m0-persistence';

describe('M0显式持久化实验（非T06）', () => {
  it('查询只读取已有授权，false是未知而不是拒绝，不调用persist', async () => {
    const storage = { persisted: vi.fn().mockResolvedValue(false), persist: vi.fn() };
    await expect(queryPersistence(storage)).resolves.toEqual({ state: 'unknown' });
    storage.persisted.mockResolvedValue(true);
    await expect(queryPersistence(storage)).resolves.toEqual({ state: 'granted' });
    expect(storage.persist).not.toHaveBeenCalled();
  });

  it('仅显式请求将false解释为拒绝，true才是已授权，保留方法接收者', async () => {
    const storage = { allowed: false, async persist() { return this.allowed; } };
    await expect(requestPersistence(storage)).resolves.toEqual({ state: 'denied' });
    storage.allowed = true;
    await expect(requestPersistence(storage)).resolves.toEqual({ state: 'granted' });
  });

  it('缺失API为不可用，异常只返回固定短码而非原始数据', async () => {
    await expect(queryPersistence(undefined)).resolves.toEqual({ state: 'unsupported' });
    await expect(requestPersistence({})).resolves.toEqual({ state: 'unsupported' });
    const storage = {
      async persisted(): Promise<boolean> { throw new Error('private-query-data'); },
      async persist(): Promise<boolean> { throw new Error('private-request-data'); },
    };
    await expect(queryPersistence(storage)).resolves.toEqual({ state: 'error', code: 'QUERY_FAILED' });
    await expect(requestPersistence(storage)).resolves.toEqual({ state: 'error', code: 'REQUEST_FAILED' });
  });
});
