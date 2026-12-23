// The little of the ZIP format needed here: reading named entries of an untrusted file with
// bounded sizes, and writing files next to each other without compression.
type Entry = { method: number; compressed: number; offset: number };
export type Zip = {
  read(name: string, limit: number): Promise<Uint8Array<ArrayBuffer>>;
  /** The entry as a part of the file on disk where possible, so that large files need no memory. */
  blob(name: string, limit: number): Promise<Blob>;
};
const MAX_DIRECTORY = 8 * 1024 * 1024, MAX_OFFSET = 0xffffffff;

/** Every defect of the container throws `code`. */
export async function openZip(file: Blob, code: string): Promise<Zip> {
  const fail = (): never => { throw new Error(code); };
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
    if (!entries.has(name)) entries.set(name, { method: view.getUint16(at + 10, true), compressed: view.getUint32(at + 20, true), offset: view.getUint32(at + 42, true) });
    at += 46 + nameLength + view.getUint16(at + 30, true) + view.getUint16(at + 32, true);
  }
  const locate = async (name: string, limit: number): Promise<{ data: Blob; stored: boolean }> => {
    const entry = entries.get(name) ?? fail();
    if (entry.compressed > limit || (entry.method !== 0 && entry.method !== 8)) fail();
    const header = new DataView(await file.slice(entry.offset, entry.offset + 30).arrayBuffer());
    if (header.byteLength < 30 || header.getUint32(0, true) !== 0x04034b50) fail();
    const from = entry.offset + 30 + header.getUint16(26, true) + header.getUint16(28, true);
    if (from + entry.compressed > file.size) fail();
    return { data: file.slice(from, from + entry.compressed), stored: entry.method === 0 };
  };
  const inflate = async (data: Blob, limit: number): Promise<Blob> => {
    // The declared size is a claim; the real output is what gets limited.
    const chunks: BlobPart[] = [], reader = data.stream().pipeThrough(new DecompressionStream('deflate-raw')).getReader();
    let total = 0;
    for (;;) {
      const part = await reader.read();
      if (part.done) break;
      total += part.value.byteLength;
      if (total > limit) { void reader.cancel(); fail(); }
      chunks.push(part.value as Uint8Array<ArrayBuffer>);
    }
    return new Blob(chunks);
  };
  const blob = async (name: string, limit: number): Promise<Blob> => { const { data, stored } = await locate(name, limit); return stored ? data : inflate(data, limit); };
  return { blob, read: async (name, limit) => new Uint8Array(await (await blob(name, limit)).arrayBuffer()) };
}

const TABLE = Uint32Array.from({ length: 256 }, (_, index) => { let value = index; for (let bit = 0; bit < 8; bit++) value = value & 1 ? 0xedb88320 ^ (value >>> 1) : value >>> 1; return value; });
export function crc32(bytes: Uint8Array): number {
  let value = 0xffffffff;
  for (let index = 0; index < bytes.length; index++) value = TABLE[(value ^ bytes[index]!) & 0xff]! ^ (value >>> 8);
  return (value ^ 0xffffffff) >>> 0;
}
/** Names must be ASCII. Throws BACKUP_TOO_LARGE where the plain format ends (4 GB, 65535 files). */
export function writeZip(files: { name: string; data: Blob; crc: number }[]): Blob {
  const parts: BlobPart[] = [], directory: BlobPart[] = [];
  let offset = 0, directorySize = 0;
  for (const { name, data, crc } of files) {
    if (offset + data.size > MAX_OFFSET || files.length > 0xffff) throw new Error('BACKUP_TOO_LARGE');
    const label = new TextEncoder().encode(name), common = new DataView(new ArrayBuffer(26));
    common.setUint16(0, 20, true);
    common.setUint16(8, 0x21, true); // 1 January 1980, the format's zero date
    common.setUint32(10, crc, true); common.setUint32(14, data.size, true); common.setUint32(18, data.size, true); common.setUint16(22, label.length, true);
    const rest = new DataView(new ArrayBuffer(14));
    rest.setUint32(10, offset, true);
    parts.push(Uint8Array.of(0x50, 0x4b, 3, 4), common.buffer as ArrayBuffer, label, data);
    directory.push(Uint8Array.of(0x50, 0x4b, 1, 2, 20, 0), common.buffer as ArrayBuffer, rest.buffer as ArrayBuffer, label);
    offset += 30 + label.length + data.size; directorySize += 46 + label.length;
  }
  if (offset + directorySize > MAX_OFFSET) throw new Error('BACKUP_TOO_LARGE');
  const end = new DataView(new ArrayBuffer(22));
  end.setUint32(0, 0x06054b50, true); end.setUint16(8, files.length, true); end.setUint16(10, files.length, true); end.setUint32(12, directorySize, true); end.setUint32(16, offset, true);
  return new Blob([...parts, ...directory, end.buffer as ArrayBuffer], { type: 'application/zip' });
}
