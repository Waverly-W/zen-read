import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { WorkspaceView } from '../../src/domain/contracts';
import { checkImage } from '../../src/domain/epub-metadata';
import type { SwBuild } from '../../src/offline/lifecycle';
import { registerOffline, type OfflinePreparation } from '../../src/offline/register';
import { warmReader } from '../../src/reader/connect';
import type { SafeStyle } from '../../src/reader/protocol';
import { importEarlierBook } from '../../src/storage/earlier';
import type { LockManagerLike } from '../../src/storage/locks';
import { openDatabase, storageCode } from '../../src/storage/schema';
import { LibraryStorage } from '../../src/storage/storage';
import { AutoSync } from '../../src/sync/auto';
import { LibraryClient } from '../../src/sync/client';
import { ServicesProvider, type Services } from './context';
import { Connect } from './connect';
import { Library } from './library';
import { Notes } from './notes';
import { PairElsewhere } from './pair';
import { Reader } from './reader';
import { href, useRoute } from './routes';
import { Settings } from './settings';
import { explain } from './text';
import { Empty, Icon } from './ui';

declare const __WEB_BUILD__: SwBuild;
const build = __WEB_BUILD__;
const STYLE: SafeStyle = { fontSize: 20, lineHeight: 1.7, theme: 'paper', desktopPageInput: true, allowScript: false };
type Core = { client: LibraryClient; auto: AutoSync; local: string; style: SafeStyle; workspaces: WorkspaceView[]; closed: Promise<void> };

async function start(): Promise<Core> {
  const db = await openDatabase();
  const closed = new Promise<void>(resolve => { db.on('versionchange', () => { db.close(); resolve(); }); db.on('close', () => resolve()); });
  const locks = 'locks' in navigator ? navigator.locks as unknown as LockManagerLike : undefined;
  const channel = 'BroadcastChannel' in window ? new BroadcastChannel('zen-read') : undefined;
  const storage = new LibraryStorage(db);
  const client = new LibraryClient({ storage, locks, loopback: build.appOrigin.startsWith('http://localhost:'), broadcast: ws => channel?.postMessage({ ws }), checkImage });
  // Only a hint that something changed: whoever hears it reads the database again.
  channel?.addEventListener('message', event => { const ws = (event.data as { ws?: unknown } | null)?.ws; if (typeof ws === 'string') client.refresh(ws); });
  const local = await storage.localWorkspace();
  await importEarlierBook(storage, local, locks).catch(() => null);
  const saved = await storage.setting<Partial<SafeStyle>>('style');
  return { client, auto: new AutoSync(client), local, style: { ...STYLE, ...saved }, workspaces: await storage.workspaces(), closed };
}
let starting: Promise<Core> | undefined;

export function App() {
  const [core, setCore] = useState<Core | null>(null);
  const [failure, setFailure] = useState<string | null>(null);
  useEffect(() => { (starting ??= start()).then(value => { setCore(value); void value.closed.then(() => setFailure('DATABASE_CLOSED')); }, error => setFailure(storageCode(error))); }, []);
  if (failure) return <main className="page"><Empty title="书库打不开"><p role="alert">{explain(failure)}</p><button type="button" className="primary" onClick={() => location.reload()}>重新载入页面</button></Empty></main>;
  if (!core) return <p className="boot" role="status">正在打开书库…</p>;
  return <Ready core={core} />;
}

function Ready({ core }: { core: Core }) {
  const { client, auto, local } = core;
  const route = useRoute();
  const [workspaces, setWorkspaces] = useState(core.workspaces);
  const [style, setStyleState] = useState(core.style);
  const [app, setApp] = useState<OfflinePreparation>({ side: 'app', buildId: build.buildId, state: 'installing' });
  const [reader, setReader] = useState<OfflinePreparation>({ side: 'reader', buildId: build.buildId, state: 'installing' });
  const warm = useRef<HTMLDivElement>(null);
  const reloadWorkspaces = useCallback(async () => setWorkspaces(await client.storage.workspaces()), [client]);
  const setStyle = useCallback((next: SafeStyle) => { setStyleState(next); void client.storage.saveSetting('style', { fontSize: next.fontSize, lineHeight: next.lineHeight, theme: next.theme }).catch(() => {}); }, [client]);
  const onReaderPreparation = useCallback<Services['onReaderPreparation']>(({ side, buildId, state, reason }) => setReader({ side, buildId, state, ...(reason ? { reason } : {}) }), []);
  useEffect(() => {
    const receive = (event: Event): void => { const detail = (event as CustomEvent<OfflinePreparation>).detail; if (detail?.side === 'app') setApp(detail); };
    window.addEventListener('zen-read-offline', receive);
    void registerOffline('app', build).then(setApp, () => setApp({ side: 'app', buildId: build.buildId, state: 'error' }));
    return () => window.removeEventListener('zen-read-offline', receive);
  }, []);
  const reading = route.page === 'read';
  const readerDone = reader.state !== 'installing';
  useEffect(() => {
    if (reading || readerDone) return;
    return warmReader(build, () => { const frame = document.createElement('iframe'); frame.setAttribute('sandbox', 'allow-scripts allow-same-origin'); frame.title = '准备阅读器'; frame.tabIndex = -1; warm.current!.replaceChildren(frame); return frame; }, onReaderPreparation);
  }, [reading, readerDone, onReaderPreparation]);

  const services = useMemo<Services>(() => ({ client, auto, build, local, workspaces, reloadWorkspaces, style, setStyle, offline: { app, reader }, onReaderPreparation }), [client, auto, local, workspaces, reloadWorkspaces, style, setStyle, app, reader, onReaderPreparation]);
  const chosen = 'ws' in route && route.ws ? route.ws : local;
  const workspace = workspaces.find(item => item.id === chosen);
  let page;
  // An unknown workspace is never silently replaced by another account.
  if ('ws' in route && !workspace) page = <Empty title="找不到这个书库"><p>它可能已从这个浏览器移除。</p><a className="button primary" href={href({ page: 'library', ws: local })}>打开本机书库</a></Empty>;
  else if (route.page === 'read') return <ServicesProvider value={services}><Reader key={`${route.ws}/${route.book}/${route.annotation ?? ''}`} ws={route.ws} hash={route.book} annotation={route.annotation} /></ServicesProvider>;
  else if (route.page === 'notes') page = <Notes key={route.ws} ws={route.ws} />;
  else if (route.page === 'connect') page = <Connect />;
  else if (route.page === 'pair') page = <PairElsewhere />;
  else if (route.page === 'settings') page = <Settings />;
  else page = <Library key={chosen} ws={chosen} />;
  return (
    <ServicesProvider value={services}>
      <a className="skip" href="#content" onClick={event => { event.preventDefault(); document.getElementById('content')?.focus(); }}>跳到内容</a>
      <div className="shell">
        <nav className="side" aria-label="主导航">
          <p className="brand"><Icon name="book" />Zen Read</p>
          <ul>
            {workspaces.map(item => <li key={item.id}><a href={href({ page: 'library', ws: item.id })} title={item.type === 'account' ? `${item.username} · ${item.baseURL}` : undefined} aria-current={route.page === 'library' && chosen === item.id ? 'page' : undefined}><Icon name={{ local: 'device', account: 'cloud', backup: 'archive' }[item.type] as 'device' | 'cloud' | 'archive'} /><span>{item.label}</span></a></li>)}
            <li><a href={href({ page: 'connect' })} aria-current={route.page === 'connect' ? 'page' : undefined}><Icon name="add" /><span>连接 WebDAV</span></a></li>
          </ul>
          <ul>
            {workspace && <li><a href={href({ page: 'notes', ws: chosen })} aria-current={route.page === 'notes' ? 'page' : undefined}><Icon name="notes" /><span>笔记</span></a></li>}
            <li><a href={href({ page: 'settings' })} aria-current={route.page === 'settings' ? 'page' : undefined}><Icon name="settings" /><span>设置</span></a></li>
          </ul>
        </nav>
        <main id="content" className="page" tabIndex={-1}>{page}</main>
      </div>
      <div ref={warm} className="warm" aria-hidden="true" />
    </ServicesProvider>
  );
}
