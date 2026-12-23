import { useCallback, useEffect, useRef, useState, useSyncExternalStore, type FormEvent, type ReactNode, type RefObject } from 'react';
import type { AnnotationView, BookView, Snapshot } from '../../src/domain/contracts';
import { ReadingSession, type SessionView } from '../../src/domain/reader';
import type { SafeStyle, TocItem } from '../../src/reader/protocol';
import { useAnnotations, useServices, useSnapshot, useTitle } from './context';
import { NoteBody } from './notes';
import { href, navigate } from './routes';
import { explain, percent, syncText } from './text';
import { Empty, Icon } from './ui';

type Panel = 'toc' | 'search' | 'notes' | 'style';
const media = (query: string) => { const list = window.matchMedia(query); return { subscribe: (listener: () => void) => { list.addEventListener('change', listener); return () => list.removeEventListener('change', listener); }, get: () => list.matches }; };
const docked = media('(min-width: 62rem)');

/** Fetches what is needed to open the book, then hands over to the open book. */
export function Reader({ ws, hash, annotation }: { ws: string; hash: string; annotation: string | null }) {
  const { client } = useServices();
  const snapshot = useSnapshot(ws), notes = useAnnotations(ws, hash);
  const book = snapshot.state === 'ready' ? snapshot.value.books.find(item => item.hash === hash) : undefined;
  const [file, setFile] = useState<Blob | null>(null), [error, setError] = useState<string | null>(null), [attempt, setAttempt] = useState(0);
  // What the book looked like when it was opened. Later syncs must not move the reader.
  const opened = useRef<{ book: BookView; notes: AnnotationView[] } | null>(null);
  const available = book !== undefined, back = href({ page: 'library', ws });
  useTitle(book?.title ?? '阅读');
  useEffect(() => {
    if (!available) return;
    let active = true; setError(null);
    void client.download(ws, hash).then(result => { if (!active) return; if (result.ok) setFile(result.value); else setError(result.code); });
    return () => { active = false; };
  }, [client, ws, hash, available, attempt]);
  const message = (title: string, children: ReactNode) => <main className="page"><Empty title={title}>{children}<a className="button" href={back}>回到书架</a></Empty></main>;
  if (snapshot.state === 'error') return message('打不开这本书', <p role="alert">{explain(snapshot.code)}</p>);
  if (snapshot.state === 'loading' || notes.state === 'loading') return <p className="boot" role="status">正在打开…</p>;
  if (!book) return message('这本书不在书架上', <p role="alert">{explain('BOOK_NOT_AVAILABLE')}。</p>);
  if (error) return message('书没有下载下来', <><p role="alert">{explain(error)}</p>{error !== 'NOT_CONNECTED' && <button type="button" className="primary" onClick={() => setAttempt(attempt + 1)}>重新下载</button>}</>);
  if (!file) return message(`正在下载《${book.title}》`, <><p role="status">下载后会留在这个浏览器里，断网也能读。</p><button type="button" onClick={() => { client.cancelDownload(ws, hash); navigate({ page: 'library', ws }); }}>取消下载</button></>);
  opened.current ??= { book, notes: notes.state === 'ready' ? notes.value : [] };
  const cfi = (annotation && opened.current.notes.find(item => item.uuid === annotation)?.cfi) || opened.current.book.location;
  return <OpenBook snapshot={snapshot.value} book={book} file={file} cfi={cfi} notes={notes.state === 'ready' ? notes.value : opened.current.notes} retry={() => { opened.current = null; setFile(null); setAttempt(attempt + 1); }} />;
}

function OpenBook({ snapshot, book, file, cfi, notes, retry }: { snapshot: Snapshot; book: BookView; file: Blob; cfi: string | null; notes: AnnotationView[]; retry: () => void }) {
  const { client, auto, build, style, setStyle, onReaderPreparation } = useServices();
  const ws = snapshot.workspace.id, isLocal = snapshot.workspace.type === 'local';
  const canvas = useRef<HTMLDivElement>(null), [session, setSession] = useState<ReadingSession | null>(null);
  const wide = useSyncExternalStore(docked.subscribe, docked.get);
  const [panel, setPanel] = useState<Panel | null>(() => docked.get() ? 'toc' : null);
  const [leaving, setLeaving] = useState(false);
  const opener = useRef<HTMLElement | null>(null), searchInput = useRef<HTMLInputElement>(null);
  const live = useRef({ open: (_panel: Panel) => {}, close: () => {}, notes, style });
  live.current.notes = notes; live.current.style = style;

  const show = useCallback((next: Panel) => { if (document.activeElement instanceof HTMLElement && document.activeElement.closest('.reader-bar')) opener.current = document.activeElement; setPanel(next); if (next === 'search') requestAnimationFrame(() => searchInput.current?.focus()); }, []);
  const hide = useCallback(() => { setPanel(null); (opener.current ?? document.querySelector<HTMLElement>('.reader-bar button'))?.focus(); opener.current = null; }, []);
  live.current.open = show; live.current.close = hide;

  useEffect(() => {
    const next: ReadingSession = new ReadingSession({
      facade: client, build, ws, book: book.hash, file, cfi, style: live.current.style, annotations: live.current.notes, onPreparation: onReaderPreparation,
      mount: () => { const frame = document.createElement('iframe'); frame.id = 'reader-frame'; frame.title = `《${book.title}》正文`; frame.setAttribute('sandbox', 'allow-scripts allow-same-origin'); canvas.current!.replaceChildren(frame); return frame; },
      onShortcut: action => { if (action === 'closePanel') live.current.close(); else live.current.open(action); },
      onTap: x => { if (!window.matchMedia('(pointer: coarse)').matches || !canvas.current) return; const at = x / canvas.current.clientWidth; if (at < 0.3) void next.turn(-1); else if (at > 0.7) void next.turn(1); },
    });
    setSession(next);
    void next.open();
    const save = (): void => { if (document.visibilityState === 'hidden') void next.flush(); };
    document.addEventListener('visibilitychange', save);
    window.addEventListener('pagehide', save);
    return () => {
      document.removeEventListener('visibilitychange', save); window.removeEventListener('pagehide', save);
      void next.close().then(async closed => { if (!closed) await next.close({ discard: true }); auto.now(ws); });
    };
    // The session belongs to one opened file; everything else reaches it through its methods.
  }, [client, build, ws, book.hash, file, cfi]);
  useEffect(() => { session?.setAnnotations(notes); }, [session, notes]);
  const view = useSyncExternalStore(session?.subscribe ?? noSubscription, () => session?.view ?? null);
  const saved = view?.save === 'saved';
  useEffect(() => { if (saved) auto.afterReading(ws); }, [saved, auto, ws, view?.fraction]);
  useEffect(() => { if (view?.annotation) show('notes'); }, [view?.annotation, show]);
  const atRisk = view?.save === 'failed';
  useEffect(() => { if (!atRisk) return; const ask = (event: BeforeUnloadEvent): void => event.preventDefault(); window.addEventListener('beforeunload', ask); return () => window.removeEventListener('beforeunload', ask); }, [atRisk]);
  useEffect(() => {
    const key = (event: KeyboardEvent): void => {
      if (event.isComposing || event.defaultPrevented) return;
      if ((event.ctrlKey || event.metaKey) && !event.altKey && event.key.toLowerCase() === 'f') { event.preventDefault(); show('search'); return; }
      if (event.key === 'Escape' && panel) { event.preventDefault(); hide(); return; }
      if (event.ctrlKey || event.metaKey || event.altKey || (event.target instanceof Element && event.target.closest('input, select, textarea, dialog, .reader-panel'))) return;
      const direction = ['ArrowRight', 'ArrowDown', 'PageDown'].includes(event.key) ? 1 : ['ArrowLeft', 'ArrowUp', 'PageUp'].includes(event.key) ? -1 : 0;
      if (direction) { event.preventDefault(); void session?.turn(direction as 1 | -1); }
    };
    window.addEventListener('keydown', key);
    return () => window.removeEventListener('keydown', key);
  }, [session, panel, show, hide]);

  const leave = async (): Promise<void> => {
    if (session && !await session.flush()) { setLeaving(true); return; }
    navigate({ page: 'library', ws });
  };
  const restyle = (next: SafeStyle): void => { setStyle(next); session?.setStyle(next); };
  const ready = view?.phase === 'ready', closeAfterJump = (): void => { if (!wide) hide(); };
  const toggle = (name: Panel, label: string) => <button type="button" className="tool" aria-expanded={panel === name} aria-controls="reader-panel" onClick={event => { if (panel === name) hide(); else { opener.current = event.currentTarget; show(name); } }}><Icon name={name} /><span>{label}</span></button>;
  return (
    <div className="reader" data-theme={style.theme} data-phase={view?.phase ?? 'opening'}>
      <header className="reader-bar">
        <button type="button" className="tool" onClick={() => void leave()}><Icon name="back" /><span>书架</span></button>
        <h1>{book.title}</h1>
        <SaveStatus view={view} snapshot={isLocal ? null : snapshot} />
        <div className="tools">{toggle('toc', '目录')}{toggle('search', '搜索')}{toggle('notes', '笔记')}{toggle('style', '排版')}</div>
      </header>
      <Notices view={view} session={session} book={book} leaving={leaving} onLeave={() => { void session?.close({ discard: true }).then(() => navigate({ page: 'library', ws })); }} />
      <div className="reader-body">
        {panel && (
          <aside id="reader-panel" className={`reader-panel panel-${panel}`} aria-label={{ toc: '目录', search: '搜索', notes: '笔记', style: '排版' }[panel]}>
            <header><h2>{{ toc: '目录', search: '书内搜索', notes: '笔记', style: '排版' }[panel]}</h2><button type="button" className="icon-button" aria-label="收起" onClick={hide}><Icon name="close" /></button></header>
            {panel === 'toc' && <Toc items={view?.toc ?? []} current={view?.chapterHref ?? null} ready={ready} onOpen={item => { void session?.jumpToHref(item); closeAfterJump(); }} />}
            {panel === 'search' && <Search view={view} session={session} input={searchInput} onOpen={hit => { void session?.jumpToCfi(hit); closeAfterJump(); }} />}
            {panel === 'notes' && <NoteList notes={notes} isLocal={isLocal} active={view?.annotation ?? null} onOpen={note => { void session?.jumpToCfi(note); closeAfterJump(); }} />}
            {panel === 'style' && <StyleForm style={style} onChange={restyle} />}
          </aside>
        )}
        <div className="canvas">
          <div ref={canvas} className="canvas-frame" />
          {!ready && (
            <div className="cover-sheet">
              {view?.phase === 'failed' ? <Empty title="这本书打不开"><p role="alert">{explain(view.error ?? '')}</p><button type="button" className="primary" onClick={retry}>重新打开</button></Empty>
                : <p role="status">{view?.phase === 'updating' ? '正在更新阅读器，请稍候…' : '正在打开…'}</p>}
            </div>
          )}
        </div>
      </div>
      <footer className="reader-foot">
        <button type="button" className="tool" onClick={() => void session?.turn(-1)} aria-disabled={!ready}><Icon name="prev" /><span>上一页</span></button>
        <p><span className="chapter">{view?.chapterTitle}</span><span data-testid="fraction">{ready && percent(view.fraction)}</span></p>
        <button type="button" className="tool" onClick={() => void session?.turn(1)} aria-disabled={!ready}><span>下一页</span><Icon name="next" /></button>
      </footer>
    </div>
  );
}
const noSubscription = () => () => {};

function SaveStatus({ view, snapshot }: { view: SessionView | null; snapshot: Snapshot | null }) {
  const save = view?.save ?? 'idle';
  const local = { idle: '', unsaved: '未保存', saving: '保存中', saved: '已保存在本机', failed: '没有保存', readOnly: '只读' }[save];
  const cloud = snapshot && save !== 'failed' && save !== 'readOnly' ? snapshot.sync.phase === 'failed' ? '同步失败' : snapshot.pending ? '待同步' : save === 'saved' || save === 'idle' ? snapshot.cloudConfirmedAt ? '云端已确认' : '' : '' : '';
  // Announced only when something needs attention, not on every page turn.
  return <p className={`save ${save}`} data-save={save} title={snapshot ? syncText(snapshot).text : undefined} role={save === 'failed' ? 'alert' : undefined}>{[local, cloud].filter(Boolean).join(' · ')}</p>;
}

function Notices({ view, session, book, leaving, onLeave }: { view: SessionView | null; session: ReadingSession | null; book: BookView; leaving: boolean; onLeave: () => void }) {
  const [busy, setBusy] = useState(false), [taken, setTaken] = useState(false), [copied, setCopied] = useState(false);
  if (!view || !session) return null;
  const position = (): string => { const at = session.unsavedPosition; return `《${book.title}》\n读到 ${percent(at?.fraction ?? view.fraction)}${view.chapterTitle ? `（${view.chapterTitle}）` : ''}\n位置：${at?.cfi ?? ''}\n`; };
  const download = (): void => { const url = URL.createObjectURL(new Blob([position()], { type: 'text/plain;charset=utf-8' })), link = document.createElement('a'); link.href = url; link.download = '阅读位置.txt'; link.click(); setTimeout(() => URL.revokeObjectURL(url), 10_000); };
  return (
    <div className="reader-notices">
      {view.save === 'failed' && (
        <div className="notice error" role="alert">
          <p>阅读位置没有保存：{explain(view.saveError ?? '')}。</p>
          <div className="actions">
            <button type="button" className="primary" onClick={() => void session.flush()}>重新保存</button>
            <button type="button" onClick={() => void navigator.clipboard.writeText(position()).then(() => setCopied(true), download)}>{copied ? '已复制' : '复制位置'}</button>
            <button type="button" onClick={download}>下载位置</button>
            {leaving && <button type="button" className="danger" onClick={onLeave}>不保存，回到书架</button>}
          </div>
        </div>
      )}
      {view.save === 'readOnly' && view.phase === 'ready' && (
        <div className="notice warning" role="status">
          <p>{taken ? '还在被另一个标签页使用。' : '这里只能阅读，位置不会保存：这本书已在另一个标签页打开，或浏览器不支持安全保存。'}</p>
          <button type="button" aria-disabled={busy} onClick={() => { if (busy) return; setBusy(true); void session.takeWriter().then(done => { setTaken(!done); setBusy(false); }); }}>已关闭另一页，在这里保存</button>
        </div>
      )}
      {view.positionLost && <div className="notice warning" role="status"><p>在这个文件里找不到上次的位置，已从头打开。翻页前，原来的位置不会改动。</p><button type="button" onClick={() => session.dismissPositionNotice()}>知道了</button></div>}
      {view.link && <div className="notice" role="status"><p>书里的链接指向 {new URL(view.link).hostname}</p><div className="actions"><a className="button" href={view.link} target="_blank" rel="noopener noreferrer" onClick={() => session.dismissLink()}>打开网页</a><button type="button" onClick={() => session.dismissLink()}>忽略</button></div></div>}
    </div>
  );
}

function Toc({ items, current, ready, onOpen }: { items: TocItem[]; current: string | null; ready: boolean; onOpen: (href: string) => void }) {
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const list = box.current, entry = list?.querySelector<HTMLElement>('[aria-current]');
    if (!list || !entry) return;
    // Scrolls the panel only; scrollIntoView would move the page as well.
    const top = entry.offsetTop, bottom = top + entry.offsetHeight;
    if (top < list.scrollTop || bottom > list.scrollTop + list.clientHeight) list.scrollTop = top - list.clientHeight / 3;
  }, [current, items]);
  // Titles such as "Notes" repeat under every chapter, so only the first entry with the link is marked.
  let marked = false;
  const level = (entries: TocItem[]): ReactNode => <ul>{entries.map((item, index) => {
    const here = !marked && item.href !== '' && item.href === current; if (here) marked = true;
    return <li key={index}>{item.href ? <button type="button" aria-current={here ? 'location' : undefined} onClick={() => onOpen(item.href)}>{item.title}</button> : <span>{item.title}</span>}{item.children.length > 0 && level(item.children)}</li>;
  })}</ul>;
  return <div ref={box} className="panel-scroll toc">{items.length ? level(items) : <p className="hint">{ready ? '这本书没有目录。' : '书打开后会列出章节。'}</p>}</div>;
}

function Search({ view, session, input, onOpen }: { view: SessionView | null; session: ReadingSession | null; input: RefObject<HTMLInputElement | null>; onOpen: (cfi: string) => void }) {
  const search = view?.search ?? null;
  const [query, setQuery] = useState(search?.query ?? '');
  const submit = (event: FormEvent): void => { event.preventDefault(); session?.search(query); };
  const status = !search ? '' : search.state === 'running' ? `正在搜索 ${Math.round(search.progress * 100)}%，已找到 ${search.hits.length} 处` : search.state === 'failed' ? '搜索没有完成，请重试' : search.truncated ? `结果太多，只列出前 ${search.hits.length} 处` : search.state === 'cancelled' ? `已停止，找到 ${search.hits.length} 处` : search.hits.length ? `找到 ${search.hits.length} 处` : `没有找到「${search.query}」`;
  return (
    <>
      <form className="search-form" role="search" onSubmit={submit}>
        <input ref={input} type="search" value={query} onChange={event => setQuery(event.target.value)} aria-label="要找的文字" maxLength={512} />
        {search?.state === 'running' ? <button type="button" onClick={() => session?.cancelSearch()}>停止</button> : <button type="submit" className="primary">搜索</button>}
      </form>
      <p className="hint search-status" role="status">{status}</p>
      <ul className="panel-scroll hits">{search?.hits.map((hit, index) => <li key={index}><button type="button" onClick={() => onOpen(hit.cfi)}>{(index === 0 || search.hits[index - 1]!.chapter !== hit.chapter) && <small>{hit.chapter}</small>}<Marked text={hit.text} query={search.query} /></button></li>)}</ul>
    </>
  );
}
function Marked({ text, query }: { text: string; query: string }) {
  const at = text.toLocaleLowerCase().indexOf(query.toLocaleLowerCase());
  return at < 0 ? <span>{text}</span> : <span>{text.slice(0, at)}<mark>{text.slice(at, at + query.length)}</mark>{text.slice(at + query.length)}</span>;
}

function NoteList({ notes, isLocal, active, onOpen }: { notes: AnnotationView[]; isLocal: boolean; active: SessionView['annotation']; onOpen: (cfi: string) => void }) {
  const box = useRef<HTMLUListElement>(null);
  useEffect(() => { if (active) box.current?.querySelector<HTMLElement>(`[data-uuid="${CSS.escape(active.uuid)}"]`)?.focus(); }, [active]);
  if (!notes.length) return <div className="panel-scroll"><p className="hint">{isLocal ? '网页版暂时不能做笔记。连接 WebDAV 后，可以看到手机上的笔记。' : '这本书还没有笔记。在 Android 应用里划线，同步后会出现在这里。'}</p></div>;
  return <ul ref={box} className="panel-scroll notes">{notes.map(note => <li key={note.uuid}><button type="button" className="note" data-uuid={note.uuid} aria-current={active?.uuid === note.uuid || undefined} onClick={() => onOpen(note.cfi)}><NoteBody note={note} /></button></li>)}</ul>;
}

function StyleForm({ style, onChange }: { style: SafeStyle; onChange: (style: SafeStyle) => void }) {
  const step = (label: string, value: string, change: (direction: -1 | 1) => SafeStyle | null) => {
    const less = change(-1), more = change(1);
    return <div className="stepper" role="group" aria-label={label}><span>{label}</span><button type="button" aria-label={`减小${label}`} aria-disabled={!less} onClick={() => { if (less) onChange(less); }}>−</button><output aria-live="polite">{value}</output><button type="button" aria-label={`增大${label}`} aria-disabled={!more} onClick={() => { if (more) onChange(more); }}>＋</button></div>;
  };
  return (
    <div className="panel-scroll style-form">
      {step('字号', `${style.fontSize}`, direction => { const fontSize = style.fontSize + direction * 2; return fontSize < 16 || fontSize > 32 ? null : { ...style, fontSize }; })}
      {step('行距', style.lineHeight.toFixed(1), direction => { const lineHeight = Math.round((style.lineHeight + direction * 0.2) * 10) / 10; return lineHeight < 1.3 || lineHeight > 2.1 ? null : { ...style, lineHeight }; })}
      <fieldset><legend>背景</legend>{(['paper', 'dark'] as const).map(theme => <label key={theme}><input type="radio" name="theme" checked={style.theme === theme} onChange={() => onChange({ ...style, theme })} />{theme === 'paper' ? '纸色' : '深色'}</label>)}</fieldset>
    </div>
  );
}
