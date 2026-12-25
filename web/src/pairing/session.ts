// One QR code: opens a session on the relay (deploy/pair/relay.py) and waits for the phone.
import type { AccountInput } from '../domain/contracts';
import { createPairingKey, openMessage, pairingCode } from './message';

/** The relay forgets a session after two minutes; stop a little earlier than that. */
const LIFETIME = 115_000, EVERY = 1500, REQUEST_MS = 10_000;
export type PairingOptions = { appOrigin: string; signal: AbortSignal; onCode: (code: string) => void; fetch?: typeof fetch; every?: number; lifetime?: number };

/** Resolves with the account the phone sent. Throws PAIR_OFFLINE, PAIR_EXPIRED, PAIR_DAMAGED or an AbortError. */
export async function pair({ appOrigin, signal, onCode, fetch: send = (input, init) => fetch(input, init), every = EVERY, lifetime = LIFETIME }: PairingOptions): Promise<AccountInput> {
  const key = await createPairingKey(), url = `${appOrigin}/pair/v1/${key.session}`;
  const request = (method: string, stop: AbortSignal): Promise<Response> => send(url, { method, credentials: 'omit', redirect: 'error', cache: 'no-store', signal: AbortSignal.any([stop, AbortSignal.timeout(REQUEST_MS)]) });
  signal.throwIfAborted();
  const opened = await request('POST', signal).catch(() => null);
  let taken = false;
  try {
    signal.throwIfAborted();
    if (opened?.status !== 201) throw new Error('PAIR_OFFLINE');
    onCode(pairingCode(appOrigin, key));
    const until = Date.now() + lifetime;
    while (Date.now() < until) {
      await sleep(every, signal);
      // One failed question means nothing: the code stays valid while the network recovers.
      const answer = await request('GET', signal).catch(() => null);
      signal.throwIfAborted();
      if (answer?.status === 404) break;
      if (answer?.status !== 200) continue;
      taken = true;
      return await openMessage(key, await answer.text().catch(() => ''));
    }
    throw new Error('PAIR_EXPIRED');
  } finally {
    // So that the phone hears "expired" instead of sending to a page that is gone.
    if (!taken && opened?.status === 201) void send(url, { method: 'DELETE', credentials: 'omit', keepalive: true }).catch(() => {});
  }
}
function sleep(ms: number, signal: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    const stop = (): void => { clearTimeout(timer); reject(signal.reason as Error); };
    const timer = setTimeout(() => { signal.removeEventListener('abort', stop); resolve(); }, ms);
    signal.addEventListener('abort', stop, { once: true });
  });
}
