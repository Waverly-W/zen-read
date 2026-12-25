import { useEffect, useMemo, useRef, useState } from 'react';
import { encode } from 'uqr';
import type { AccountInput } from '../../src/domain/contracts';
import { pair } from '../../src/pairing/session';
import { useServices, useTitle } from './context';
import { href } from './routes';
import { explain } from './text';

/** A code lives two minutes. It is replaced while the page is open, but not on a forgotten tab. */
const RENEWALS = 5;
type State = { phase: 'loading' } | { phase: 'ready'; code: string } | { phase: 'received' } | { phase: 'stopped'; error: string };

/** Shows a QR code and hands over the account that the phone sends for it. */
export function PairPanel({ onAccount }: { onAccount: (account: AccountInput) => void }) {
  const { build } = useServices();
  const [state, setState] = useState<State>({ phase: 'loading' }), [round, setRound] = useState(0);
  const deliver = useRef(onAccount);
  deliver.current = onAccount;
  useEffect(() => {
    const abort = new AbortController(), { signal } = abort;
    void (async () => {
      setState({ phase: 'loading' });
      for (let count = 0; ; count++) {
        try {
          const account = await pair({ appOrigin: build.appOrigin, signal, onCode: code => setState({ phase: 'ready', code }) });
          if (signal.aborted) return;
          setState({ phase: 'received' });
          deliver.current(account);
          return;
        } catch (error) {
          if (signal.aborted) return;
          const code = error instanceof Error ? error.message : '';
          if (code === 'PAIR_EXPIRED' && count < RENEWALS) continue;
          setState({ phase: 'stopped', error: code });
          return;
        }
      }
    })();
    return () => abort.abort(new DOMException('Closed', 'AbortError'));
  }, [build, round]);
  const again = <button type="button" onClick={() => setRound(round + 1)}>{state.phase === 'received' ? '重新扫码' : '换一个二维码'}</button>;
  return (
    <section className="pair panel" aria-labelledby="pair-title" data-pair={state.phase}>
      <div className="pair-code">
        {state.phase === 'ready' ? <QrCode text={state.code} /> : state.phase === 'loading' ? <p className="hint" role="status">正在准备二维码…</p> : again}
      </div>
      <div>
        <h2 id="pair-title">用手机扫码连接</h2>
        {state.phase === 'received' ? <p role="status">已收到手机发来的账号，连接结果见下方。</p> : (
          <ol>
            <li>打开手机上的 Zen Read 应用，进入「设置 → 同步」。</li>
            <li>点「扫码连接网页版」。没有这一项时，请先更新应用。</li>
            <li>扫这个二维码，核对账号后确认发送。</li>
          </ol>
        )}
        {state.phase === 'stopped' && <p className="error" role="alert">{explain(state.error)}</p>}
        <p className="hint">账号和密码在手机上加密，只有这个页面能解开。请只扫你自己正在用的电脑上的二维码。</p>
      </div>
    </section>
  );
}

function QrCode({ text }: { text: string }) {
  const { size, path } = useMemo(() => {
    const { size, data } = encode(text, { ecc: 'M', border: 4 });
    return { size, path: data.flatMap((row, y) => row.map((dark, x) => dark ? `M${x} ${y}h1v1h-1z` : '')).join('') };
  }, [text]);
  // Dark on white in every theme: phones read inverted codes poorly.
  return <svg className="qr" viewBox={`0 0 ${size} ${size}`} role="img" aria-label="用 Zen Read 手机应用扫描的二维码" shapeRendering="crispEdges" data-code={text}><rect width={size} height={size} fill="#fff" /><path d={path} fill="#000" /></svg>;
}

/** Where a camera app ends up that opened the QR code as a link. */
export function PairElsewhere() {
  useTitle('扫码连接');
  return (
    <div className="narrow">
      <h1>请用 Zen Read 应用扫码</h1>
      <p>这个二维码要在应用里扫：打开手机上的 Zen Read，进入「设置 → 同步」，点「扫码连接网页版」。相机和微信扫码不能完成连接。</p>
      <p><a className="button" href={href({ page: 'connect' })}>在这个浏览器里连接 WebDAV</a></p>
    </div>
  );
}
