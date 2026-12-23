import { sideBase } from '../security/origins';
import { preparationMessage, type OfflineSide, type OfflineState, type PreparationMessage, type SwBuild } from './lifecycle';

export type OfflinePreparation = Readonly<{ side: OfflineSide; buildId: string; state: OfflineState; registration?: ServiceWorkerRegistration; reason?: string }>;
declare const __WEB_BUILD__: SwBuild;

type WorkerStatus = { protocol: 1; type: 'offline-status'; nonce: string; side: OfflineSide; buildId: string; complete: boolean };
export function parseWorkerStatus(value: unknown, nonce: string): WorkerStatus | undefined {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return;
  const message = value as Record<string, unknown>;
  if (Object.keys(message).length !== 6 || message.protocol !== 1 || message.type !== 'offline-status' || message.nonce !== nonce || (message.side !== 'app' && message.side !== 'reader') || typeof message.buildId !== 'string' || !/^[0-9a-f]{16}$/.test(message.buildId) || typeof message.complete !== 'boolean') return;
  return { protocol: 1, type: 'offline-status', nonce, side: message.side, buildId: message.buildId, complete: message.complete };
}
export function queryWorkerStatus(worker: ServiceWorker): Promise<WorkerStatus> {
  const nonce = crypto.randomUUID();
  const channel = new MessageChannel();
  return new Promise((resolve, reject) => {
    const timeout = window.setTimeout(() => { channel.port1.close(); reject(new Error('OFFLINE_STATUS_TIMEOUT')); }, 5000);
    channel.port1.onmessage = (event: MessageEvent<unknown>) => {
      const status = parseWorkerStatus(event.data, nonce);
      if (!status) return;
      clearTimeout(timeout); channel.port1.close(); resolve(status);
    };
    worker.postMessage({ protocol: 1, type: 'offline-status-query', nonce }, [channel.port2]);
  });
}
export async function registerOffline(side: OfflineSide, build: SwBuild, navigatorLike: Navigator = navigator): Promise<OfflinePreparation> {
  const emit = (state: OfflineState, reason?: string, registration?: ServiceWorkerRegistration): OfflinePreparation => {
    const result: OfflinePreparation = { side, buildId: build.buildId, state, ...(reason ? { reason } : {}), ...(registration ? { registration } : {}) };
    window.dispatchEvent(new CustomEvent('zen-read-offline', { detail: result }));
    if (side === 'reader' && window.parent === window) {
      const output = document.getElementById('reader-status');
      if (output) {
        const instruction = state === 'ready' ? '本源缓存摘要已校验且页面受匹配版本控制。请返回应用完成iframe路径准备。' : state === 'waiting' ? '先保存阅读进度，再关闭所有应用与阅读器页面后重开。不会强制激活。' : '若安装已完成，请关闭此页后重新打开以建立控制；不代表双源已离线就绪。';
        output.textContent = `R离线准备\nbuildId: ${build.buildId}\n状态: ${state}\n控制器: ${navigatorLike.serviceWorker?.controller ? '存在，需版本/摘要查询通过' : '未控制'}\n${reason ?? ''}\n${instruction}`;
      }
    }
    if (side === 'reader' && window.parent !== window && window.location.origin === build.readerOrigin) window.parent.postMessage(preparationMessage(side, build.buildId, state, reason), build.appOrigin);
    return result;
  };
  const serviceWorkers = navigatorLike.serviceWorker;
  if (!window.isSecureContext || !serviceWorkers || typeof serviceWorkers.register !== 'function' || typeof serviceWorkers.addEventListener !== 'function') return emit('unsupported', 'SERVICE_WORKER_UNAVAILABLE');
  let registration: ServiceWorkerRegistration;
  try { registration = await serviceWorkers.register(`${sideBase(side)}sw.js`, { scope: sideBase(side) }); }
  catch { return emit('blocked', 'SERVICE_WORKER_REGISTRATION_REJECTED'); }
  if (!registration || typeof registration.addEventListener !== 'function') return emit('unsupported', 'SERVICE_WORKER_REGISTRATION_UNAVAILABLE');
  const inspect = async (): Promise<OfflinePreparation> => {
    const waiting = (): OfflinePreparation => emit('waiting', '关闭所有相关页面后重开；不强制激活', registration);
    if (registration.waiting) return waiting();
    const controller = serviceWorkers.controller;
    if (!controller) {
      if (!registration.installing && !registration.active) return emit('error', 'PRECACHE_INSTALL_FAILED', registration);
      return emit(registration.installing ? 'installing' : 'blocked', 'NOT_CONTROLLED_REOPEN_REQUIRED', registration);
    }
    const status = await queryWorkerStatus(controller);
    // An update can finish during the query; its "waiting" must not be overwritten by this answer.
    if (registration.waiting) return waiting();
    if (controller !== serviceWorkers.controller) return emit('blocked', 'CONTROLLER_CHANGED_RETRY', registration);
    if (status.side !== side || status.buildId !== build.buildId) return emit('blocked', 'VERSION_MISMATCH', registration);
    return emit(status.complete ? 'ready' : 'blocked', status.complete ? undefined : 'PRECACHE_INCOMPLETE', registration);
  };
  serviceWorkers.addEventListener('controllerchange', () => { void inspect().catch(() => emit('error', 'OFFLINE_STATUS_FAILED', registration)); });
  const follow = (worker: ServiceWorker | null | undefined): void => {
    worker?.addEventListener('statechange', () => { void inspect().catch(() => emit('error', 'OFFLINE_STATUS_FAILED', registration)); });
  };
  registration.addEventListener('updatefound', () => follow(registration.installing));
  // A page that loads during an install gets no updatefound for it.
  follow(registration.installing); follow(registration.waiting);
  serviceWorkers.addEventListener('message', (event: MessageEvent<unknown>) => {
    if (![registration.installing, registration.waiting, registration.active].includes(event.source as ServiceWorker | null)) return;
    // Notifications are hints only: always ask the actual controller over a fresh private port.
    void inspect().catch(() => emit('error', 'OFFLINE_STATUS_FAILED', registration));
  });
  return inspect();
}
let readerPreparation: Promise<OfflinePreparation> | undefined;
export function bootReaderPreparation(build: SwBuild = __WEB_BUILD__): Promise<OfflinePreparation> {
  readerPreparation ??= registerOffline('reader', build);
  return readerPreparation;
}
if (typeof window !== 'undefined' && typeof __WEB_BUILD__ !== 'undefined' && window.parent !== window && window.location.origin === __WEB_BUILD__.readerOrigin) {
  void bootReaderPreparation().catch(() => window.parent.postMessage(preparationMessage('reader', __WEB_BUILD__.buildId, 'error', 'SERVICE_WORKER_REGISTRATION_FAILED'), __WEB_BUILD__.appOrigin));
}
