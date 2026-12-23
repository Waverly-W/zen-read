// Starts the reader page in an iframe. The two origins update separately, and the reader's many
// files take longer, so a new app can meet the old reader, still served from its own offline
// cache. That page reports its worker's progress under the old build id; "waiting" means the
// new reader is fully downloaded and takes over once the old page is gone.
import type { OfflineState, PreparationMessage } from '../offline/lifecycle';
import { validPreparation } from '../offline/preparation';
import { ReaderController, type ReaderBuild } from './controller';
import type { EventMessage } from './protocol';

export type ConnectOptions = {
  build: ReaderBuild;
  /** Puts a new, empty reader iframe into the page, replacing any earlier one. */
  mount: () => HTMLIFrameElement;
  beforeClose?: () => Promise<void>;
  onEvent: (event: EventMessage) => void;
  onUpdating?: () => void;
  onPreparation?: (message: PreparationMessage) => void;
  onController?: (controller: ReaderController) => void;
  signal?: AbortSignal;
};
const pause = (milliseconds: number): Promise<void> => new Promise(resolve => setTimeout(resolve, milliseconds));

export function watchPreparation(build: ReaderBuild, frame: () => HTMLIFrameElement | undefined, listener: (message: PreparationMessage) => void): () => void {
  const receive = (event: MessageEvent<unknown>): void => {
    const target = frame()?.contentWindow;
    if (event.origin === build.readerOrigin && target && event.source === target && validPreparation(event.data) && event.data.side === 'reader') listener(event.data);
  };
  window.addEventListener('message', receive);
  return () => window.removeEventListener('message', receive);
}

export async function connectReader(options: ConnectOptions): Promise<ReaderController> {
  const { build, signal } = options;
  let frame: HTMLIFrameElement | undefined, stale: OfflineState | undefined;
  const unwatch = watchPreparation(build, () => frame, message => {
    if (message.buildId === build.buildId) options.onPreparation?.(message);
    else if (stale !== 'waiting') stale = message.state;
  });
  // Early builds can miss reporting "waiting", so after a while it is tried again anyway.
  const updateReady = async (): Promise<boolean> => {
    options.onUpdating?.();
    const deadline = Date.now() + 15_000;
    while (Date.now() < deadline) {
      signal?.throwIfAborted();
      if (stale === 'waiting') return true;
      if (stale === 'blocked' || stale === 'unsupported' || stale === 'error') return false;
      await pause(200);
    }
    return true;
  };
  for (let attempt = 0; ; attempt++) {
    let controller: ReaderController | undefined;
    try {
      signal?.throwIfAborted();
      frame = options.mount();
      controller = new ReaderController({ iframe: frame, build, beforeClose: options.beforeClose });
      options.onController?.(controller);
      controller.subscribe(options.onEvent);
      stale = undefined;
      frame.src = `${build.readerOrigin}/`;
      await controller.start();
      signal?.throwIfAborted();
      // The reader keeps reporting its offline state for as long as its page is there.
      const opened = frame;
      const observer = new MutationObserver(() => { if (!opened.isConnected) { observer.disconnect(); unwatch(); } });
      observer.observe(document, { childList: true, subtree: true });
      return controller;
    } catch (error) {
      if (attempt < 5 && error instanceof Error && error.message === 'VERSION_MISMATCH' && await updateReady()) {
        controller?.destroy();
        await pause(500);
        continue;
      }
      if (signal?.aborted) controller?.destroy();
      unwatch();
      throw error;
    }
  }
}

/**
 * Loads the reader page once in the background so that it is cached before the first book and
 * any update is finished before the next one. Returns a function that stops it.
 */
export function warmReader(build: ReaderBuild, mount: () => HTMLIFrameElement, onPreparation: (message: PreparationMessage) => void): () => void {
  let frame: HTMLIFrameElement | undefined, stopped = false, reloads = 0, settle: ReturnType<typeof setTimeout> | undefined;
  const load = (): void => { if (stopped) return; frame = mount(); frame.src = `${build.readerOrigin}/`; };
  const reload = (): void => { frame?.remove(); frame = undefined; if (reloads++ < 3) setTimeout(load, 500); };
  const unwatch = watchPreparation(build, () => frame, message => {
    if (message.buildId !== build.buildId) { if (message.state === 'waiting') reload(); return; }
    // Installed, but this page came from the network: a second load shows that the cache serves it.
    if (message.state === 'blocked' && message.reason === 'NOT_CONTROLLED_REOPEN_REQUIRED' && reloads < 3) { reload(); return; }
    clearTimeout(settle);
    // A first install passes through "waiting" for a moment; only one that stays is an update.
    if (message.state === 'waiting') { settle = setTimeout(() => { onPreparation(message); stop(); }, 3000); return; }
    onPreparation(message);
    if (message.state !== 'installing') stop();
  });
  const stop = (): void => { stopped = true; clearTimeout(settle); unwatch(); frame?.remove(); frame = undefined; };
  load();
  return stop;
}
