// When to synchronize without being asked: after connecting, when the page or the network comes
// back, and a while after the last page turn. Never on a timer while nothing happens.
import type { LibraryClient } from './client';

const RESUME_AFTER = 5 * 60_000, AFTER_READING = 20_000;
export class AutoSync {
  private readonly last = new Map<string, number>();
  private readonly timers = new Map<string, number>();
  constructor(private readonly client: LibraryClient) {
    const resume = (): void => { if (document.visibilityState === 'visible') for (const [ws, at] of this.last) if (Date.now() - at > RESUME_AFTER) this.now(ws); };
    document.addEventListener('visibilitychange', resume);
    window.addEventListener('online', () => { for (const ws of this.last.keys()) this.now(ws); });
  }
  now(ws: string): void {
    clearTimeout(this.timers.get(ws)); this.timers.delete(ws);
    if (!this.client.isConnected(ws)) return;
    this.last.set(ws, Date.now());
    // A run already under way may have collected its rows before the latest page turn.
    const late = this.client.isSyncing(ws);
    void this.client.sync(ws).then(result => { if (late && result.ok) void this.client.sync(ws); });
  }
  afterReading(ws: string): void {
    if (!this.client.isConnected(ws)) return;
    clearTimeout(this.timers.get(ws));
    this.timers.set(ws, window.setTimeout(() => this.now(ws), AFTER_READING));
  }
}
