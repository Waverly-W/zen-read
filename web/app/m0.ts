import { ReaderController, type ReaderBuild } from '../src/reader/controller';
import type { EventMessage, Request as ReaderRequest, TocItem } from '../src/reader/protocol';
import { registerOffline, type OfflinePreparation } from '../src/offline/register';
import { preparationMessage, type OfflineState, type PreparationMessage, type SwBuild } from '../src/offline/lifecycle';
import { createM0Store, holdWriterLock, openM0Database, type LockManagerLike, type M0BookSnapshot, type M0Style, type WriterLease } from './m0-store';
import { probeDavFixture, type DavFixtureScenario } from './m0-dav-probe';
import { queryPersistence, requestPersistence, type PersistenceResult } from './m0-persistence';

declare const __WEB_BUILD__: SwBuild;
const build: ReaderBuild = __WEB_BUILD__;
// The DAV probe only talks to the localhost fixture, so a deployed page does not offer it.
const localBuild = build.appOrigin.startsWith('http://localhost:');
function requiredElement<T extends Element>(selector: string): T {
  const element = document.querySelector<T>(selector);
  if (!element) throw new Error(`M0_MARKUP_MISSING:${selector}`);
  return element;
}
let frame = requiredElement<HTMLIFrameElement>('#reader-frame');
const fileInput = requiredElement<HTMLInputElement>('#book-file');
const openButton = requiredElement<HTMLButtonElement>('#open-book');
const closeButton = requiredElement<HTMLButtonElement>('#close-book');
const clearButton = requiredElement<HTMLButtonElement>('#clear-book');
const searchInput = requiredElement<HTMLInputElement>('#search-query');
const searchButton = requiredElement<HTMLButtonElement>('#search-book');
const cancelButton = requiredElement<HTMLButtonElement>('#cancel-search');
const prevButton = requiredElement<HTMLButtonElement>('#turn-prev');
const nextButton = requiredElement<HTMLButtonElement>('#turn-next');
const themeInput = requiredElement<HTMLSelectElement>('#theme');
const stateOutput = requiredElement<HTMLOutputElement>('#reader-state');
const buildStatus = requiredElement<HTMLElement>('#build-status');
const eventLog = requiredElement<HTMLElement>('#event-log');
const tocOutput = requiredElement<HTMLElement>('#toc');
const searchOutput = requiredElement<HTMLElement>('#search-results');
const davScenario = requiredElement<HTMLSelectElement>('#dav-scenario');
const davProbe = requiredElement<HTMLButtonElement>('#dav-probe');
const davExplicitWrite = requiredElement<HTMLInputElement>('#dav-explicit-write');
const davOutput = requiredElement<HTMLOutputElement>('#dav-result');
const persistenceButton = requiredElement<HTMLButtonElement>('#request-persistence');
const persistenceOutput = requiredElement<HTMLOutputElement>('#persistence-state');
if (!localBuild) davProbe.closest('section')?.remove();
let persistenceRequested = false;

function renderPersistence(result: PersistenceResult): void {
  persistenceOutput.dataset.state = result.state;
  if (result.state === 'error') { persistenceOutput.value = `持久化操作失败：${result.code}；不影响本地阅读`; return; }
  const messages = {
    unknown: '持久化未请求 / 未知',
    granted: '已获持久化授权；不等于备份，不能保证永不丢失',
    denied: '未获持久化授权；不影响本地阅读，不会清除数据',
    unsupported: '持久化 API 不可用；不影响本地阅读',
  };
  persistenceOutput.value = messages[result.state];
}

persistenceButton.addEventListener('click', () => {
  persistenceRequested = true;
  persistenceButton.disabled = true;
  void requestPersistence(navigator.storage).then(renderPersistence).finally(() => { persistenceButton.disabled = false; });
});
void queryPersistence(navigator.storage).then(result => { if (!persistenceRequested) renderPersistence(result); });

const style: M0Style = { fontSize: 18, lineHeight: 1.5, theme: 'paper', desktopPageInput: true, allowScript: false };
const lockManager = 'locks' in navigator ? (navigator as Navigator & { locks: LockManagerLike }).locks : undefined;
const storePromise = openM0Database().then(db => createM0Store({ db, locks: lockManager }));
let selectedFile: File | undefined;
let controller: ReaderController | undefined;
let writerLease: WriterLease | undefined;
let lastCfi: string | null = null;
let lastStyle: M0Style = style;
let searchRequestId: string | undefined;
let openMode: 'file' | 'cold-restore' = 'file';
let bookReady = false;
let bookTitle = '';
let bookAuthor = '';
let readerFailure: string | undefined;
let controllerTask: Promise<ReaderController> | undefined;
let openingTask: Promise<void> | undefined;
let openingAbort: AbortController | undefined;
let closeTask: Promise<void> | undefined;
let sessionFile: File | undefined;
let currentFile: File | undefined;
let savedOnClose = false;
let activeDavProbe: { abort: AbortController; lease: WriterLease | undefined } | undefined;
const preparation: Record<'app' | 'reader', OfflinePreparation> = {
  app: { side: 'app', buildId: build.buildId, state: 'installing' },
  reader: { side: 'reader', buildId: build.buildId, state: 'installing' },
};

function setState(text: string): void { stateOutput.value = text; }
function log(text: string): void { eventLog.textContent = `${new Date().toISOString()} ${text}\n${eventLog.textContent ?? ''}`.slice(0, 6000); }
function renderBookReady(): void {
  stateOutput.dataset.readerPhase = 'ready';
  stateOutput.dataset.openMode = openMode;
  setState(`${openMode === 'cold-restore' ? '已恢复上次的书和位置' : '已打开'}：${bookTitle || selectedFile?.name || ''}${bookAuthor ? ` · ${bookAuthor}` : ''}`);
}
function waitForReaderReady(reader: ReaderController, signal: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    let animationFrame = 0;
    const cleanup = (): void => { clearTimeout(timer); cancelAnimationFrame(animationFrame); signal.removeEventListener('abort', abort); };
    const abort = (): void => { cleanup(); reject(new DOMException('Open cancelled by close', 'AbortError')); };
    const timer = window.setTimeout(() => { cleanup(); reject(new Error('READER_READY_TIMEOUT')); }, 30_000);
    const inspect = (): void => {
      if (signal.aborted) { abort(); return; }
      if (reader.state === 'ready') { cleanup(); resolve(); return; }
      if (reader.state === 'failed' || reader.state === 'closed') { cleanup(); reject(new Error(readerFailure ?? `READER_${reader.state.toUpperCase()}`)); return; }
      animationFrame = requestAnimationFrame(inspect);
    };
    signal.addEventListener('abort', abort, { once: true });
    inspect();
  });
}
function validPreparation(value: unknown): value is PreparationMessage {
  if (!value || typeof value !== 'object') return false;
  const message = value as Record<string, unknown>;
  const states: OfflineState[] = ['installing', 'ready', 'waiting', 'blocked', 'unsupported', 'error'];
  return message.protocol === 1 && message.type === 'offline-preparation' && (message.side === 'app' || message.side === 'reader') && typeof message.buildId === 'string' && states.includes(message.state as OfflineState) && (message.reason === undefined || typeof message.reason === 'string');
}
function setPreparation(message: PreparationMessage): void {
  if (message.buildId !== build.buildId) return;
  preparation[message.side] = { side: message.side, buildId: message.buildId, state: message.state, ...(message.reason ? { reason: message.reason } : {}) };
  renderStatus();
}
function renderStatus(): void {
  buildStatus.replaceChildren();
  const lock = writerLease?.mode === 'write' ? 'writer-held' : writerLease?.mode === 'read-only' ? 'read-only' : 'pending';
  const rows: Array<[string, string]> = [['buildId', build.buildId], ['sandbox', frame?.getAttribute('sandbox') ?? 'missing'], ['offline supported', `${preparation.app.state}/${preparation.reader.state}`], ['lock', lock], ['storage', 'M0 demo IDB · not secret · not T06']];
  for (const [key, value] of rows) {
    const row = document.createElement('div'); const keyNode = document.createElement('dt'); const valueNode = document.createElement('dd');
    keyNode.textContent = key; valueNode.textContent = value; row.append(keyNode, valueNode); buildStatus.append(row);
  }
}
function renderToc(items: TocItem[]): void {
  tocOutput.replaceChildren();
  const add = (item: TocItem, depth: number): void => {
    const button = document.createElement('button'); button.type = 'button'; button.textContent = `${'· '.repeat(depth)}${item.title}`; button.addEventListener('click', () => { void controller?.command({ kind: 'gotoHref', href: item.href }); }); tocOutput.append(button);
    for (const child of item.children) add(child, depth + 1);
  };
  for (const item of items) add(item, 0);
}
function renderSearch(hits: Array<{ cfi: string; text: string }>): void {
  searchOutput.replaceChildren();
  for (const hit of hits) { const button = document.createElement('button'); button.type = 'button'; button.textContent = hit.text; button.addEventListener('click', () => { void controller?.command({ kind: 'gotoCfi', cfi: hit.cfi }); }); searchOutput.append(button); }
}
function updateFromReader(event: EventMessage): void {
  if (event.type !== 'event') return;
  const payload = event.payload; log(payload.kind);
  if (payload.kind === 'relocated') lastCfi = payload.location.cfi;
  if (payload.kind === 'metadata') { bookTitle = payload.title; bookAuthor = payload.author; if (bookReady) renderBookReady(); }
  if (payload.kind === 'toc') renderToc(payload.items);
  if (payload.kind === 'searchBatch') renderSearch(payload.hits);
  if (payload.kind === 'searchEnd') setState(payload.cancelled ? '搜索已取消' : '搜索完成');
  if (payload.kind === 'error') { readerFailure = payload.code; setState(`阅读器错误：${payload.code}`); }
}
function ensureController(): Promise<ReaderController> {
  if (controllerTask) return controllerTask;
  if (controller) return Promise.resolve(controller);
  controllerTask = (async () => {
    const store = await storePromise;
    const lease = await holdWriterLock(lockManager);
    writerLease = lease; renderStatus();
    const reader = new ReaderController({ iframe: frame, build, beforeClose: async () => {
      if (!currentFile || lease.mode !== 'write') return;
      await store.save({ id: 'demo', file: currentFile, cfi: lastCfi, style: lastStyle }); savedOnClose = true;
    }});
    controller = reader;
    reader.subscribe(updateFromReader);
    frame.src = `${build.readerOrigin}/`;
    try { await reader.start(); return reader; }
    catch (error) {
      if (activeDavProbe?.lease === lease) activeDavProbe.abort.abort(new DOMException('Reader lease failed', 'AbortError'));
      if (lease.mode === 'write') { lease.release(); await lease.done; }
      writerLease = undefined; controller = undefined; throw error;
    }
  })();
  const task = controllerTask;
  void task.catch(() => { if (controllerTask === task) controllerTask = undefined; });
  return task;
}
function openFile(file: File, mode: 'file' | 'cold-restore' = 'file', restoredCfi: string | null = null): Promise<void> {
  if (openingTask) return openingTask;
  if (closeTask) return Promise.reject(new Error('READER_CLOSING'));
  if (sessionFile) return Promise.reject(new Error('READER_ALREADY_OPENED'));
  sessionFile = file;
  const abort = new AbortController(); openingAbort = abort;
  openingTask = (async () => {
    openMode = mode; bookReady = false; bookTitle = ''; bookAuthor = ''; readerFailure = undefined;
    stateOutput.dataset.readerPhase = 'opening'; stateOutput.dataset.openMode = mode;
    setState(mode === 'cold-restore' ? '正在恢复上次的书' : `正在打开：${file.name}`);
    const reader = await ensureController();
    abort.signal.throwIfAborted();
    const initialCfi = mode === 'cold-restore' ? restoredCfi : null;
    lastCfi = initialCfi;
    const reply = await reader.command({ kind: 'openFile', file, initialCfi, style: lastStyle });
    abort.signal.throwIfAborted();
    if (reply.status !== 'accepted') throw new Error(reply.status === 'rejected' ? reply.code : 'OPEN_NOT_ACCEPTED');
    await waitForReaderReady(reader, abort.signal);
    currentFile = file; selectedFile = file; bookReady = true; renderBookReady();
  })().catch(error => {
    if (abort.signal.aborted) throw new DOMException('Open cancelled by close', 'AbortError');
    throw error;
  });
  const task = openingTask;
  void task.finally(() => { if (openingTask === task) { openingTask = undefined; openingAbort = undefined; } }).catch(() => {});
  return task;
}
async function replaceReaderFrame(): Promise<void> {
  const replacement = frame.cloneNode(false) as HTMLIFrameElement;
  replacement.removeAttribute('src');
  requiredElement<HTMLElement>('.reader-frame').replaceChildren(replacement);
  frame = replacement; controller = undefined; controllerTask = undefined; writerLease = undefined; sessionFile = undefined; currentFile = undefined; bookReady = false;
  renderStatus(); await ensureController();
}
function closeReader(): Promise<void> {
  if (closeTask) return closeTask;
  closeButton.disabled = true; openButton.disabled = true; savedOnClose = false;
  const readOnlyBook = Boolean(currentFile) && writerLease?.mode === 'read-only';
  const pendingOpen = openingTask;
  openingAbort?.abort(new DOMException('Open cancelled by close', 'AbortError'));
  activeDavProbe?.abort.abort(new DOMException('Reader lease closing', 'AbortError'));
  closeTask = (async () => {
    if (controllerTask) await controllerTask;
    await controller?.close();
    if (pendingOpen) await pendingOpen.catch(() => {});
    if (writerLease?.mode === 'write') {
      const lease = writerLease;
      if (activeDavProbe?.lease === lease) activeDavProbe.abort.abort(new DOMException('Reader lease released', 'AbortError'));
      lease.release(); await lease.done;
    }
    await replaceReaderFrame(); setState(savedOnClose ? '已关闭，位置已保存' : readOnlyBook ? '已关闭；另一个标签页正在使用，这次的位置没有保存' : '已关闭');
  })();
  const task = closeTask;
  void task.finally(() => { if (closeTask === task) closeTask = undefined; closeButton.disabled = false; openButton.disabled = false; }).catch(() => {});
  return task;
}
openButton.addEventListener('click', () => { const file = fileInput.files?.[0] ?? selectedFile; if (!file) { setState('请先选择 EPUB'); return; } void openFile(file).catch(error => { if (error instanceof DOMException && error.name === 'AbortError') return; const code = error instanceof Error ? error.message : 'UNKNOWN'; setState(code === 'READER_ALREADY_OPENED' ? `请先点「关闭并保存」，再打开另一本（${code}）` : `打开失败：${code}`); }); });
closeButton.addEventListener('click', () => { void closeReader().catch(error => setState(`关闭失败：${error instanceof Error ? error.message : 'UNKNOWN'}`)); });
clearButton.addEventListener('click', () => { void (async () => { if (writerLease?.mode !== 'write') { setState('另一个标签页正在使用，这里不能清除'); return; } await (await storePromise).remove('demo'); selectedFile = undefined; setState('已清除本机保存的书'); })().catch(error => setState(`清除失败：${error instanceof Error ? error.message : 'UNKNOWN'}`)); });
searchButton.addEventListener('click', () => { if (!controller) return; searchRequestId = crypto.randomUUID(); const request: ReaderRequest = { ...controller.context, type: 'command', requestId: searchRequestId, payload: { kind: 'search', query: searchInput.value } }; void controller.request(request).catch(error => setState(`搜索失败：${error instanceof Error ? error.message : 'UNKNOWN'}`)); });
cancelButton.addEventListener('click', () => { if (!controller || !searchRequestId) return; void controller.command({ kind: 'cancel', targetRequestId: searchRequestId }).catch(error => setState(`取消失败：${error instanceof Error ? error.message : 'UNKNOWN'}`)); });
prevButton.addEventListener('click', () => { void controller?.command({ kind: 'turn', direction: -1, unit: 'page' }); });
nextButton.addEventListener('click', () => { void controller?.command({ kind: 'turn', direction: 1, unit: 'page' }); });
themeInput.addEventListener('change', () => { lastStyle = { ...lastStyle, theme: themeInput.value === 'dark' ? 'dark' : 'paper' }; void controller?.command({ kind: 'style', value: lastStyle }); });
window.addEventListener('message', event => { if (event.origin !== build.readerOrigin || event.source !== frame?.contentWindow || !validPreparation(event.data)) return; setPreparation(event.data); });
window.addEventListener('zen-read-offline', event => { const detail = (event as CustomEvent<OfflinePreparation>).detail; if (detail) setPreparation(preparationMessage(detail.side, detail.buildId, detail.state, detail.reason)); });
function renderDavResult(state: string, reason: string, pages: number): void {
  davOutput.dataset.state = state; davOutput.dataset.reason = reason; davOutput.dataset.pages = String(pages); davOutput.value = `${reason} · 已验证页数 ${pages}`;
}
davProbe.addEventListener('click', () => {
  if (activeDavProbe) return;
  const scenario = davScenario.value as DavFixtureScenario;
  const lease = writerLease;
  if (scenario === 'write' && (closeTask || lease?.mode !== 'write')) { renderDavResult('blocked', 'READ_ONLY', 0); return; }
  const probe = { abort: new AbortController(), lease };
  activeDavProbe = probe;
  davProbe.disabled = true; renderDavResult('running', 'RUNNING', 0);
  void probeDavFixture(scenario, probe.abort.signal, { explicitFixtureWrite: scenario === 'write' && davExplicitWrite.checked && lease?.mode === 'write' })
    .then(result => renderDavResult(result.state, result.reason, result.pages))
    .catch(() => renderDavResult('blocked', probe.abort.signal.aborted ? 'ABORTED' : 'PROBE_FAILED', 0))
    .finally(() => { if (activeDavProbe === probe) activeDavProbe = undefined; davProbe.disabled = false; });
});
renderStatus();
openButton.disabled = true;
void registerOffline('app', build).then(result => { preparation.app = result; renderStatus(); }).catch(error => setState(`A源离线注册失败：${error instanceof Error ? error.message : 'UNKNOWN'}`));
void ensureController().then(async () => { const saved: M0BookSnapshot | undefined = await (await storePromise).load('demo'); if (saved) { lastStyle = saved.style; themeInput.value = lastStyle.theme; await openFile(saved.file, 'cold-restore', saved.cfi); } }).catch(error => { if (error instanceof DOMException && error.name === 'AbortError') return; bookReady = false; stateOutput.dataset.readerPhase = 'failed'; setState(`阅读器启动失败：${error instanceof Error ? error.message : 'UNKNOWN'}`); }).finally(() => { if (!closeTask) openButton.disabled = false; });
