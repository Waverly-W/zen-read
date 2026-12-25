// The phone's side of pairing for the tests, written with node:crypto instead of the page's code.
import { createCipheriv, createECDH, hkdfSync, randomBytes } from 'node:crypto';
import type { AccountInput } from '../../../src/domain/contracts';

export type Scanned = { session: string; key: Buffer };
export function scan(code: string): Scanned {
  const [, session, key] = /#\/pair\/1\.([\w-]{22})\.([\w-]{87})$/.exec(code)!;
  return { session: session!, key: Buffer.from(key!, 'base64url') };
}
export function seal({ session, key }: Scanned, account: AccountInput, fixed: { privateKey?: Buffer; iv?: Buffer } = {}): string {
  const phone = createECDH('prime256v1');
  if (fixed.privateKey) phone.setPrivateKey(fixed.privateKey); else phone.generateKeys();
  const mine = phone.getPublicKey(), iv = fixed.iv ?? randomBytes(12);
  const aes = hkdfSync('sha256', phone.computeSecret(key), session, Buffer.concat([Buffer.from('zen-read pair v1'), key, mine]), 32);
  const text = Buffer.from(JSON.stringify({ url: account.baseURL, folder: account.folder, username: account.username, password: account.password }));
  const cipher = createCipheriv('aes-256-gcm', Buffer.from(aes), iv).setAAD(Buffer.from(session));
  // Padded, so that the length does not tell how long the password is.
  const data = Buffer.concat([cipher.update(text), cipher.update(Buffer.alloc((256 - text.length % 256) % 256, ' ')), cipher.final(), cipher.getAuthTag()]);
  return JSON.stringify({ v: 1, key: mine.toString('base64url'), iv: iv.toString('base64url'), data: data.toString('base64url') });
}
