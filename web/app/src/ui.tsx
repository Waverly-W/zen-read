import { useEffect, useRef, type ReactNode } from 'react';

const PATHS = {
  back: 'M15 5l-7 7 7 7', prev: 'M15 5l-7 7 7 7', next: 'M9 5l7 7-7 7', close: 'M6 6l12 12M18 6L6 18',
  toc: 'M5 7h14M5 12h14M5 17h9', search: 'M11 5a6 6 0 100 12 6 6 0 000-12zM16 16l4 4', notes: 'M6 4h9l4 4v12H6zM9 11h7M9 15h5',
  style: 'M4 18l5-12 5 12M6 14h6M15 18l3-7 3 7M16 16h4', book: 'M12 7c-3-2-6-2-8-1v12c2-1 5-1 8 1 3-2 6-2 8-1V6c-2-1-5-1-8 1zm0 0v12',
  sync: 'M5 12a7 7 0 0112-5l2 2M19 12a7 7 0 01-12 5l-2-2M19 5v4h-4M5 19v-4h4', add: 'M12 5v14M5 12h14', more: 'M6 12h.01M12 12h.01M18 12h.01',
  bookmark: 'M7 4h10v16l-5-4-5 4z', underline: 'M7 4v7a5 5 0 0010 0V4M6 20h12', edit: 'M5 19l1-4L16 5l3 3L9 18zM14 7l3 3', trash: 'M5 7h14M10 7V4h4v3M7 7l1 13h8l1-13', archive: 'M4 5h16v4H4zM6 9v10h12V9M10 13h4',
  settings: 'M5 8h8M17 8h2M5 16h2M11 16h8M15 6v4M9 14v4', cloud: 'M7 18a4 4 0 010-8 5 5 0 019.6-1A4.5 4.5 0 0117 18z', device: 'M4 6h16v10H4zM9 20h6',
};
export function Icon({ name }: { name: keyof typeof PATHS }) {
  return <svg className="icon" viewBox="0 0 24 24" aria-hidden="true"><path d={PATHS[name]} /></svg>;
}
/** A modal built on the browser's own: it traps focus, closes with Escape and gives focus back. */
export function Dialog({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => { const dialog = ref.current!, opener = document.activeElement; dialog.showModal(); return () => { dialog.close(); if (opener instanceof HTMLElement) opener.focus(); }; }, []);
  return (
    <dialog ref={ref} className="dialog" aria-labelledby="dialog-title" onCancel={event => { event.preventDefault(); onClose(); }} onClick={event => { if (event.target === ref.current) onClose(); }}>
      <div className="dialog-body">
        <header><h2 id="dialog-title">{title}</h2><button type="button" className="icon-button" aria-label="关闭" onClick={onClose}><Icon name="close" /></button></header>
        {children}
      </div>
    </dialog>
  );
}
export function Empty({ title, children }: { title: string; children?: ReactNode }) { return <div className="empty"><h2>{title}</h2>{children}</div>; }
export function Skeleton() { return <div className="grid" role="status" aria-label="正在读取书架">{Array.from({ length: 6 }, (_, index) => <div key={index} className="card skeleton"><div className="cover" /><div className="line" /><div className="line short" /></div>)}</div>; }
export function download(name: string, content: Blob): void {
  const url = URL.createObjectURL(content), link = document.createElement('a');
  link.href = url; link.download = name; link.click();
  setTimeout(() => URL.revokeObjectURL(url), 60_000);
}
