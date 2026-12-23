import type { WriterToken } from '../domain/contracts';

export type LockManagerLike = { request<T>(name: string, options: { mode: 'exclusive'; ifAvailable: true }, callback: (lock: object | null) => Promise<T>): Promise<T> };
/** Runs `task` holding `name`; null when another tab holds it or the browser has no Web Locks. */
export async function withLock<T>(locks: LockManagerLike | undefined, name: string, task: () => Promise<T>): Promise<{ value: T } | null> {
  if (!locks) return null;
  return locks.request(name, { mode: 'exclusive', ifAvailable: true }, async lock => lock ? { value: await task() } : null);
}
/**
 * The right to write one book's reading data, held until released or the tab closes. Null means
 * read only: there is no substitute for a real lock, so none is invented.
 */
export async function acquireWriter(locks: LockManagerLike | undefined, ws: string, book: string): Promise<WriterToken | null> {
  if (!locks) return null;
  let release = (): void => {};
  const released = new Promise<void>(resolve => { release = resolve; });
  let active = false;
  let done: Promise<unknown> = Promise.resolve();
  const acquired = await new Promise<boolean>((resolve, reject) => {
    done = locks.request(`zenread:writer:${ws}:${book}`, { mode: 'exclusive', ifAvailable: true }, async lock => {
      resolve(lock !== null);
      if (lock) await released;
    });
    done.catch(reject);
  });
  if (!acquired) { await done; return null; }
  active = true;
  return Object.freeze({ ws, book, get active() { return active; }, async release() { active = false; release(); await done; } });
}
