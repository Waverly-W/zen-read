import type { OfflinePreparation } from './register';
import type { OfflineState, PreparationMessage } from './lifecycle';

const STATES: OfflineState[] = ['installing', 'ready', 'waiting', 'blocked', 'unsupported', 'error'];
export function validPreparation(value: unknown): value is PreparationMessage {
  if (!value || typeof value !== 'object') return false;
  const message = value as Record<string, unknown>;
  return message.protocol === 1 && message.type === 'offline-preparation' && (message.side === 'app' || message.side === 'reader') && typeof message.buildId === 'string' && STATES.includes(message.state as OfflineState) && (message.reason === undefined || typeof message.reason === 'string');
}
/** What the offline cache means for the reader, from the two sides' states. */
export function offlineText(app: OfflinePreparation, reader: OfflinePreparation): string {
  const sides = [app, reader];
  const some = (state: OfflineState): boolean => sides.some(side => side.state === state);
  if (some('unsupported')) return '这个浏览器不支持断网使用';
  if (some('error')) return '离线缓存没有完成，刷新页面会重试';
  if (some('waiting')) return '新版本已下载，关闭所有网页版标签页后重新打开生效';
  if (some('installing')) return '正在缓存，完成后可断网使用';
  const blocked = sides.filter(side => side.state === 'blocked');
  if (!blocked.length) return '可断网使用';
  if (blocked.every(side => side.reason === 'NOT_CONTROLLED_REOPEN_REQUIRED')) return '已缓存，刷新后可断网使用';
  return blocked.some(side => side.reason === 'SERVICE_WORKER_REGISTRATION_REJECTED') ? '浏览器没有允许离线缓存' : '离线缓存暂不可用，请关闭所有网页版标签页后重新打开';
}
