import { useId, useRef, useState } from 'react';
import type { WorkspaceView } from '../../src/domain/contracts';
import { createBackup, readBackup } from '../../src/domain/backup';
import { checkImage } from '../../src/domain/epub-metadata';
import { storageCode } from '../../src/storage/schema';
import { useServices } from './context';
import { href } from './routes';
import { dateTime, explain } from './text';
import { Dialog, download } from './ui';

/** Writes a backup file and hands it to the browser's downloads. */
export function useBackup() {
  const { client, build } = useServices();
  const [state, setState] = useState<{ busy: boolean; error: string | null; done: string | null }>({ busy: false, error: null, done: null });
  const run = async (ws: string, includeBooks: boolean): Promise<void> => {
    if (state.busy) return;
    setState({ busy: true, error: null, done: null });
    try {
      const now = Date.now(), file = await createBackup(await client.storage.contents(ws), { includeBooks, build: build.buildId, now });
      const at = new Date(now), name = `Zen Read 备份 ${[at.getFullYear(), at.getMonth() + 1, at.getDate()].map(part => String(part).padStart(2, '0')).join('-')}.zip`;
      download(name, file);
      setState({ busy: false, error: null, done: `备份已做好：${name}。请到浏览器的下载里确认文件已经保存。` });
    } catch (error) { setState({ busy: false, error: `没有做好备份：${explain(storageCode(error))}。`, done: null }); }
  };
  const element = <div role="status">{state.done && <p className="notice ok">{state.done}</p>}{state.error && <p className="notice error">{state.error}</p>}</div>;
  return { busy: state.busy, run, element };
}

export function Backups() {
  const { client, workspaces, reloadWorkspaces, local } = useServices();
  const sources = workspaces.filter(item => item.type !== 'backup');
  const [chosen, setChosen] = useState(local), [books, setBooks] = useState<boolean | null>(null);
  const [restoring, setRestoring] = useState(false), [error, setError] = useState<string | null>(null);
  const input = useRef<HTMLInputElement>(null), id = useId(), backup = useBackup();
  const source = sources.find(item => item.id === chosen) ?? sources[0]!;
  // Local books exist nowhere else; books of an account can be downloaded again.
  const includeBooks = books ?? source.type === 'local';
  const restore = async (file: File): Promise<void> => {
    setRestoring(true); setError(null);
    try {
      const opened = await readBackup(file, checkImage), ws = await client.storage.addBackup(opened.origin, opened.contents, opened.files);
      client.changed(ws); await reloadWorkspaces();
      location.hash = href({ page: 'library', ws }).slice(1);
    } catch (reason) { setError(`${file.name}：${explain(storageCode(reason))}。`); }
    setRestoring(false);
  };
  return (
    <section className="panel" aria-labelledby={`${id}-title`}><h2 id={`${id}-title`}>备份与恢复</h2>
      <p>备份包含书架、阅读位置、标注和笔记。私密的书和密码不会放进去。备份文件没有加密，请自己保管好。</p>
      {sources.length > 1 && <div className="field"><label htmlFor={id}>要备份的书库</label><select id={id} value={source.id} onChange={event => { setChosen(event.target.value); setBooks(null); }}>{sources.map(item => <option key={item.id} value={item.id}>{item.label}</option>)}</select></div>}
      <label className="check"><input type="checkbox" checked={includeBooks} onChange={event => setBooks(event.target.checked)} />包含已保存在这个浏览器里的书</label>
      {!includeBooks && source.type === 'local' && <p className="hint">本机的书只存在这个浏览器里。不包含书的备份，恢复后读不了正文。</p>}
      <div className="actions">
        <button type="button" aria-disabled={backup.busy} onClick={() => void backup.run(source.id, includeBooks)}>{backup.busy ? '正在制作备份…' : '下载备份'}</button>
        <button type="button" aria-disabled={restoring} onClick={() => { if (!restoring) input.current?.click(); }}>{restoring ? '正在检查备份…' : '打开备份文件…'}</button>
        <input ref={input} type="file" accept=".zip,application/zip" hidden data-testid="restore" onChange={event => { const file = event.target.files?.[0]; event.target.value = ''; if (file) void restore(file); }} />
      </div>
      <p className="hint">打开的备份会成为一个单独的只读书库。看过以后，再决定要不要合并。</p>
      {backup.element}
      {error && <p className="notice error" role="alert">{error}</p>}
    </section>
  );
}

/** What to do with an opened backup. */
export function BackupBar({ workspace }: { workspace: WorkspaceView }) {
  const { client, auto, workspaces, reloadWorkspaces, local } = useServices();
  const [asking, setAsking] = useState<'merge' | 'remove' | null>(null), [busy, setBusy] = useState(false), [error, setError] = useState<string | null>(null), [result, setResult] = useState<string | null>(null);
  const origin = workspace.backup!, isLocal = origin.sourceType === 'local';
  const target = workspaces.find(item => item.id === (isLocal ? local : origin.source));
  const attempt = async (work: () => Promise<void>): Promise<void> => {
    if (busy) return;
    setBusy(true); setError(null);
    try { await work(); setAsking(null); } catch (reason) { setError(explain(storageCode(reason))); }
    setBusy(false);
  };
  const merge = (to: string): Promise<void> => attempt(async () => {
    const { changed, withoutFile } = await client.storage.mergeBackup(workspace.id, to);
    client.changed(to); if (!isLocal) auto.now(to);
    setResult(`${changed ? `已合并 ${changed} 处` : '没有需要合并的内容，那边已经是最新的'}。${withoutFile ? `有 ${withoutFile} 本书没有文件，没有合并。先导入这些书，再合并一次。` : ''}`);
  });
  const remove = (): Promise<void> => attempt(async () => { await client.storage.clearWorkspace(workspace.id); location.hash = href({ page: 'library', ws: target?.id ?? local }).slice(1); await reloadWorkspaces(); });
  return (
    <div className="notice backup-bar">
      <p>这是「{origin.label}」在 {dateTime(origin.createdAt)} 的备份，只能查看，不会同步。{!target && '要合并，先连接原来的 WebDAV 账号。'}</p>
      <div className="actions">
        {target && <button type="button" className="primary" onClick={() => { setError(null); setAsking('merge'); }}>合并到「{target.label}」…</button>}
        <button type="button" onClick={() => { setError(null); setAsking('remove'); }}>移除备份…</button>
      </div>
      <div role="status">{result && <p>{result}</p>}</div>
      {asking && (
        <Dialog title={asking === 'merge' ? `合并到「${target!.label}」` : '移除备份'} onClose={() => setAsking(null)}>
          {asking === 'remove' ? <p>只从这个浏览器移除。你保存的备份文件不受影响，之后可以再打开。</p>
            : isLocal ? <p>备份里的书、位置和笔记会加进本机书库。同一处两边都有时，保留较新的。在备份之后删除的书和笔记会重新出现。</p>
              : <p>只合并制作备份时还没有同步的修改，其余内容云端已经有了。同一处两边都有时，保留较新的；删除过的标注不会恢复。合并后会上传到云端。</p>}
          {error && <p className="notice error" role="alert">{error}。</p>}
          <div className="actions"><button type="button" className={asking === 'merge' ? 'primary' : 'danger'} aria-disabled={busy} onClick={() => void (asking === 'merge' ? merge(target!.id) : remove())}>{busy ? '请稍候…' : asking === 'merge' ? '合并' : '移除备份'}</button><button type="button" onClick={() => setAsking(null)}>取消</button></div>
        </Dialog>
      )}
    </div>
  );
}
