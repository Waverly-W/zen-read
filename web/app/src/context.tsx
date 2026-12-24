import { createContext, useContext, useEffect, useState, type ReactNode } from 'react';
import type { AnnotationView, Snapshot, WorkspaceView } from '../../src/domain/contracts';
import type { PreparationMessage, SwBuild } from '../../src/offline/lifecycle';
import type { OfflinePreparation } from '../../src/offline/register';
import type { SafeStyle } from '../../src/reader/protocol';
import type { AutoSync } from '../../src/sync/auto';
import type { LibraryClient } from '../../src/sync/client';

export type Services = {
  client: LibraryClient; auto: AutoSync; build: SwBuild; local: string;
  workspaces: WorkspaceView[]; reloadWorkspaces: () => Promise<void>;
  style: SafeStyle; setStyle: (style: SafeStyle) => void;
  offline: { app: OfflinePreparation; reader: OfflinePreparation }; onReaderPreparation: (message: PreparationMessage) => void;
};
const Context = createContext<Services | null>(null);
export function ServicesProvider({ value, children }: { value: Services; children: ReactNode }) { return <Context value={value}>{children}</Context>; }
export function useServices(): Services { const value = useContext(Context); if (!value) throw new Error('SERVICES_MISSING'); return value; }

export type Loaded<T> = { state: 'loading' } | { state: 'error'; code: string } | { state: 'ready'; value: T };
/**
 * Reads again whenever the workspace changes, here or in another tab. Changes that arrive during
 * a read cause one more read, not one each: a sync reports many, and a large library reads slowly.
 */
function useLive<T>(ws: string, read: () => Promise<Loaded<T>>, key: string): Loaded<T> {
  const { client } = useServices();
  const [result, setResult] = useState<{ key: string; value: Loaded<T> }>({ key: '', value: { state: 'loading' } });
  useEffect(() => {
    let reading = false, stale = false, active = true;
    const update = (): void => {
      if (reading) { stale = true; return; }
      reading = true; stale = false;
      void read().then(value => { reading = false; if (!active) return; setResult({ key, value }); if (stale) update(); });
    };
    const visible = (): void => { if (document.visibilityState === 'visible') update(); };
    const stop = client.subscribe(ws, update);
    document.addEventListener('visibilitychange', visible);
    update();
    return () => { active = false; stop(); document.removeEventListener('visibilitychange', visible); };
  }, [client, key]);
  return result.key === key ? result.value : { state: 'loading' };
}
export function useSnapshot(ws: string): Loaded<Snapshot> {
  const { client } = useServices();
  return useLive(ws, async () => { const result = await client.readSnapshot(ws); return result.ok ? { state: 'ready', value: result.value } : { state: 'error', code: result.code }; }, `snapshot/${ws}`);
}
export function useAnnotations(ws: string, book?: string): Loaded<AnnotationView[]> {
  const { client } = useServices();
  return useLive(ws, () => client.readAnnotations(ws, book).then((value): Loaded<AnnotationView[]> => ({ state: 'ready', value }), () => ({ state: 'error', code: 'STORAGE_FAILED' })), `annotations/${ws}/${book ?? ''}`);
}
export function useTitle(title: string): void { useEffect(() => { document.title = `${title} · Zen Read`; }, [title]); }
