import path from 'node:path';
import { mkdir, copyFile, readFile } from 'node:fs/promises';
import { ENGINE, DIST, engineFiles, regularWithin, digest, isMain, fail } from './common.mjs';
export async function copyEngine(readerRoot) {
  const mapping = [];
  for (const source of await engineFiles()) {
    const input = await regularWithin(ENGINE, source);
    const output = `engine/${source}`;
    await mkdir(path.dirname(path.join(readerRoot, output)), { recursive: true });
    await copyFile(input, path.join(readerRoot, output));
    mapping.push({ source, output, sha256: digest(await readFile(input)) });
  }
  return mapping;
}
// Public command cannot silently mutate an existing published artifact; only build
// imports the copy operation against its own unpublished staging directory.
if (isMain(import.meta)) fail(Error(`copy-engine is a build staging helper, not a standalone publisher (target ${DIST})`));
