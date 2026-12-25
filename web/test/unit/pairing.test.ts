import { createECDH } from 'node:crypto';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { encode } from 'uqr';
import { describe, expect, it } from 'vitest';
import type { AccountInput } from '../../src/domain/contracts';
import { createPairingKey, openMessage, pairingCode, type PairingKey } from '../../src/pairing/message';
import { pair } from '../../src/pairing/session';
import { scan, seal } from '../fixtures/pairing/phone';

const ORIGIN = 'https://zenread.magcraft.cn';
const account: AccountInput = { baseURL: 'https://nas.example.com/dav/', folder: '书/ZenRead', username: 'reader', password: 'p@ss "词" \\ 1' };
type Fixture = { code: string; session: string; webPrivateKey: string; phonePrivateKey: string; iv: string; account: AccountInput; message: string; qr: string[] };
const FILE = new URL('../fixtures/pairing/v1.json', import.meta.url);

async function fixtureKey({ webPrivateKey, session }: Pick<Fixture, 'webPrivateKey' | 'session'>): Promise<PairingKey> {
  const web = createECDH('prime256v1'); web.setPrivateKey(Buffer.from(webPrivateKey, 'base64url'));
  const point = web.getPublicKey(), part = (from: number): string => point.subarray(from, from + 32).toString('base64url');
  const privateKey = await crypto.subtle.importKey('jwk', { kty: 'EC', crv: 'P-256', d: webPrivateKey, x: part(1), y: part(33) }, { name: 'ECDH', namedCurve: 'P-256' }, false, ['deriveBits']);
  return { session, publicKey: new Uint8Array(point), privateKey };
}

describe('扫码绑定的消息格式', () => {
  it('与 Android 共用的样本能打开，内容一致', async () => {
    if (process.env.ZENREAD_UPDATE_FIXTURES || !existsSync(FILE)) {
      const fixed = { session: 'AAECAwQFBgcICQoLDA0ODw', webPrivateKey: Buffer.alloc(32, 7).toString('base64url'), phonePrivateKey: Buffer.alloc(32, 9).toString('base64url'), iv: Buffer.alloc(12, 3).toString('base64url') };
      const code = pairingCode(ORIGIN, await fixtureKey(fixed)), message = seal(scan(code), account, { privateKey: Buffer.from(fixed.phonePrivateKey, 'base64url'), iv: Buffer.from(fixed.iv, 'base64url') });
      const qr = encode(code, { ecc: 'M', border: 4 }).data.map(row => row.map(dark => dark ? '#' : ' ').join(''));
      writeFileSync(FILE, `${JSON.stringify({ code, ...fixed, account, message, qr }, null, 1)}\n`);
    }
    const fixture = JSON.parse(readFileSync(FILE, 'utf8')) as Fixture, key = await fixtureKey(fixture);
    expect(pairingCode(ORIGIN, key)).toBe(fixture.code);
    expect(await openMessage(key, fixture.message)).toEqual(fixture.account);
  });

  it('改动任何一部分、换会话或换密钥都打不开', async () => {
    const key = await createPairingKey(), good = seal(scan(pairingCode(ORIGIN, key)), account), message = JSON.parse(good) as Record<string, unknown>;
    expect(await openMessage(key, good)).toEqual(account);
    const flip = (value: unknown): string => { const bytes = Buffer.from(value as string, 'base64url'); bytes[bytes.length - 1]! ^= 1; return bytes.toString('base64url'); };
    const bad = [{ ...message, v: 2 }, { ...message, key: flip(message.key) }, { ...message, iv: flip(message.iv) }, { ...message, data: flip(message.data) }, { ...message, data: 7 }, { v: 1 }, null].map(item => JSON.stringify(item));
    for (const text of [...bad, '', 'x']) await expect(openMessage(key, text)).rejects.toThrow('PAIR_DAMAGED');
    await expect(openMessage({ ...key, session: (await createPairingKey()).session }, good)).rejects.toThrow('PAIR_DAMAGED');
    await expect(openMessage(await createPairingKey(), good)).rejects.toThrow('PAIR_DAMAGED');
  });
});

describe('等待手机', () => {
  /** Answers of the relay, in order; the last one repeats. */
  function relay(answers: (number | 'fail' | 'message')[], opened = 201) {
    const calls: string[] = []; let code = '', turn = 0;
    const send = (async (_url: string, init: RequestInit) => {
      calls.push(init.method!);
      if (init.method === 'POST') return new Response(null, { status: opened });
      if (init.method === 'DELETE') return new Response(null, { status: 204 });
      const answer = answers[Math.min(turn++, answers.length - 1)]!;
      if (answer === 'fail') throw new TypeError('network');
      return answer === 'message' ? new Response(seal(scan(code), account)) : new Response(null, { status: answer });
    }) as unknown as typeof fetch;
    const abort = new AbortController();
    const result = pair({ appOrigin: ORIGIN, signal: abort.signal, onCode: value => { code = value; }, fetch: send, every: 1, lifetime: 200 });
    return { calls, abort, result };
  }
  it('断一次网不影响，收到后解开', async () => {
    const { calls, result } = relay([204, 'fail', 204, 'message']);
    expect(await result).toEqual(account);
    expect(calls).toEqual(['POST', 'GET', 'GET', 'GET', 'GET']);
  });
  it('中转不可用、会话消失、到时间、离开页面', async () => {
    await expect(relay([204], 502).result).rejects.toThrow('PAIR_OFFLINE');
    await expect(relay([204, 404]).result).rejects.toThrow('PAIR_EXPIRED');
    const late = relay([204]);
    await expect(late.result).rejects.toThrow('PAIR_EXPIRED');
    expect(late.calls.at(-1)).toBe('DELETE');
    const left = relay([204]);
    left.abort.abort(new DOMException('Closed', 'AbortError'));
    await expect(left.result).rejects.toMatchObject({ name: 'AbortError' });
  });
});
