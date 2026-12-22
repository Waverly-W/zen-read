import { expect, it } from 'vitest';
import { staticCsp } from '../../scripts/serve.mjs';

it('仅 development App connect-src 增加固定 localhost:4175，不放宽其他指令或 Reader', () => {
  const app = 'http://localhost:4173', reader = 'http://localhost:4174';
  const production = staticCsp('app', app, reader, 'production');
  const development = staticCsp('app', app, reader, 'development');
  expect(development).toBe(production.replace("connect-src 'self' https:", "connect-src 'self' https: http://localhost:4175"));
  expect(production).not.toContain('4175');
  expect(staticCsp('app', app, reader)).toBe(production);
  expect(staticCsp('reader', app, reader, 'development')).toBe(staticCsp('reader', app, reader, 'production'));
  expect(development).not.toContain('http://localhost:*');
});
