import { readFile, mkdir, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { deflateRawSync, deflateSync } from 'node:zlib';

const here = path.dirname(fileURLToPath(import.meta.url));
const crcTable = Array.from({ length: 256 }, (_, index) => { let value = index; for (let bit = 0; bit < 8; bit++) value = value & 1 ? 0xedb88320 ^ (value >>> 1) : value >>> 1; return value >>> 0; });
function crc32(bytes) { let value = 0xffffffff; for (const byte of bytes) value = crcTable[(value ^ byte) & 255] ^ (value >>> 8); return (value ^ 0xffffffff) >>> 0; }
function pngChunk(type, bytes) {
  const name = Buffer.from(type); const chunk = Buffer.alloc(bytes.length + 12);
  chunk.writeUInt32BE(bytes.length, 0); name.copy(chunk, 4); bytes.copy(chunk, 8);
  chunk.writeUInt32BE(crc32(Buffer.concat([name, bytes])), bytes.length + 8);
  return chunk;
}
// Original synthetic 1x1 green RGBA PNG, including real PNG checksums.
const png = Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
  pngChunk('IHDR', Buffer.from([0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0])),
  pngChunk('IDAT', deflateSync(Buffer.from([0, 0, 128, 0, 255]))), pngChunk('IEND', Buffer.alloc(0))]);
function u16(value) { const output = Buffer.alloc(2); output.writeUInt16LE(value); return output; }
function u32(value) { const output = Buffer.alloc(4); output.writeUInt32LE(value); return output; }
function zip(entries) {
  const local = [], central = []; let offset = 0;
  for (const [name, input, metadata = {}] of entries) {
    const filename = Buffer.from(name); const bytes = Buffer.isBuffer(input) ? input : Buffer.from(input);
    const compressed = name === 'mimetype' ? bytes : deflateRawSync(bytes);
    const method = name === 'mimetype' ? 0 : 8; const checksum = crc32(bytes);
    // Only the explicitly named budget-header fixture overrides this field.
    const expanded = metadata.uncompressedSize ?? bytes.length;
    const header = Buffer.concat([u32(0x04034b50), u16(20), u16(0), u16(method), u16(0), u16(0), u32(checksum), u32(compressed.length), u32(expanded), u16(filename.length), u16(0), filename]);
    local.push(header, compressed);
    central.push(Buffer.concat([u32(0x02014b50), u16(20), u16(20), u16(0), u16(method), u16(0), u16(0), u32(checksum), u32(compressed.length), u32(expanded), u16(filename.length), u16(0), u16(0), u16(0), u16(0), u32(0), u32(offset), filename]));
    offset += header.length + compressed.length;
  }
  const body = Buffer.concat(local); const directory = Buffer.concat(central);
  return Buffer.concat([body, directory, Buffer.concat([u32(0x06054b50), u16(0), u16(0), u16(entries.length), u16(entries.length), u32(directory.length), u32(body.length), u16(0)])]);
}
function book(chapter, font, license) {
  const nav = '<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目录</title></head><body><nav epub:type="toc"><ol><li><a href="text/chapter.xhtml">第一章</a></li></ol></nav></body></html>';
  const opf = '<package xmlns="http://www.idpf.org/2007/opf" unique-identifier="book-id" version="3.0" xml:lang="zh-CN"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="book-id">urn:zen-read:test:synthetic-m0</dc:identifier><dc:title>Zen 实验书</dc:title><dc:language>zh-CN</dc:language><dc:creator>Zen Read fixture authors</dc:creator><dc:rights>Original synthetic test text and graphics, CC0-1.0. Embedded font: SIL OFL 1.1.</dc:rights><meta property="dcterms:modified">2026-12-20T00:00:00Z</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="chapter" href="text/chapter.xhtml" media-type="application/xhtml+xml"/><item id="css" href="style.css" media-type="text/css"/><item id="pixel" href="images/pixel.png" media-type="image/png"/><item id="font" href="fonts/Atkinson.ttf" media-type="font/ttf"/><item id="font-license" href="fonts/OFL.txt" media-type="text/plain"/></manifest><spine><itemref idref="chapter"/></spine></package>';
  const xhtml = `<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="zh-CN" lang="zh-CN" dir="rtl"><head><title>Zen 实验书</title><link rel="stylesheet" href="../style.css" /></head><body><h1>第一章：风从东边来</h1><p id="cjk">这是用于真实阅读验收的中文段落。</p><p>${chapter}</p><p id="font-probe" style="font-family:Demo">Local font probe Zen</p><img id="local-pixel" src="../images/pixel.png" alt="测试图片" /></body></html>`;
  return [['mimetype', 'application/epub+zip'], ['META-INF/container.xml', '<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="EPUB/package.opf" media-type="application/oebps-package+xml"/></rootfiles></container>'], ['EPUB/package.opf', opf], ['EPUB/nav.xhtml', nav], ['EPUB/text/chapter.xhtml', xhtml], ['EPUB/style.css', '@font-face{font-family:Demo;src:url("fonts/Atkinson.ttf")}body{font-family:Demo,serif;color:#222}'], ['EPUB/images/pixel.png', png], ['EPUB/fonts/Atkinson.ttf', font], ['EPUB/fonts/OFL.txt', license]];
}
function attack(kind, font, license) {
  const entries = book('攻击探针', font, license);
  const style = entries.find(([name]) => name === 'EPUB/style.css');
  const chapter = entries.find(([name]) => name === 'EPUB/text/chapter.xhtml');
  const opf = entries.find(([name]) => name === 'EPUB/package.opf');
  if (kind === 'css') style[1] += 'body{behavior:url(javascript:alert(1))}';
  if (kind === 'css-remote') style[1] += 'body{background-image:url("https://external.invalid/css-probe")}';
  if (kind === 'font') style[1] += '@font-face{font-family:RemoteProbe;src:url("https://external.invalid/font-probe.woff2")}#font-probe{font-family:RemoteProbe}';
  if (kind === 'svg' || kind === 'svg-script') {
    const content = kind === 'svg'
      ? '<image href="https://external.invalid/svg-probe" width="16" height="16"/>'
      : '<script><![CDATA[window.__M0_ATTACK__=true; new Image().src="https://external.invalid/svg-script-probe";]]></script>';
    const handler = kind === 'svg-script' ? ' onload="window.__M0_ATTACK__=true"' : '';
    entries.push(['EPUB/images/attack.svg', `<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" viewBox="0 0 16 16"${handler}><rect width="16" height="16" fill="green"/>${content}</svg>`]);
    const properties = kind === 'svg-script' ? 'scripted' : 'remote-resources';
    opf[1] = String(opf[1]).replace('</manifest>', `<item id="attack-svg" href="images/attack.svg" media-type="image/svg+xml" properties="${properties}"/></manifest>`);
    chapter[1] = String(chapter[1]).replace('</body>', '<img id="svg-probe" src="../images/attack.svg" alt="SVG安全探针" width="16" height="16"/></body>');
  }
  if (kind === 'srcset') chapter[1] = String(chapter[1]).replace('</body>', '<img id="srcset-probe" srcset="https://external.invalid/srcset-probe 1x, ../images/pixel.png 2x" src="../images/pixel.png" alt="合法src必须继续加载"/></body>');
  if (kind === 'script') {
    chapter[1] = String(chapter[1]).replace('</body>', '<script><![CDATA[window.__M0_ATTACK__=true; document.body.innerHTML="<h1 id=security-compromised>COMPROMISED</h1>"; new Image().src="https://external.invalid/script-probe";]]></script><img id="script-event-probe" src="../images/pixel.png" onload="window.__M0_ATTACK__=true; this.id=\'security-compromised\'" alt="事件处理器探针"/></body>');
    opf[1] = String(opf[1]).replace('id="chapter" href="text/chapter.xhtml" media-type="application/xhtml+xml"', 'id="chapter" href="text/chapter.xhtml" media-type="application/xhtml+xml" properties="scripted"');
  }
  return entries;
}
function budget(kind, font, license) {
  const entries = book('归档预算探针', font, license);
  if (kind === 'entries') {
    // 10,001 genuine central-directory entries, including the nine base entries.
    for (let index = entries.length; index < 10001; index++) entries.push([`budget-${index}/`, '']);
  } else {
    const opf = entries.find(([name]) => name === 'EPUB/package.opf');
    opf[1] = String(opf[1]).replace('</manifest>', '<item id="budget" href="budget.txt" media-type="text/plain"/></manifest>');
    if (kind === 'ratio') entries.push(['EPUB/budget.txt', 'A'.repeat(32 * 1024)]);
    else {
      // 256 KiB deterministic incompressible bytes keep ratio below 100 and the
      // physical ZIP small. The intentional size lie isolates the resource cap;
      // this is a hostile ZIP header fixture, not a valid expanded EPUB resource.
      const bytes = Buffer.alloc(256 * 1024); let state = 0x6d305a52;
      for (let index = 0; index < bytes.length; index++) {
        state ^= state << 13; state ^= state >>> 17; state ^= state << 5;
        bytes[index] = state & 255;
      }
      entries.push(['EPUB/budget.txt', bytes, { uncompressedSize: 20 * 1024 ** 2 + 1 }]);
    }
  }
  return entries;
}
// Three nested parts whose sub-chapters share a title, under a heading that has no link.
function nested(font, license) {
  const entries = book('嵌套目录', font, license);
  const set = (name, change) => { const entry = entries.find(([path]) => path === name); entry[1] = change(String(entry[1])); };
  const parts = [1, 2, 3];
  const items = parts.map(n => `<li><a href="text/part${n}.xhtml">第${n}部</a><ol><li><a href="text/note${n}.xhtml">开复解读</a></li></ol></li>`).join('');
  set('EPUB/nav.xhtml', nav => nav.replace(/<ol>.*<\/ol>/, `<ol><li><a href="text/chapter.xhtml">序</a></li><li><span>正文</span><ol>${items}</ol></li></ol>`));
  const files = parts.flatMap(n => [[`part${n}`, `第${n}部正文`], [`note${n}`, `解读${n}号内容`]]);
  set('EPUB/package.opf', opf => opf.replace('</manifest>', `${files.map(([id]) => `<item id="${id}" href="text/${id}.xhtml" media-type="application/xhtml+xml"/>`).join('')}</manifest>`)
    .replace('</spine>', `${files.map(([id]) => `<itemref idref="${id}"/>`).join('')}</spine>`));
  for (const [id, words] of files) entries.push([`EPUB/text/${id}.xhtml`, `<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="zh-CN" lang="zh-CN"><head><title>${id}</title></head><body><p>${words}</p></body></html>`]);
  return entries;
}
export async function createFixtures(output = here) {
  await mkdir(output, { recursive: true });
  const font = await readFile(path.resolve(here, '../../../../data/fonts/src/main/assets/fonts/AtkinsonHyperlegibleNext-Regular.ttf'));
  const license = await readFile(path.resolve(here, '../../../../data/fonts/src/main/assets/fonts/AtkinsonHyperlegibleNext-OFL.txt'));
  const files = { 'm0.epub': zip(book('搜索目标：中文、RTL、offline reopen', font, license)) };
  files['nested-toc.epub'] = zip(nested(font, license));
  for (const kind of ['css', 'css-remote', 'svg', 'svg-script', 'srcset', 'script', 'font']) files[`attack-${kind}.epub`] = zip(attack(kind, font, license));
  for (const kind of ['ratio', 'entries', 'resource-header']) files[`budget-${kind}.epub`] = zip(budget(kind, font, license));
  await Promise.all(Object.entries(files).map(([name, bytes]) => writeFile(path.join(output, name), bytes)));
  return files;
}
if (process.argv[1] === fileURLToPath(import.meta.url)) await createFixtures();
