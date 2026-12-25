import type { BookView, Snapshot } from '../../src/domain/contracts';
import { offlineText } from '../../src/offline/preparation';
export { offlineText };

const time = new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit' });
const day = new Intl.DateTimeFormat('zh-CN', { month: 'numeric', day: 'numeric' });
export function when(at: number): string {
  const date = new Date(at);
  return date.toDateString() === new Date().toDateString() ? time.format(date) : `${day.format(date)} ${time.format(date)}`;
}
export const dateTime = (at: number): string => `${new Date(at).getFullYear()} 年 ${day.format(at)} ${time.format(at)}`;
export const percent = (fraction: number): string => `${Math.floor(fraction * 1000) / 10}%`;
export function size(bytes: number): string {
  if (bytes >= 1024 ** 3) return `${(bytes / 1024 ** 3).toFixed(1)} GB`;
  return bytes < 1024 * 1024 ? `${Math.max(1, Math.round(bytes / 1024))} KB` : `${(bytes / 1024 / 1024).toFixed(bytes < 100 * 1024 * 1024 ? 1 : 0)} MB`;
}

/** Every code the storage, sync and reader layers report, as what happened and what to do. */
export function explain(code: string, detail?: string | null): string {
  const file = detail ? `（${detail}）` : '';
  switch (code) {
    case 'INVALID_BASE_URL': return '网址要以 https:// 开头，不含账号、问号或井号';
    case 'INVALID_BASE_PATH': return '网址的路径里有不支持的字符';
    case 'INVALID_FOLDER': return '文件夹里有不支持的字符';
    case 'INVALID_ACCOUNT': return '请填写用户名，不能含冒号';
    case 'PASSWORD_REQUIRED': return '请填写密码';
    case 'NO_DATA': return '连上了，但这个文件夹里没有 Zen Read 的数据。请先在 Android 应用里同步一次，并核对网址和文件夹与应用里的一致';
    case 'UNAUTHORIZED': return '用户名或密码不对';
    case 'DIGEST_ONLY': return '这个服务器只支持 Digest 认证，网页版用不了';
    case 'FORBIDDEN': return `账号没有访问权限${file}`;
    case 'UNREACHABLE': return '浏览器连不上这个地址。可能是网络断开、网址不对、证书无效，或者服务器没有允许网页访问（CORS）';
    case 'TIMEOUT': return '服务器太久没有回应，请稍后重试';
    case 'INTERRUPTED': return '传输中断，请重试';
    case 'HTTP_ERROR': return `服务器返回了错误${file}`;
    case 'PAIR_OFFLINE': return '二维码暂时用不了。请检查网络后重试，或者手动填写';
    case 'PAIR_EXPIRED': return '二维码已过期';
    case 'PAIR_DAMAGED': return '手机发来的内容打不开，请换一个二维码再扫';
    case 'RATE_LIMITED': return `服务器要求暂停请求${detail ? `，${when(Number(detail))} 后可以重试` : ''}`;
    case 'NOT_ZEN_READ': return '文件夹里的数据不是 Zen Read 的同步数据';
    case 'NEWER_VERSION': return '云端数据由更新版本的 Zen Read 写入，请刷新网页版后重试';
    case 'UNREADABLE': case 'SEGMENT_CORRUPT': return `云端有损坏的同步文件${file}。为避免丢数据，已停止上传；书架仍是上次同步的内容`;
    case 'LISTING_INCOMPLETE': case 'INVALID_LISTING': return '服务器返回的文件列表不完整，已停止同步；书架仍是上次同步的内容';
    case 'LOG_MISSING': return '云端的同步记录不见了，已停止同步。请检查服务器上的 ZenRead 文件夹';
    case 'CLOUD_CHANGING': return '其他设备正在整理云端数据，请稍后重试';
    case 'SNAPSHOT_TOO_LARGE': return '云端数据超过网页版能处理的大小';
    case 'PUBLISH_UNCONFIRMED': return '修改已上传，但读回来核对不一致，会保留在本机，下次同步再试';
    case 'NO_LOCKS': return '这个浏览器缺少防止多标签页互相覆盖的功能，网页版在这里只能阅读，不能保存或同步';
    case 'BUSY': return '另一个标签页正在同步';
    case 'NOT_CONNECTED': return '输入密码后才能下载';
    case 'NOT_UPLOADED': return '云端还没有这本书的文件。请在 Android 应用里等它上传完再试';
    case 'BOOK_CORRUPT': return '下载的文件与原书不一致，没有保存';
    case 'BOOK_NOT_AVAILABLE': return '这本书已从书架移除或设为私密';
    case 'TOO_LARGE': case 'FILE_TOO_LARGE': return '文件超过 100 MB，网页版打不开';
    case 'NOT_EPUB': return '不是有效的 EPUB 文件';
    case 'QUOTA_EXCEEDED': return '浏览器给网页版的存储空间满了';
    case 'DATABASE_NEWER': return '书库由更新的网页版创建。请关闭所有网页版标签页后重新打开';
    case 'DATABASE_CLOSED': return '书库已关闭，请刷新页面';
    case 'NOTE_TOO_LONG': return '笔记太长，最多约 6 万字';
    case 'INVALID_MARK': return '这段内容标注不了';
    case 'MARK_GONE': return '这条标注已经被删除';
    case 'PASSAGE_TAKEN': return '这段文字已经有另一条同样式的标注';
    case 'NOT_BACKUP': return '不是 Zen Read 网页版的备份文件';
    case 'BACKUP_NEWER': return '备份由更新的网页版制作，请刷新网页版后重试';
    case 'BACKUP_DAMAGED': return '备份文件不完整或被改动过，没有恢复任何内容';
    case 'BACKUP_TOO_LARGE': return '书太多，一个备份文件最多 4 GB。请不包含书的文件再试';
    case 'WRONG_LIBRARY': return '这个备份不属于这个书库';
    case 'READ_ONLY': return '另一个标签页正在读这本书，这里不能保存';
    case 'VERSION_MISMATCH': return '阅读器还没更新到新版本，请关闭所有网页版标签页后重新打开';
    case 'HANDSHAKE_TIMEOUT': return '阅读器没有加载出来，请检查网络后重试';
    case 'OPEN_FAILED': case 'ENGINE_ERROR': case 'OPEN_TIMEOUT': case 'OPENFILE_TIMEOUT': return `打不开这本书，文件可能已损坏或格式不标准（${code}）`;
    case 'CHAPTER_LOAD_FAILED': return '这一章加载失败';
    case 'WORKSPACE_GONE': return '这个书库已从浏览器移除';
    default: return `出了意外的问题（${code}）`;
  }
}
export function availability(book: BookView): string {
  switch (book.availability) {
    case 'ready': return '已下载'; case 'remote': return '仅云端'; case 'downloading': return '下载中';
    case 'missing': return '文件尚未就绪'; case 'failed': return '下载失败'; case 'unsupported': return `${book.format} 暂不支持`; case 'absent': return '备份里没有文件';
  }
}
export function syncText({ sync, pending, cloudConfirmedAt, snapshotAt }: Snapshot): { tone: 'busy' | 'ok' | 'wait' | 'error'; text: string } {
  const waiting = pending ? `${pending} 处修改待同步` : '';
  switch (sync.phase) {
    case 'checking': case 'listing': return { tone: 'busy', text: '正在检查云端…' };
    case 'reading': return { tone: 'busy', text: `正在读取云端记录 ${sync.done}/${sync.total}` };
    case 'applying': return { tone: 'busy', text: '正在更新书架…' };
    case 'publishing': case 'confirming': return { tone: 'busy', text: '正在上传修改…' };
    case 'failed': return { tone: 'error', text: `${explain(sync.error ?? '', sync.detail)}${waiting ? `。${waiting}` : ''}` };
    case 'disconnected': if (sync.error) return { tone: 'error', text: `${explain(sync.error)}${waiting ? `。${waiting}` : ''}` }; return { tone: 'wait', text: [waiting, snapshotAt ? `书架更新于 ${when(snapshotAt)}` : ''].filter(Boolean).join(' · ') || '还没有同步过' };
    case 'idle': return waiting ? { tone: 'wait', text: waiting } : { tone: 'ok', text: snapshotAt ? `已同步 · ${when(Math.max(snapshotAt, cloudConfirmedAt ?? 0))}` : '还没有同步过' };
  }
}
