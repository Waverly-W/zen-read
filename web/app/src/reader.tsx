import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore, type FormEvent, type ReactNode, type RefObject } from 'react';
import type { AnnotationView, BookView, Outcome, Snapshot } from '../../src/domain/contracts';
import { ReadingSession, type SessionView } from '../../src/domain/reader';
import type { SafeStyle, TocItem } from '../../src/reader/protocol';
import { useAnnotations, useServices, useSnapshot, useTitle } from './context';
import { MarkMenu, useMarkEditor } from './marks';
import { NoteActions, NoteBody } from './notes';
import { href, navigate } from './routes';
import { explain, percent, syncText } from './text';
import { Empty, Icon, download, keepInView, useSteps } from './ui';

type Panel = 'toc' | 'search' | 'notes' | 'style';
const PANELS: Record<Panel, string> = { toc: '目录', search: '书内搜索', notes: '笔记', style: '排版' };
/** Notes have their own side, so they can stay open next to the contents. */
const sideOf = (panel: Panel): 'left' | 'right' => panel === 'notes' ? 'right' : 'left';
const toggleOf = (panel: Panel) => document.querySelector<HTMLElement>(`.reader-bar [data-panel=${panel}]`);
const media = (query: string) => { const list = window.matchMedia(query); return { subscribe: (listener: () => void) => { list.addEventListener('change', listener); return () => list.removeEventListener('change', listener); }, get: () => list.matches }; };
const docked = media('(min-width: 62rem)');
/** Room for a panel on each side and 640px of text between them. */
const roomy = media('(min-width: 80.5rem)');

/** Fetches what is needed to open the book, then hands over to the open book. */
export function Reader({ ws, hash, annotation }: { ws: string; hash: string; annotation: string | null }) {
  const { client } = useServices();
  const snapshot = useSnapshot(ws), notes = useAnnotations(ws, hash);
  const book = snapshot.state === 'ready' ? snapshot.value.books.find(item => item.hash === hash) : undefined;
  const [file, setFile] = useState<Blob | null>(null), [error, setError] = useState<string | null>(null), [attempt, setAttempt] = useState(0);
  // What the book looked like when it was opened. Later syncs must not move the reader.
  const opened = useRef<{ book: BookView; notes: AnnotationView[] } | null>(null);
  const available = book !== undefined, absent = book?.availability === 'absent', back = href({ page: 'library', ws });
  useTitle(book?.title ?? '阅读');
  useEffect(() => {
    if (!available || absent) return;
    let active = true; setError(null);
    void client.download(ws, hash).then(result => { if (!active) return; if (result.ok) setFile(result.value); else setError(result.code); });
    return () => { active = false; };
  }, [client, ws, hash, available, absent, attempt]);
  const message = (title: string, children: ReactNode) => <main className="page"><Empty title={title}>{children}<a className="button" href={back}>回到书架</a></Empty></main>;
  if (snapshot.state === 'error') return message('打不开这本书', <p role="alert">{explain(snapshot.code)}</p>);
  if (snapshot.state === 'loading' || notes.state === 'loading') return <p className="boot" role="status">正在打开…</p>;
  if (!book) return message('这本书不在书架上', <p role="alert">{explain('BOOK_NOT_AVAILABLE')}。</p>);
  if (error) return message('书没有下载下来', <><p role="alert">{explain(error)}</p>{error !== 'NOT_CONNECTED' && <button type="button" className="primary" onClick={() => setAttempt(attempt + 1)}>重新下载</button>}</>);
  if (book.availability === 'absent') return message('备份里没有这本书的文件', <p>笔记仍可以在「笔记」里查看。</p>);
  if (!file) return message(`正在下载《${book.title}》`, <><p role="status">下载后会留在这个浏览器里，断网也能读。</p><button type="button" onClick={() => { client.cancelDownload(ws, hash); navigate({ page: 'library', ws }); }}>取消下载</button></>);
  opened.current ??= { book, notes: notes.state === 'ready' ? notes.value : [] };
  const cfi = (annotation && opened.current.notes.find(item => item.uuid === annotation)?.cfi) || opened.current.book.location;
  return <OpenBook snapshot={snapshot.value} book={book} file={file} cfi={cfi} notes={notes.state === 'ready' ? notes.value : opened.current.notes} retry={() => { opened.current = null; setFile(null); setAttempt(attempt + 1); }} />;
}

function OpenBook({ snapshot, book, file, cfi, notes, retry }: { snapshot: Snapshot; book: BookView; file: Blob; cfi: string | null; notes: AnnotationView[]; retry: () => void }) {
  const { client, auto, build, style, setStyle, onReaderPreparation } = useServices();
  const ws = snapshot.workspace.id, isLocal = snapshot.workspace.type !== 'account', isBackup = snapshot.workspace.type === 'backup';
  const canvas = useRef<HTMLDivElement>(null), [session, setSession] = useState<ReadingSession | null>(null);
  const wide = useSyncExternalStore(docked.subscribe, docked.get), both = useSyncExternalStore(roomy.subscribe, roomy.get);
  // The last one opened comes last. A window that became too narrow for two shows only that one.
  const [panels, setPanels] = useState<Panel[]>(() => docked.get() ? ['toc'] : []);
  const shown = both ? panels : panels.slice(-1);
  const [leaving, setLeaving] = useState(false);
  const searchInput = useRef<HTMLInputElement>(null);
  const [markError, setMarkError] = useState<string | null>(null);
  const live = useRef({ notes, style, shown });
  live.current = { notes, style, shown };

  const show = useCallback((next: Panel) => { setPanels(open => [...open.filter(panel => roomy.get() && sideOf(panel) !== sideOf(next)), next]); if (next === 'search') requestAnimationFrame(() => searchInput.current?.focus()); }, []);
  /** Closes the given panel, or the one in use, or the last one opened. Focus goes to its button. */
  const hide = useCallback((which?: Panel) => {
    const { shown } = live.current, panel = which ?? shown.find(name => document.activeElement?.closest(`.panel-${name}`)) ?? shown.at(-1);
    if (!panel) return;
    setPanels(open => roomy.get() ? open.filter(name => name !== panel) : []);
    toggleOf(panel)?.focus();
  }, []);

  useEffect(() => {
    const next: ReadingSession = new ReadingSession({
      facade: client, build, ws, book: book.hash, file, cfi, style: live.current.style, annotations: live.current.notes, onPreparation: onReaderPreparation,
      mount: () => { const frame = document.createElement('iframe'); frame.id = 'reader-frame'; frame.title = `《${book.title}》正文`; frame.setAttribute('sandbox', 'allow-scripts allow-same-origin'); canvas.current!.replaceChildren(frame); return frame; },
      onShortcut: action => { if (action === 'closePanel') hide(); else show(action); },
      onTap: x => { if (!window.matchMedia('(pointer: coarse)').matches || !canvas.current) return; const at = x / canvas.current.clientWidth; if (at < 0.3) void next.turn(-1); else if (at > 0.7) void next.turn(1); },
      onMarked: () => auto.afterReading(ws),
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
  }, [client, build, ws, book.hash, file, cfi, show, hide]);
  useEffect(() => { session?.setAnnotations(notes); }, [session, notes]);
  const view = useSyncExternalStore(session?.subscribe ?? noSubscription, () => session?.view ?? null);
  const saved = view?.save === 'saved';
  useEffect(() => { if (saved) auto.afterReading(ws); }, [saved, auto, ws, view?.fraction]);
  const focus = view?.focus ?? null, find = (uuid: string): AnnotationView[] => notes.filter(note => note.uuid === uuid);
  const marked = focus?.kind === 'mark' ? find(focus.uuid)[0] ?? null : null, overlaps = focus?.kind === 'selection' ? focus.overlaps.flatMap(find) : [];
  const writable = view !== null && view.save !== 'readOnly';
  useEffect(() => setMarkError(null), [focus]);
  const gone: Promise<Outcome<never>> = useMemo(() => Promise.resolve({ ok: false, code: 'READ_ONLY' }), []);
  const editor = useMarkEditor({
    create: draft => session?.mark(draft) ?? gone,
    note: (mark, note) => session?.change(mark.uuid, { note }) ?? gone,
    remove: marks => session?.remove(marks.map(mark => mark.uuid)) ?? gone,
  }, () => { session?.unfocus(); canvas.current?.querySelector('iframe')?.focus(); });
  const restyleMark = async (type: 'highlight' | 'underline', color: string): Promise<void> => {
    const draft = session?.draft(), result = await (marked ? session?.change(marked.uuid, { type, color }) : draft ? session?.mark({ ...draft, type, color }) : undefined);
    if (!result) return;
    if (result.ok) session?.unfocus(); else setMarkError(explain(result.code));
  };
  const atRisk = view?.save === 'failed';
  useEffect(() => { if (!atRisk) return; const ask = (event: BeforeUnloadEvent): void => event.preventDefault(); window.addEventListener('beforeunload', ask); return () => window.removeEventListener('beforeunload', ask); }, [atRisk]);
  useEffect(() => {
    const key = (event: KeyboardEvent): void => {
      if (event.isComposing || event.defaultPrevented || (event.target instanceof Element && event.target.closest('dialog'))) return;
      if ((event.ctrlKey || event.metaKey) && !event.altKey && event.key.toLowerCase() === 'f') { event.preventDefault(); show('search'); return; }
      if (event.key === 'Escape' && session?.view.focus) { event.preventDefault(); session.unfocus(); return; }
      if (event.key === 'Escape' && live.current.shown.length) { event.preventDefault(); hide(); return; }
      if (event.ctrlKey || event.metaKey || event.altKey || (event.target instanceof Element && event.target.closest('input, select, textarea, dialog, .reader-panel'))) return;
      const direction = ['ArrowRight', 'ArrowDown', 'PageDown'].includes(event.key) ? 1 : ['ArrowLeft', 'ArrowUp', 'PageUp'].includes(event.key) ? -1 : 0;
      if (direction) { event.preventDefault(); void session?.turn(direction as 1 | -1); }
    };
    window.addEventListener('keydown', key);
    return () => window.removeEventListener('keydown', key);
  }, [session, show, hide]);

  const leave = async (): Promise<void> => {
    if (session && !await session.flush()) { setLeaving(true); return; }
    navigate({ page: 'library', ws });
  };
  const restyle = (next: SafeStyle): void => { setStyle(next); session?.setStyle(next); };
  const ready = view?.phase === 'ready', closeAfterJump = (): void => { if (!wide) hide(); };
  const left = shown.find(panel => sideOf(panel) === 'left');
  const toggle = (name: Panel, label: string) => <button type="button" className="tool" data-panel={name} aria-expanded={shown.includes(name)} aria-controls={`reader-panel-${sideOf(name)}`} onClick={() => { if (shown.includes(name)) hide(name); else show(name); }}><Icon name={name} /><span>{label}</span></button>;
  return (
    <div className="reader" data-theme={style.theme} data-phase={view?.phase ?? 'opening'}>
      <header className="reader-bar">
        <button type="button" className="tool" onClick={() => void leave()}><Icon name="back" /><span>书架</span></button>
        <h1>{book.title}</h1>
        <SaveStatus view={view} snapshot={isLocal ? null : snapshot} />
        <div className="tools"><button type="button" className="tool" aria-pressed={Boolean(view?.bookmark)} aria-disabled={!ready || !writable} onClick={() => { if (ready && writable) void session?.toggleBookmark(); }}><Icon name="bookmark" /><span>书签</span></button>{toggle('toc', '目录')}{toggle('search', '搜索')}{toggle('notes', '笔记')}{toggle('style', '排版')}</div>
      </header>
      <Notices view={view} session={session} book={book} isBackup={isBackup} leaving={leaving} onLeave={() => { void session?.close({ discard: true }).then(() => navigate({ page: 'library', ws })); }} />
      <div className="reader-body">
        {left && (
          <SidePanel panel={left} onClose={hide}>
            {left === 'toc' && <Toc items={view?.toc ?? []} current={view?.chapterHref ?? null} ready={ready} onOpen={item => { void session?.jumpToHref(item); closeAfterJump(); }} />}
            {left === 'search' && <Search view={view} session={session} input={searchInput} onOpen={hit => { void session?.jumpToCfi(hit); closeAfterJump(); }} />}
            {left === 'style' && <StyleForm style={style} onChange={restyle} />}
          </SidePanel>
        )}
        <div className="canvas">
          <div ref={canvas} className="canvas-frame" />
          {ready && focus && (focus.kind === 'selection' || marked) && !editor.open && <MarkMenu focus={focus} canvas={canvas} mark={marked} overlaps={overlaps} writable={writable} error={markError}
            onStyle={(type, color) => void restyleMark(type, color)} onDelete={() => editor.remove(marked ? [marked] : overlaps)}
            onNote={() => { const draft = session?.draft(); const same = draft && notes.find(note => note.cfi === draft.cfi && note.type !== 'bookmark'); editor.edit(marked ?? same ?? draft ?? null); }} />}
          {!ready && (
            <div className="cover-sheet">
              {view?.phase === 'failed' ? <Empty title="这本书打不开"><p role="alert">{explain(view.error ?? '')}</p><button type="button" className="primary" onClick={retry}>重新打开</button></Empty>
                : view?.phase === 'updating' ? <Updating /> : <p role="status">正在打开…</p>}
            </div>
          )}
        </div>
        {shown.includes('notes') && (
          <SidePanel panel="notes" onClose={hide}>
            <NoteList notes={notes} writable={writable} active={focus?.kind === 'mark' ? focus.uuid : null} onOpen={note => { void session?.jumpToCfi(note); closeAfterJump(); }} onEdit={editor.edit} onDelete={note => editor.remove([note])} />
          </SidePanel>
        )}
      </div>
      <footer className="reader-foot">
        <button type="button" className="tool" onClick={() => void session?.turn(-1)} aria-disabled={!ready}><Icon name="prev" /><span>上一页</span></button>
        <p><span className="chapter">{view?.chapterTitle}</span><span data-testid="fraction">{ready && percent(view.fraction)}</span></p>
        <button type="button" className="tool" onClick={() => void session?.turn(1)} aria-disabled={!ready}><span>下一页</span><Icon name="next" /></button>
      </footer>
      {editor.element}
    </div>
  );
}
const noSubscription = () => () => {};

function SidePanel({ panel, onClose, children }: { panel: Panel; onClose: (panel: Panel) => void; children: ReactNode }) {
  return (
    <aside id={`reader-panel-${sideOf(panel)}`} className={`reader-panel ${sideOf(panel)} panel-${panel}`} aria-label={PANELS[panel]}>
      <header><h2>{PANELS[panel]}</h2><button type="button" className="icon-button" aria-label={`收起${PANELS[panel]}`} onClick={() => onClose(panel)}><Icon name="close" /></button></header>
      {children}
    </aside>
  );
}

/** The old reader stays in use while any other tab shows it, so waiting alone may not help. */
function Updating() {
  const [slow, setSlow] = useState(false);
  useEffect(() => { const timer = setTimeout(() => setSlow(true), 6000); return () => clearTimeout(timer); }, []);
  return <div role="status"><p>正在更新阅读器，请稍候…</p>{slow && <p className="hint">如果其他标签页也开着 Zen Read，请关掉它们，更新才能完成。</p>}</div>;
}

function SaveStatus({ view, snapshot }: { view: SessionView | null; snapshot: Snapshot | null }) {
  const save = view?.save ?? 'idle';
  const local = { idle: '', unsaved: '未保存', saving: '保存中', saved: '已保存在本机', failed: '没有保存', readOnly: '只读' }[save];
  const cloud = snapshot && save !== 'failed' && save !== 'readOnly' ? snapshot.sync.phase === 'failed' ? '同步失败' : snapshot.pending ? '待同步' : save === 'saved' || save === 'idle' ? snapshot.cloudConfirmedAt ? '云端已确认' : '' : '' : '';
  // Announced only when something needs attention, not on every page turn.
  return <p className={`save ${save}`} data-save={save} title={snapshot ? syncText(snapshot).text : undefined} role={save === 'failed' ? 'alert' : undefined}>{[local, cloud].filter(Boolean).join(' · ')}</p>;
}

function Notices({ view, session, book, isBackup, leaving, onLeave }: { view: SessionView | null; session: ReadingSession | null; book: BookView; isBackup: boolean; leaving: boolean; onLeave: () => void }) {
  const [busy, setBusy] = useState(false), [taken, setTaken] = useState(false), [copied, setCopied] = useState(false);
  if (!view || !session) return null;
  const position = (): string => { const at = session.unsavedPosition; return `《${book.title}》\n读到 ${percent(at?.fraction ?? view.fraction)}${view.chapterTitle ? `（${view.chapterTitle}）` : ''}\n位置：${at?.cfi ?? ''}\n`; };
  const savePosition = (): void => download('阅读位置.txt', new Blob([position()], { type: 'text/plain;charset=utf-8' }));
  return (
    <div className="reader-notices">
      {view.save === 'failed' && (
        <div className="notice error" role="alert">
          <p>阅读位置没有保存：{explain(view.saveError ?? '')}。</p>
          <div className="actions">
            <button type="button" className="primary" onClick={() => void session.flush()}>重新保存</button>
            <button type="button" onClick={() => void navigator.clipboard.writeText(position()).then(() => setCopied(true), savePosition)}>{copied ? '已复制' : '复制位置'}</button>
            <button type="button" onClick={savePosition}>下载位置</button>
            {leaving && <button type="button" className="danger" onClick={onLeave}>不保存，回到书架</button>}
          </div>
        </div>
      )}
      {view.bookmarkError && <div className="notice error" role="alert"><p>书签没有保存：{explain(view.bookmarkError)}。</p><button type="button" onClick={() => session.dismissBookmarkError()}>知道了</button></div>}
      {isBackup && view.phase === 'ready' && <div className="notice" role="status"><p>这是备份的预览，位置和标注不会保存。</p></div>}
      {view.save === 'readOnly' && !isBackup && view.phase === 'ready' && (
        <div className="notice warning" role="status">
          <p>{taken ? '还在被另一个标签页使用。' : '这里只能阅读，位置和标注不会保存：这本书已在另一个标签页打开，或浏览器不支持安全保存。'}</p>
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
  useEffect(() => keepInView(box.current, box.current?.querySelector<HTMLElement>('[aria-current]')), [current, items]);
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

function NoteList({ notes, writable, active, onOpen, onEdit, onDelete }: { notes: AnnotationView[]; writable: boolean; active: string | null; onOpen: (cfi: string) => void; onEdit: (note: AnnotationView) => void; onDelete: (note: AnnotationView) => void }) {
  const box = useRef<HTMLDivElement>(null), { count, end, reach } = useSteps(notes.length);
  const at = active === null ? -1 : notes.findIndex(note => note.uuid === active), drawn = at < count;
  // A mark clicked in the text is shown in the list next to it.
  useEffect(() => { if (at < 0) return; if (drawn) keepInView(box.current, box.current?.querySelector<HTMLElement>('[aria-current]')?.closest('li')); else reach(at); }, [at, drawn, reach]);
  if (!notes.length) return <div className="panel-scroll"><p className="hint">{writable ? '还没有笔记。选中正文里的文字，就能划线或写笔记；点「书签」可以记下这一页。' : '这本书还没有笔记。'}</p></div>;
  return <div ref={box} className="panel-scroll"><ul className="notes">{notes.slice(0, count).map(note => <li key={note.uuid} className="note-row"><button type="button" className="note" data-uuid={note.uuid} aria-current={active === note.uuid || undefined} onClick={() => onOpen(note.cfi)}><NoteBody note={note} /></button>{writable && <NoteActions note={note} onEdit={onEdit} onDelete={onDelete} />}</li>)}</ul>{end}</div>;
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
