import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import { staticCsp } from '../../scripts/serve.mjs';

const app = 'https://zenread.magcraft.cn', reader = 'https://reader.zenread.magcraft.cn';
it.each([['app', 'zenread-web-app.conf'], ['reader', 'reader-zenread-https.conf']] as const)('线上 %s 的 nginx CSP 与代码策略一致', (side, file) => {
  const conf = readFileSync(new URL(`../../deploy/nginx/${file}`, import.meta.url), 'utf8');
  expect(conf).toContain(`add_header Content-Security-Policy "${staticCsp(side, app, reader, 'production')}" always;`);
});
