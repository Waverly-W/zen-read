import { memo, useEffect, useMemo, useRef, useState } from 'react';
import type { BookView, Snapshot, WorkspaceType } from '../../src/domain/contracts';
import { readEpubMetadata } from '../../src/domain/epub-metadata';
import { sha256 } from '../../src/security/digest';
import { LIMITS } from '../../src/security/limits';
import { storageCode } from '../../src/storage/schema';
import { BackupBar } from './backup';
import { Unlock } from './connect';
import { useServices, useSnapshot, useTitle } from './context';
import { href } from './routes';
import { availability, explain, percent, syncText } from './text';
import { Dialog, Empty, Icon, Skeleton, useSteps } from './ui';

export function Library({ ws }: { ws: string }) {
  const snapshot = useSnapshot(ws);
  if (snapshot.state === 'loading') return <Skeleton />;
  if (snapshot.state === 'error') return <Empty title="书架读不出来"><p role="alert">{explain(snapshot.code)}</p><button type="button" className="primary" onClick={() => location.reload()}>重新载入页面</button></Empty>;
  return <Shelf snapshot={snapshot.value} />;
}

function Shelf({ snapshot }: { snapshot: Snapshot }) {
  const { workspace, books } = snapshot, { type } = workspace;
  const { client, auto, workspaces } = useServices();
  const label = workspaces.find(item => item.id === workspace.id)?.label ?? workspace.label;
  useTitle(label);
  const [query, setQuery] = useState('');
  const [chosen, setChosen] = useState<string | null>(null);
  const importer = useImporter(workspace.id);
  const needle = query.trim().toLocaleLowerCase();
  const found = useMemo(() => needle ? books.filter(book => `${book.title}\n${book.author}\n${book.group ?? ''}`.toLocaleLowerCase().includes(needle)) : books, [books, needle]);
  const { count, end } = useSteps(found.length, `library/${workspace.id}`);
  const status = syncText(snapshot), book = books.find(item => item.hash === chosen);
  const connected = snapshot.sync.phase !== 'disconnected';
  return (
    <>
      <header className="page-head">
        <div><h1>{label}</h1>{type === 'account' && <p className="hint">账号：{workspace.username}</p>}{type === 'account' && <p className={`status ${status.tone}`} role="status" data-sync={snapshot.sync.phase}>{status.text}</p>}</div>
        <div className="actions">
          {books.length > 0 && <input type="search" value={query} onChange={event => setQuery(event.target.value)} placeholder="书名或作者" aria-label="搜索书架" />}
          {type === 'local' && <button type="button" className="primary" onClick={importer.choose}><Icon name="add" />导入 EPUB</button>}
          {type === 'account' && connected && <button type="button" onClick={() => auto.now(workspace.id)} aria-disabled={status.tone === 'busy'}><Icon name="sync" />立即同步</button>}
        </div>
      </header>
      {importer.element}
      {type === 'backup' && <BackupBar workspace={workspace} />}
      {type === 'account' && !connected && <Unlock workspace={workspace} />}
      {books.length === 0 ? <NoBooks snapshot={snapshot} choose={importer.choose} />
        : found.length === 0 ? <Empty title={`没有找到「${query.trim()}」`}><button type="button" onClick={() => setQuery('')}>清除搜索</button></Empty>
          : <><ul className="grid">{found.slice(0, count).map(item => <Card key={item.hash} ws={workspace.id} book={item} onMore={setChosen} />)}</ul>{end}</>}
      {book && <BookDialog ws={workspace.id} type={type} connected={connected} book={book} onClose={() => setChosen(null)} client={client} />}
    </>
  );
}

function NoBooks({ snapshot, choose }: { snapshot: Snapshot; choose: () => void }) {
  if (snapshot.workspace.type === 'local') return (
    <Empty title="从一本 EPUB 开始">
      <p>导入的书只留在这个浏览器里，不会上传。想读手机上的书，可以连接你的 WebDAV。</p>
      <div className="actions"><button type="button" className="primary" onClick={choose}><Icon name="add" />选择 EPUB 文件</button><a className="button" href={href({ page: 'connect' })}>连接 WebDAV</a></div>
    </Empty>
  );
  if (snapshot.workspace.type === 'backup') return <Empty title="备份里没有书" />;
  if (snapshot.policyReady) return <Empty title="云端还没有书"><p>在 Android 应用里添加书并同步后，会出现在这里。设为私密的书不会显示。</p></Empty>;
  if (snapshot.sync.phase === 'failed') return <Empty title="还没有取到书架"><p>解决上面的问题后再同步一次。</p></Empty>;
  if (snapshot.sync.phase === 'disconnected') return <Empty title="还没有取到书架"><p>连接后会显示云端的书。</p></Empty>;
  return <Skeleton />;
}

function Cover({ ws, book }: { ws: string; book: BookView }) {
  const { client } = useServices();
  const [url, setURL] = useState<string | null>(null);
  useEffect(() => {
    if (!book.hasCover) { setURL(null); return; }
    let created: string | null = null, active = true;
    void client.storage.blob(ws, book.hash, 'cover').then(blob => { if (active && blob) { created = URL.createObjectURL(blob); setURL(created); } }, () => {});
    return () => { active = false; if (created) URL.revokeObjectURL(created); };
  }, [client, ws, book.hash, book.hasCover]);
  return url ? <img className="cover" src={url} alt="" decoding="async" /> : <div className={`cover plain tint-${parseInt(book.hash[0]!, 16) % 4}`} aria-hidden="true">{[...book.title.replace(/^[\s《「『“(（]+/, '')][0] ?? ''}</div>;
}
/** Every read of the library makes new objects, so cards compare what is in them. */
const sameCard = (a: { ws: string; book: BookView }, b: { ws: string; book: BookView }): boolean => a.ws === b.ws && (Object.keys(b.book) as (keyof BookView)[]).every(key => a.book[key] === b.book[key]);
const Card = memo(function Card({ ws, book, onMore }: { ws: string; book: BookView; onMore: (hash: string) => void }) {
  const progress = book.location ? book.progress >= 0.995 ? '已读完' : book.progress > 0 ? `读到 ${percent(book.progress)}` : '已开始' : '未读';
  const usable = book.availability !== 'unsupported' && book.availability !== 'absent';
  const body = <><Cover ws={ws} book={book} /><span className="title">{book.title}</span><span className="author">{book.author}</span></>;
  return (
    <li className="card" data-availability={book.availability} data-hash={book.hash}>
      {usable ? <a className="open" href={href({ page: 'read', ws, book: book.hash, annotation: null })}>{body}</a> : <div className="open disabled">{body}</div>}
      <div className="meta">
        <span>{usable && <>{progress}</>}{book.availability !== 'ready' && <span className={`tag ${book.availability}`}>{availability(book)}</span>}</span>
        <button type="button" className="icon-button" aria-label={`《${book.title}》的更多操作`} onClick={() => onMore(book.hash)}><Icon name="more" /></button>
      </div>
      {book.location !== null && <progress max={1} value={book.progress} aria-hidden="true" />}
    </li>
  );
}, sameCard);

function BookDialog({ ws, type, connected, book, onClose, client }: { ws: string; type: WorkspaceType; connected: boolean; book: BookView; onClose: () => void; client: ReturnType<typeof useServices>['client'] }) {
  const [confirming, setConfirming] = useState(false), [error, setError] = useState<string | null>(null);
  const attempt = async (work: () => Promise<unknown>, done?: () => void): Promise<void> => { try { await work(); done?.(); } catch (reason) { setError(explain(storageCode(reason))); } };
  const canFetch = type === 'account' && ['remote', 'missing', 'failed'].includes(book.availability);
  return (
    <Dialog title={book.title} onClose={onClose}>
      <dl className="facts">
        {book.author && <div><dt>作者</dt><dd>{book.author}</dd></div>}
        {book.group && <div><dt>分组</dt><dd>{book.group}</dd></div>}
        <div><dt>文件</dt><dd role="status">{type === 'local' || (type === 'backup' && book.availability === 'ready') ? '保存在这个浏览器里' : availability(book)}{book.downloadError ? `：${explain(book.downloadError)}` : book.availability === 'missing' ? `。${explain('NOT_UPLOADED')}` : ''}</dd></div>
      </dl>
      {error && <p className="notice error" role="alert">{error}</p>}
      {confirming ? (
        <div className="notice warning">
          <p>《{book.title}》和它的阅读位置、标注、笔记会从这个浏览器删除，不能撤销。你电脑上的原文件不受影响。</p>
          <div className="actions"><button type="button" className="danger" onClick={() => void attempt(() => client.storage.removeLocal(ws, book.hash), () => { client.changed(ws); onClose(); })}>删除这本书</button><button type="button" onClick={() => setConfirming(false)}>保留</button></div>
        </div>
      ) : (
        <div className="actions">
          {canFetch && (connected ? <button type="button" className="primary" onClick={() => void client.download(ws, book.hash)}>下载到这个浏览器</button> : <p className="hint">连接后才能下载。</p>)}
          {book.availability === 'downloading' && <button type="button" onClick={() => client.cancelDownload(ws, book.hash)}>取消下载</button>}
          {type === 'account' && book.availability === 'ready' && <button type="button" onClick={() => void attempt(() => client.storage.removeBlob(ws, book.hash), () => client.changed(ws))}>删除已下载的文件</button>}
          {type === 'local' && <button type="button" onClick={() => setConfirming(true)}>从书库删除…</button>}
        </div>
      )}
    </Dialog>
  );
}

type ImportResult = { name: string; text: string; failed: boolean };
function useImporter(ws: string) {
  const { client } = useServices();
  const input = useRef<HTMLInputElement>(null);
  const [running, setRunning] = useState<string | null>(null), [results, setResults] = useState<ImportResult[]>([]);
  const add = async (files: File[]): Promise<void> => {
    const done: ImportResult[] = [];
    setResults([]);
    for (const [index, file] of files.entries()) {
      setRunning(files.length > 1 ? `正在导入 ${index + 1}/${files.length}：${file.name}` : `正在导入：${file.name}`);
      try {
        if (file.size > LIMITS.fileBytes) throw new Error('FILE_TOO_LARGE');
        const metadata = await readEpubMetadata(file), bytes = await file.arrayBuffer();
        const title = metadata.title || file.name.replace(/\.epub$/i, '');
        const added = await client.storage.importLocal(ws, { hash: await sha256(bytes), file: new Blob([bytes], { type: 'application/epub+zip' }), title, author: metadata.author, cover: metadata.cover });
        done.push({ name: file.name, text: added ? `已导入《${title}》` : `《${title}》已在书库里`, failed: false });
        client.changed(ws);
      } catch (error) { done.push({ name: file.name, text: `${file.name}：${explain(storageCode(error))}`, failed: true }); }
    }
    setRunning(null); setResults(done);
  };
  const element = (
    <>
      <input ref={input} type="file" accept=".epub,application/epub+zip" multiple hidden data-testid="import" onChange={event => { const files = [...event.target.files ?? []]; event.target.value = ''; if (files.length) void add(files); }} />
      <div role="status" className="import-status">{running && <p className="notice">{running}</p>}{results.filter(result => !result.failed).map(result => <p key={result.name} className="notice ok">{result.text}</p>)}</div>
      {results.filter(result => result.failed).map(result => <p key={result.name} className="notice error" role="alert">{result.text}</p>)}
    </>
  );
  return { element, choose: () => { if (!running) input.current?.click(); } };
}
