import path from 'node:path';
import { readFile } from 'node:fs/promises';
import { ENGINE, DIST, engineFiles, files, regularWithin, readManifests, digest, isMain, fail } from './common.mjs';
export async function verifyEngine(root = DIST, manifests) {
  const pair = manifests ?? await readManifests(root);
  const reader = path.join(root, 'reader');
  const expected = [];
  for (const source of await engineFiles()) expected.push({ source, output: `engine/${source}`, sha256: digest(await readFile(await regularWithin(ENGINE, source))) });
  if (JSON.stringify(pair[1].engine) !== JSON.stringify(expected) || JSON.stringify(pair[0].engine) !== JSON.stringify(expected)) throw Error('Engine source manifest mismatch');
  const actual = await files(path.join(reader, 'engine'));
  if (JSON.stringify(actual) !== JSON.stringify(expected.map(row => row.source))) throw Error('Unexpected/missing engine resource');
  for (const row of expected) if (digest(await readFile(await regularWithin(reader, row.output))) !== row.sha256) throw Error(`Engine digest mismatch: ${row.output}`);
  for (const relative of await files(reader)) {
    if (relative.startsWith('engine/') || !/\.(?:html|js)$/.test(relative)) continue;
    const text = await readFile(path.join(reader, relative), 'utf8');
    if (/(?:reader-bootstrap\.js|(?:engine\/)?dist\/bundle\.js|engine\/index\.html)/.test(text)) throw Error(`Forbidden Android bootstrap reference: ${relative}`);
  }
  return expected;
}
if (isMain(import.meta)) verifyEngine().then(() => console.log('Engine inventory and bytes verified')).catch(fail);
