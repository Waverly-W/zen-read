import { useEffect, useState } from 'react';
import type { WorkspaceView } from '../../src/domain/contracts';
import { Backups, useBackup } from './backup';
import { useServices, useSnapshot, useTitle } from './context';
import { href } from './routes';
import { explain, offlineText, size, syncText } from './text';
import { Dialog } from './ui';

export function Settings() {
  useTitle('设置');
  const { workspaces, offline, build } = useServices();
  const accounts = workspaces.filter(item => item.type === 'account');
  return (
    <div className="narrow">
      <h1>设置</h1>
      <section className="panel"><h2>WebDAV 账号</h2>
        {accounts.length === 0 && <p>还没有连接。</p>}
        {accounts.map(item => <Account key={item.id} workspace={item} />)}
        <a className="button" href={href({ page: 'connect' })}>{accounts.length ? '连接另一个账号' : '连接 WebDAV'}</a>
      </section>
      <Backups />
      <Storage />
      <section className="panel"><h2>离线阅读</h2><p role="status" data-testid="offline" data-value={`${offline.app.state}/${offline.reader.state}`}>{offlineText(offline.app, offline.reader)}</p><p className="hint">只有已下载或导入的书能在断网时读。</p></section>
      <section className="panel"><h2>关于</h2>
        <p>版本 <code>{build.buildId}</code></p>
        <p><a href="https://github.com/Waverly-W/zen-read/tree/web" rel="noopener noreferrer">源码</a>（GPL-3.0-or-later）· <a href="https://zenread.magcraft.cn/">Zen Read 首页</a></p>
      </section>
    </div>
  );
}

function Account({ workspace }: { workspace: WorkspaceView }) {
  const { client, reloadWorkspaces } = useServices();
  const snapshot = useSnapshot(workspace.id);
  const [asking, setAsking] = useState(false), [busy, setBusy] = useState(false), [error, setError] = useState<string | null>(null);
  const backup = useBackup();
  const view = snapshot.state === 'ready' ? snapshot.value : null, connected = view !== null && view.sync.phase !== 'disconnected';
  const remove = async (): Promise<void> => {
    setBusy(true);
    const result = await client.removeAccount(workspace.id);
    setBusy(false);
    if (!result.ok) { setError(explain(result.code)); return; }
    setAsking(false); await reloadWorkspaces();
  };
  return (
    <div className="account">
      <p><strong>{workspace.label}</strong><br /><span className="hint">{workspace.username}{view && ` · ${syncText(view).text}`}</span></p>
      <div className="actions">
        {connected && <button type="button" onClick={() => client.disconnect(workspace.id)}>断开连接</button>}
        <button type="button" onClick={() => { setError(null); setAsking(true); }}>从浏览器移除…</button>
      </div>
      {asking && (
        <Dialog title={`移除 ${workspace.label}`} onClose={() => setAsking(false)}>
          <p>这个浏览器里的书架、已下载的书和笔记会删除。云端和其他设备不受影响，之后可以重新连接。</p>
          {view !== null && view.pending > 0 && <div className="notice warning"><p>有 {view.pending} 处修改还没有同步，移除后会丢失。{connected ? '可以先回书架点「立即同步」，或下载一份备份。' : '可以先回书架连接并同步，或下载一份备份。'}</p><div className="actions"><button type="button" aria-disabled={backup.busy} onClick={() => void backup.run(workspace.id, false)}>{backup.busy ? '正在制作备份…' : '下载备份'}</button></div></div>}
          {backup.element}
          {error && <p className="notice error" role="alert">{error}</p>}
          <div className="actions"><button type="button" className="danger" aria-disabled={busy} onClick={() => { if (!busy) void remove(); }}>{busy ? '正在移除…' : '移除账号'}</button><button type="button" onClick={() => setAsking(false)}>保留</button></div>
        </Dialog>
      )}
    </div>
  );
}

function Storage() {
  const [usage, setUsage] = useState<{ usage?: number; quota?: number } | null>(null);
  const [state, setState] = useState<'unknown' | 'granted' | 'denied' | 'unsupported'>('unknown');
  useEffect(() => {
    void navigator.storage?.estimate?.().then(setUsage, () => {});
    if (typeof navigator.storage?.persisted !== 'function') setState('unsupported');
    else void navigator.storage.persisted().then(kept => { if (kept) setState('granted'); }, () => {});
  }, []);
  const text = { unknown: '空间紧张时，浏览器可能清掉这里的书、进度和笔记。', granted: '浏览器已同意不自动清理。这不是备份，手动清除网站数据仍会删掉。', denied: '浏览器没有同意。空间紧张时仍可能清掉这里的书、进度和笔记。', unsupported: '这个浏览器不支持申请长期保存。' }[state];
  return (
    <section className="panel"><h2>本机存储</h2>
      {usage?.usage !== undefined && <p>已用约 {size(usage.usage)}{usage.quota ? `，浏览器最多给 ${size(usage.quota)}` : ''}</p>}
      <p role="status">{text}</p>
      {(state === 'unknown' || state === 'denied') && <button type="button" onClick={() => void navigator.storage.persist().then(kept => setState(kept ? 'granted' : 'denied'), () => setState('denied'))}>申请长期保存</button>}
    </section>
  );
}
