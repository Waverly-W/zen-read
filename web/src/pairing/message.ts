// What passes between the phone and this page, version 1. The same rules in Kotlin:
// data/sync/.../pairing/PairingMessage.kt; both are tested against test/fixtures/pairing/v1.json.
//
// The QR code carries a session name and this page's one-time public key (ECDH P-256). The phone
// answers with its own one-time public key and the account, sealed with AES-256-GCM. Only the
// holder of the private key, this page, can open it: not the relay, nor whoever sees the code.
import type { AccountInput } from '../domain/contracts';

const CURVE = { name: 'ECDH', namedCurve: 'P-256' } as const, LABEL = 'zen-read pair v1';
const utf8 = (text: string): Uint8Array<ArrayBuffer> => new TextEncoder().encode(text);
const concat = (...parts: Uint8Array[]): Uint8Array<ArrayBuffer> => { const all = new Uint8Array(parts.reduce((sum, part) => sum + part.length, 0)); let at = 0; for (const part of parts) { all.set(part, at); at += part.length; } return all; };
export const toBase64 = (bytes: Uint8Array): string => btoa(String.fromCharCode(...bytes)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const fromBase64 = (value: unknown, length?: number): Uint8Array<ArrayBuffer> => {
  if (typeof value !== 'string' || !/^[\w-]+$/.test(value)) throw new Error('PAIR_DAMAGED');
  const bytes = Uint8Array.from(atob(value.replace(/-/g, '+').replace(/_/g, '/')), char => char.charCodeAt(0));
  if (length !== undefined && bytes.length !== length) throw new Error('PAIR_DAMAGED');
  return bytes;
};

export type PairingKey = { session: string; publicKey: Uint8Array<ArrayBuffer>; privateKey: CryptoKey };
export async function createPairingKey(): Promise<PairingKey> {
  const pair = await crypto.subtle.generateKey(CURVE, false, ['deriveBits']);
  return { session: toBase64(crypto.getRandomValues(new Uint8Array(16))), publicKey: new Uint8Array(await crypto.subtle.exportKey('raw', pair.publicKey)), privateKey: pair.privateKey };
}
/** The text of the QR code. A camera app that opens it as a link lands on a page that explains it. */
export const pairingCode = (appOrigin: string, key: PairingKey): string => `${appOrigin}/app/#/pair/1.${key.session}.${toBase64(key.publicKey)}`;

/** Opens the phone's message; throws PAIR_DAMAGED unless every part of it is right. */
export async function openMessage(key: PairingKey, text: string): Promise<AccountInput> {
  try {
    const message = JSON.parse(text) as Record<string, unknown>;
    if (message.v !== 1) throw new Error('PAIR_DAMAGED');
    const phone = fromBase64(message.key, 65), iv = fromBase64(message.iv, 12), data = fromBase64(message.data), name = utf8(key.session);
    const shared = await crypto.subtle.deriveBits({ name: 'ECDH', public: await crypto.subtle.importKey('raw', phone, CURVE, false, []) }, key.privateKey, 256);
    const aes = await crypto.subtle.deriveKey(
      { name: 'HKDF', hash: 'SHA-256', salt: name, info: concat(utf8(LABEL), key.publicKey, phone) },
      await crypto.subtle.importKey('raw', shared, 'HKDF', false, ['deriveKey']), { name: 'AES-GCM', length: 256 }, false, ['decrypt']);
    const plain = await crypto.subtle.decrypt({ name: 'AES-GCM', iv, additionalData: name }, aes, data);
    const account = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(plain)) as Record<string, unknown>;
    const field = (value: unknown): string => { if (typeof value !== 'string' || value.length > 4096) throw new Error('PAIR_DAMAGED'); return value; };
    return { baseURL: field(account.url), folder: field(account.folder), username: field(account.username), password: field(account.password) };
  } catch { throw new Error('PAIR_DAMAGED'); }
}
