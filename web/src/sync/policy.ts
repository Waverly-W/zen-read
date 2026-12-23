// Request brake for one account, with the rules of the app and the CLI: after 429/503 nothing is
// sent until the server's Retry-After, or an exponential backoff, has passed. The state is
// stored, so reloading the page does not lift it.
import type { PolicyRow } from '../storage/schema';
import { SyncFailure } from './failure';

const WINDOW = 30 * 60_000, MAX_BACKOFF = 30 * 60_000, MAX_RETRY_AFTER = 7 * 24 * 3600_000;
export const isJianguoyun = (host: string): boolean => /(?:^|\.)jianguoyun\.com\.?$/i.test(host);

export class RequestPolicy {
  private readonly requests: number[] = [];
  private readonly limited: boolean;
  constructor(readonly state: PolicyRow, host: string, private readonly save: (state: PolicyRow) => Promise<void>, private readonly clock: () => number = Date.now, private readonly random: () => number = Math.random) {
    this.limited = isJianguoyun(host);
  }
  beforeRequest(): void {
    const now = this.clock();
    if (this.state.blockedUntil > now) throw this.failure();
    if (!this.limited) return;
    // Jianguoyun allows 600 requests per half hour; leave room for the phone.
    while (this.requests.length && this.requests[0]! <= now - WINDOW) this.requests.shift();
    if (this.requests.length >= 480) throw new SyncFailure('RATE_LIMITED', String(this.requests[0]! + WINDOW));
    this.requests.push(now);
  }
  async observe(status: number, retryAfter: string | null): Promise<void> {
    if (status !== 429 && status !== 503) return;
    const now = this.clock(), { state } = this;
    if (now - state.lastBusy > WINDOW) state.failures = 0;
    if (state.blockedUntil <= now) state.failures++;
    state.lastBusy = now;
    const base = this.limited ? 300_000 : 60_000;
    const backoff = Math.min(base * 2 ** Math.min(Math.max(state.failures - 1, 0), 5), MAX_BACKOFF) * (1 + this.random() * 0.2);
    state.blockedUntil = Math.max(state.blockedUntil, now + backoff, retryTime(retryAfter, now) ?? 0);
    await this.save(state);
  }
  /** The detail is the time, in milliseconds, when requests may start again. */
  failure(): SyncFailure { return new SyncFailure('RATE_LIMITED', String(Math.round(this.state.blockedUntil))); }
  async setMoveSupported(supported: boolean): Promise<void> {
    if (this.state.moveSupported === supported) return;
    this.state.moveSupported = supported;
    await this.save(this.state);
  }
}
function retryTime(value: string | null, now: number): number | null {
  const text = value?.trim() ?? '';
  if (/^\d+$/.test(text)) return now + Math.min(Number(text) * 1000, MAX_RETRY_AFTER);
  const date = text ? Date.parse(text) : NaN;
  return Number.isNaN(date) ? null : Math.min(date, now + MAX_RETRY_AFTER);
}
