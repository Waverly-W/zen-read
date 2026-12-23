// The trial release kept one book in its own database. It moves into the local library once.
import { sha256 } from '../security/digest';
import { readEpubMetadata } from '../domain/epub-metadata';
import { installedVersion } from './schema';
import { withLock, type LockManagerLike } from './locks';
import type { LibraryStorage } from './storage';

const NAME = 'zen-read-m0-demo';
export async function importEarlierBook(storage: LibraryStorage, ws: string, locks: LockManagerLike | undefined): Promise<string | null> {
  if (await installedVersion(indexedDB, NAME) !== 1) return null;
  // The same lock as the trial page: while one is open, its last position is not final.
  const result = await withLock(locks, 'zen-read-m0-writer', async () => {
    const db = await new Promise<IDBDatabase>((resolve, reject) => { const request = indexedDB.open(NAME); request.onsuccess = () => resolve(request.result); request.onerror = () => reject(request.error); });
    let title: string | null = null;
    try {
      const saved = await new Promise<{ file?: unknown; cfi?: unknown } | undefined>((resolve, reject) => { const request = db.transaction('books').objectStore('books').get('demo'); request.onsuccess = () => resolve(request.result); request.onerror = () => reject(request.error); });
      if (saved?.file instanceof File) {
        const hash = await sha256(await saved.file.arrayBuffer()), metadata = await readEpubMetadata(saved.file);
        title = metadata.title || saved.file.name.replace(/\.epub$/i, '');
        const location = typeof saved.cfi === 'string' ? { cfi: saved.cfi, fraction: 0 } : undefined;
        await storage.importLocal(ws, { hash, file: new Blob([saved.file], { type: 'application/epub+zip' }), title, author: metadata.author, cover: metadata.cover, location });
      }
    } finally { db.close(); }
    // Only reached when the copy above is committed.
    indexedDB.deleteDatabase(NAME);
    return title;
  });
  return result?.value ?? null;
}
