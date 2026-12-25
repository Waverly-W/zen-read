import { useEffect, useRef, useState, type FormEvent } from 'react';
import type { AccountInput, WorkspaceView } from '../../src/domain/contracts';
import { useServices, useTitle } from './context';
import { PairPanel } from './pair';
import { href, navigate } from './routes';
import { explain } from './text';

const FIELD: Record<string, string> = { INVALID_BASE_URL: 'url', INVALID_BASE_PATH: 'url', INVALID_FOLDER: 'folder', INVALID_ACCOUNT: 'user', PASSWORD_REQUIRED: 'password', UNAUTHORIZED: 'password' };
export function Connect() {
  useTitle('连接 WebDAV');
  const { client, auto, reloadWorkspaces, build } = useServices();
  const [values, setValues] = useState({ baseURL: '', folder: '', username: '', password: '' });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null), [detail, setDetail] = useState<string | undefined>();
  const abort = useRef<AbortController | null>(null), form = useRef<HTMLFormElement>(null);
  useEffect(() => () => abort.current?.abort(), []);
  const field = error ? FIELD[error] : undefined;
  useEffect(() => { if (field) form.current?.querySelector<HTMLInputElement>(`#dav-${field}`)?.focus(); }, [error, field]);
  const connect = async (account: AccountInput): Promise<void> => {
    if (busy) return;
    const request = abort.current = new AbortController();
    setBusy(true); setError(null);
    const result = await client.connect({ ...account, baseURL: account.baseURL.trim() }, request.signal);
    if (request.signal.aborted) return;
    setBusy(false);
    if (!result.ok) { setError(result.code); setDetail(result.detail); return; }
    await reloadWorkspaces();
    auto.now(result.value.id);
    navigate({ page: 'library', ws: result.value.id });
  };
  const input = (id: string, key: keyof typeof values, label: string, hint: string, extra: object) => (
    <div className="field">
      <label htmlFor={`dav-${id}`}>{label}</label>
      <input id={`dav-${id}`} value={values[key]} onChange={event => setValues({ ...values, [key]: event.target.value })} aria-invalid={field === id || undefined} aria-describedby={`dav-${id}-hint`} spellCheck={false} autoCapitalize="none" {...extra} />
      {(hint || field === id) && <p id={`dav-${id}-hint`} className={field === id ? 'error' : 'hint'}>{field === id ? explain(error!) : hint}</p>}
    </div>
  );
  return (
    <div className="narrow">
      <h1>连接 WebDAV</h1>
      <p>用 Android 应用「同步」里的同一个账号，就能在这里看到同一个书架。连接后，你在网页里读到的位置，以及新建、修改和删除的划线、笔记和书签，都会写回这个文件夹，手机同步后也会跟着变。书的文件只下载，不改动。</p>
      {/* A scanned account goes through the form, so it is checked, shown and corrected like a typed one. */}
      <PairPanel onAccount={account => { if (busy) return; setValues(account); void connect(account); }} />
      <h2>或者手动填写</h2>
      <form ref={form} onSubmit={event => { event.preventDefault(); void connect(values); }} noValidate>
        {input('url', 'baseURL', '服务器网址', '例如 https://nas.example.com/dav/', { type: 'url', inputMode: 'url', autoComplete: 'url' })}
        {input('folder', 'folder', '文件夹（可不填）', '应用里填了才需要填', {})}
        {input('user', 'username', '用户名', '', { autoComplete: 'username' })}
        {input('password', 'password', '密码', '只留在这个标签页里，刷新后要重新输入或扫码', { type: 'password', autoComplete: 'current-password' })}
        {error && !field && <p className="notice error" role="alert">{explain(error, detail)}</p>}
        <button type="submit" className="primary" aria-disabled={busy}>{busy ? '正在连接…' : '连接并同步'}</button>
      </form>
      <details className="help" open={error === 'UNREACHABLE' || undefined}>
        <summary>服务器要怎么设置</summary>
        <p>网页只能访问明确允许它的服务器。请在 WebDAV 服务或它前面的反向代理上加这些响应头，并让 <code>OPTIONS</code> 请求不需要密码就返回 204：</p>
        <pre>{`Access-Control-Allow-Origin: ${build.appOrigin}
Access-Control-Allow-Methods: GET, PUT, MOVE, PROPFIND, OPTIONS
Access-Control-Allow-Headers: Authorization, Content-Type, Depth, Destination, Overwrite
Access-Control-Expose-Headers: Link, Retry-After, WWW-Authenticate`}</pre>
        <p>公共网盘大多不能自己加这些设置。加不了的话，请继续用 Android 应用同步。</p>
      </details>
    </div>
  );
}

/** Asks for the password again after a reload; the address is remembered, the password never is. */
export function Unlock({ workspace }: { workspace: WorkspaceView }) {
  const { client, auto } = useServices();
  const [password, setPassword] = useState(''), [busy, setBusy] = useState(false), [error, setError] = useState<string | null>(null);
  const submit = async (event: FormEvent): Promise<void> => {
    event.preventDefault();
    if (busy) return;
    setBusy(true); setError(null);
    const result = await client.connect({ baseURL: workspace.baseURL, folder: workspace.folder, username: workspace.username, password });
    setBusy(false);
    if (result.ok) auto.now(result.value.id); else setError(explain(result.code, result.detail));
  };
  return (
    <form className="unlock" onSubmit={event => void submit(event)} noValidate>
      <input type="text" name="username" autoComplete="username" value={workspace.username} readOnly hidden />
      <label htmlFor="unlock-password">{workspace.username} 的密码</label>
      <input id="unlock-password" type="password" autoComplete="current-password" value={password} onChange={event => setPassword(event.target.value)} aria-invalid={error ? true : undefined} aria-describedby="unlock-hint" />
      <button type="submit" className="primary" aria-disabled={busy}>{busy ? '正在连接…' : '连接'}</button>
      <p id="unlock-hint" className={error ? 'error' : 'hint'} role={error ? 'alert' : undefined}>{error ?? <>连接后可以同步和下载；不连接也能读已下载的书。也可以<a href={href({ page: 'connect' })}>用手机扫码</a>。</>}</p>
    </form>
  );
}
