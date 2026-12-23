// Title, author and cover of an EPUB, read without the reader so that a shelf can be shown
// right after importing. The file is untrusted: only the zip directory and three small entries
// are touched, all sizes are bounded, and the results are plain text and a checked image.
import { imageType } from '../security/image';
import { LIMITS } from '../security/limits';

export type EpubMetadata = { title: string; author: string; cover: Blob | null };
type Entry = { method: number; compressed: number; size: number; offset: number };
const MAX_XML = 4 * 1024 * 1024, MAX_COVER = 5 * 1024 * 1024, MAX_DIRECTORY = 8 * 1024 * 1024;
const fail = (): never => { throw new Error('NOT_EPUB'); };

/** Throws NOT_EPUB when the file is not an EPUB at all; missing metadata is not an error. */
export async function readEpubMetadata(file: Blob): Promise<EpubMetadata> {
  if (file.size > LIMITS.fileBytes) throw new Error('FILE_TOO_LARGE');
  const entries = await directory(file);
  const text = async (name: string): Promise<Document> => {
    const source = new TextDecoder().decode(await read(file, entries, name, MAX_XML));
    if (/<!entity/i.test(source)) fail();
    const document = new DOMParser().parseFromString(source, 'application/xml');
    return document.getElementsByTagName('parsererror').length ? fail() : document;
  };
  const container = await text('META-INF/container.xml');
  const packagePath = [...container.getElementsByTagNameNS('*', 'rootfile')].map(node => node.getAttribute('full-path')).find(Boolean) ?? fail();
  const opf = await text(packagePath);
  const first = (name: string): string[] => [...opf.getElementsByTagNameNS('http://purl.org/dc/elements/1.1/', name)].map(node => (node.textContent ?? '').replace(/\s+/g, ' ').trim()).filter(Boolean);
  const items = [...opf.getElementsByTagNameNS('*', 'item')];
  const coverId = [...opf.getElementsByTagNameNS('*', 'meta')].find(node => node.getAttribute('name') === 'cover')?.getAttribute('content');
  const coverItem = items.find(node => (node.getAttribute('properties') ?? '').split(/\s+/).includes('cover-image')) ?? items.find(node => coverId && node.getAttribute('id') === coverId);
  let cover: Blob | null = null;
  try {
    const href = coverItem?.getAttribute('href');
    if (href) {
      const name = decodeURIComponent(new URL(href, `https://epub.invalid/${packagePath}`).pathname.slice(1));
      const bytes = await read(file, entries, name, MAX_COVER), type = imageType(bytes);
      if (type) { cover = new Blob([bytes], { type }); await checkImage(cover); }
    }
  } catch { cover = null; }
  return { title: (first('title')[0] ?? '').slice(0, 500), author: first('creator').join('、').slice(0, 500), cover };
}
export async function checkImage(image: Blob): Promise<void> {
  const bitmap = await createImageBitmap(image);
  const { width, height } = bitmap; bitmap.close();
  if (!width || !height || width * height > 40_000_000) throw new Error('INVALID_COVER');
}

async function directory(file: Blob): Promise<Map<string, Entry>> {
  const tail = new DataView(await file.slice(Math.max(0, file.size - 65_557)).arrayBuffer());
  let end = tail.byteLength - 22;
  while (end >= 0 && tail.getUint32(end, true) !== 0x06054b50) end--;
  if (end < 0) fail();
  const count = tail.getUint16(end + 10, true), size = tail.getUint32(end + 12, true), start = tail.getUint32(end + 16, true);
  if (size > MAX_DIRECTORY || start + size > file.size) fail();
  const view = new DataView(await file.slice(start, start + size).arrayBuffer()), entries = new Map<string, Entry>();
  for (let at = 0, index = 0; index < count; index++) {
    if (at + 46 > view.byteLength || view.getUint32(at, true) !== 0x02014b50) fail();
    const nameLength = view.getUint16(at + 28, true);
    if (at + 46 + nameLength > view.byteLength) fail();
    const name = new TextDecoder().decode(new Uint8Array(view.buffer, at + 46, nameLength));
    if (!entries.has(name)) entries.set(name, { method: view.getUint16(at + 10, true), compressed: view.getUint32(at + 20, true), size: view.getUint32(at + 24, true), offset: view.getUint32(at + 42, true) });
    at += 46 + nameLength + view.getUint16(at + 30, true) + view.getUint16(at + 32, true);
  }
  return entries;
}
async function read(file: Blob, entries: Map<string, Entry>, name: string, limit: number): Promise<Uint8Array<ArrayBuffer>> {
  const entry = entries.get(name) ?? fail();
  if (entry.compressed > limit || (entry.method !== 0 && entry.method !== 8)) fail();
  const header = new DataView(await file.slice(entry.offset, entry.offset + 30).arrayBuffer());
  if (header.byteLength < 30 || header.getUint32(0, true) !== 0x04034b50) fail();
  const start = entry.offset + 30 + header.getUint16(26, true) + header.getUint16(28, true);
  const data = file.slice(start, start + entry.compressed);
  const stream = entry.method === 0 ? data.stream() : data.stream().pipeThrough(new DecompressionStream('deflate-raw'));
  // The declared size is a claim; the real output is what gets limited.
  const chunks: BlobPart[] = [], reader = stream.getReader();
  let size = 0;
  for (;;) {
    const part = await reader.read();
    if (part.done) break;
    size += part.value.byteLength;
    if (size > limit) { void reader.cancel(); fail(); }
    chunks.push(part.value as Uint8Array<ArrayBuffer>);
  }
  return new Uint8Array(await new Blob(chunks).arrayBuffer());
}
