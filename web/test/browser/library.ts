import { expect, type Page } from '@playwright/test';
import { createHash, randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import path from 'node:path';

const DAV = 'http://localhost:4175';
export const PASSWORD = 'fixture-only-password';
export const epub = (name: string): string => path.join(process.cwd(), 'test/fixtures/epub', name);
export const sha = (bytes: string | Uint8Array): string => createHash('sha256').update(bytes).digest('hex');
export type Rec = { kind: string; id: string; updatedAt: number; device: string; deleted: boolean; data?: Record<string, unknown> };
export const rec = (kind: string, id: string, updatedAt: number, data?: Record<string, unknown>): Rec => ({ kind, id, updatedAt, device: 'phone', deleted: false, ...(data ? { data } : {}) });
export const bookRecord = (id: string, title: string, format = 'EPUB'): Rec => rec('book', id, 1000, { title, author: '测试作者', format, createdAt: 1000 });
export type Fault = { method?: string; path?: string; times?: number; status?: number; headers?: Record<string, string>; delay?: number; drop?: 'before' | 'after' };

/** The phone's side: a cloud folder written the way the app writes it. */
export class Cloud {
  readonly name = randomUUID();
  readonly url = `${DAV}/library/${this.name}/`;
  private async call(change?: object): Promise<{ log: string[]; files: Record<string, string> }> {
    const response = await fetch(`${DAV}/__library/${this.name}`, change ? { method: 'POST', body: JSON.stringify(change) } : {});
    return await response.json() as { log: string[]; files: Record<string, string> };
  }
  async set(change: { faults?: Fault[]; pageSize?: number; cors?: boolean; clearLog?: boolean }): Promise<void> { await this.call(change); }
  async put(name: string, content: string | Uint8Array | null): Promise<void> { await this.call({ files: { [name]: content === null ? null : Buffer.from(content).toString('base64') } }); }
  async create(records: Rec[]): Promise<this> { await this.put('ZenRead/v1/manifest.json', JSON.stringify({ format: 'zenread-sync', version: 1 })); await this.segment(records); return this; }
  async segment(records: Rec[], version = 1): Promise<string> {
    const text = JSON.stringify({ format: 'zenread-sync-segment', version, device: 'phone', createdAt: 1, records }), name = `ZenRead/v1/log/${sha(text)}.json`;
    await this.put(name, text); return name;
  }
  async book(file: string): Promise<string> { const bytes = readFileSync(epub(file)), hash = sha(bytes); await this.put(`ZenRead/v1/books/${hash}.epub`, bytes); return hash; }
  async log(): Promise<string[]> { return (await this.call()).log; }
  async names(): Promise<string[]> { return Object.keys((await this.call()).files); }
  /** Records in segments that this web client published. */
  async published(): Promise<Rec[]> {
    const { files } = await this.call();
    return Object.entries(files).filter(([name]) => /\/log\/[0-9a-f]{64}\.json$/.test(name)).map(([, content]) => JSON.parse(Buffer.from(content, 'base64').toString('utf8')) as { device: string; records: Rec[] }).filter(segment => segment.device !== 'phone').flatMap(segment => segment.records);
  }
}
export const hashOf = (file: string): string => sha(readFileSync(epub(file)));
export async function connect(page: Page, cloud: Cloud, username = 'reader'): Promise<void> {
  await page.goto('/app/#/connect');
  await page.getByLabel('服务器网址').fill(cloud.url);
  await page.getByLabel('用户名').fill(username);
  await page.getByLabel('密码').fill(PASSWORD);
  await page.getByRole('button', { name: '连接并同步' }).click();
  await expect(page.locator('[data-sync=idle]')).toBeVisible({ timeout: 15_000 });
}
export async function unlock(page: Page): Promise<void> {
  await page.getByLabel(/的密码$/).fill(PASSWORD);
  await page.getByRole('button', { name: '连接', exact: true }).click();
}
export const card = (page: Page, hash: string) => page.locator(`.card[data-hash="${hash}"]`);
export async function open(page: Page, hash: string): Promise<void> { await card(page, hash).locator('a.open').click(); await ready(page); }
export async function ready(page: Page): Promise<void> { await expect(page.locator('.reader')).toHaveAttribute('data-phase', 'ready', { timeout: 40_000 }); }
export const save = (page: Page) => page.locator('[data-save]');
export async function next(page: Page): Promise<void> {
  const before = await page.getByTestId('fraction').textContent(), chapter = await page.locator('.chapter').textContent();
  await page.getByRole('button', { name: '下一页' }).click();
  await expect.poll(async () => `${await page.getByTestId('fraction').textContent()}${await page.locator('.chapter').textContent()}`).not.toBe(`${before}${chapter}`);
}
export async function bodyText(page: Page): Promise<string> {
  return (await Promise.all(page.frames().filter(frame => frame.url().startsWith('blob:')).map(frame => frame.locator('body').innerText().catch(() => '')))).join('\n');
}
/** Rows of one table, straight from the browser's database. */
export function rows<T = Record<string, unknown>>(page: Page, table: string): Promise<T[]> {
  return page.evaluate(name => new Promise<never[]>((resolve, reject) => {
    const request = indexedDB.open('zen-read');
    request.onerror = () => reject(request.error);
    request.onsuccess = () => { const read = request.result.transaction(name).objectStore(name).getAll(); read.onsuccess = () => { request.result.close(); resolve(read.result as never[]); }; read.onerror = () => reject(read.error); };
  }), table) as Promise<T[]>;
}
/** The chapter frame that shows an element now; chapters are paged sideways in one wide document. */
async function shown(page: Page, selector: string) {
  const area = (await page.locator('.canvas iframe').boundingBox())!;
  for (const frame of page.frames().filter(item => item.url().startsWith('blob:'))) for (const element of await frame.locator(selector).all()) {
    const box = await element.boundingBox();
    if (box && box.x >= area.x - 1 && box.x < area.x + area.width && box.y >= area.y) return { element, box };
  }
  return null;
}
/**
 * Selects text in the shown page and returns it. The selection is made by script: dragging over
 * a frame of another origin blocks Playwright. What follows a selection is the reader's own code.
 */
export async function select(page: Page, selector: string, from: number, to: number): Promise<string> {
  await expect.poll(async () => await shown(page, selector) !== null).toBe(true);
  const text = await (await shown(page, selector))!.element.evaluate((element, [start, end]) => {
    const doc = element.ownerDocument, node = element.firstChild!, range = doc.createRange(), pointer = { bubbles: true, pointerType: 'mouse' };
    element.dispatchEvent(new PointerEvent('pointerdown', pointer));
    range.setStart(node, start!); range.setEnd(node, end!);
    doc.getSelection()!.removeAllRanges(); doc.getSelection()!.addRange(range);
    element.dispatchEvent(new PointerEvent('pointerup', pointer));
    return range.toString();
  }, [from, to]);
  await expect(page.getByTestId('mark-menu')).toBeVisible();
  return text;
}
/** Clicks on a character of the shown page with the real mouse. */
export async function clickText(page: Page, selector: string, at: number, clickCount = 1): Promise<void> {
  const { element, box } = (await shown(page, selector))!;
  const place = await element.evaluate((node, index) => { const range = node.ownerDocument.createRange(); range.setStart(node.firstChild!, index); range.setEnd(node.firstChild!, index + 1); const rect = range.getBoundingClientRect(), own = node.getBoundingClientRect(); return { x: rect.x - own.x + rect.width / 2, y: rect.y - own.y + rect.height / 2 }; }, at);
  await page.mouse.click(box.x + place.x, box.y + place.y, { clickCount });
}
