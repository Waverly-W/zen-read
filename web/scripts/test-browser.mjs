import path from 'node:path';
import { access } from 'node:fs/promises';
import { constants } from 'node:fs';
import { spawn } from 'node:child_process';
import { createRequire } from 'node:module';
import { chromium, firefox } from '@playwright/test';
import { WEB, requireInputs, readManifests, fail } from './common.mjs';
async function main() {
  await requireInputs(true);
  const manifests = await readManifests();
  if (manifests[0].mode !== 'development') throw Error('Browser fixtures require localhost development-origin static artifacts');
  const args = process.argv.slice(2);
  const selected = [];
  for (let i = 0; i < args.length; i++) {
    if (args[i].startsWith('--project=')) selected.push(args[i].slice('--project='.length));
    else if (args[i] === '--project') selected.push(args[++i]);
  }
  const projects = selected.length ? selected : ['chromium', 'firefox'];
  if (projects.some(name => !['chromium', 'firefox', 'chrome', 'edge'].includes(name))) throw Error('Unknown browser project');
  for (const name of projects) {
    // True Chrome/Edge channels are checked by Playwright launch, which fails if
    // unavailable. No skip/fallback to bundled Chromium and no auto-download.
    if (name === 'chromium' || name === 'firefox') await access((name === 'chromium' ? chromium : firefox).executablePath(), constants.X_OK);
  }
  const require = createRequire(import.meta.url);
  const forwarded = selected.length ? args : [...args, '--project=chromium', '--project=firefox'];
  const child = spawn(process.execPath, [require.resolve('@playwright/test/cli'), 'test', '--config', path.join(WEB, 'playwright.config.ts'), ...forwarded], { cwd: WEB, stdio: 'inherit',
    // Chrome replaces non-ASCII download names in a POSIX locale.
    env: { ...process.env, LC_ALL: 'C.UTF-8' } });
  for (const signal of ['SIGINT', 'SIGTERM']) process.once(signal, () => child.kill(signal));
  child.once('error', fail);
  child.once('exit', (code, signal) => { if (signal) fail(Error(`Browser tests terminated by ${signal}`)); else process.exitCode = code ?? 1; });
}
main().catch(fail);
