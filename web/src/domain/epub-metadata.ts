// Title, author and cover of an EPUB, read without the reader so that a shelf can be shown
// right after importing. The file is untrusted: only the zip directory and three small entries
// are touched, all sizes are bounded, and the results are plain text and a checked image.
import { imageType } from '../security/image';
import { LIMITS } from '../security/limits';
import { openZip } from './zip';

export type EpubMetadata = { title: string; author: string; cover: Blob | null };
const MAX_XML = 4 * 1024 * 1024, MAX_COVER = 5 * 1024 * 1024;
const fail = (): never => { throw new Error('NOT_EPUB'); };

/** Throws NOT_EPUB when the file is not an EPUB at all; missing metadata is not an error. */
export async function readEpubMetadata(file: Blob): Promise<EpubMetadata> {
  if (file.size > LIMITS.fileBytes) throw new Error('FILE_TOO_LARGE');
  const zip = await openZip(file, 'NOT_EPUB');
  const text = async (name: string): Promise<Document> => {
    const source = new TextDecoder().decode(await zip.read(name, MAX_XML));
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
      const bytes = await zip.read(name, MAX_COVER), type = imageType(bytes);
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
