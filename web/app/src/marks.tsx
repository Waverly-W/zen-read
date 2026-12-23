import { useEffect, useId, useLayoutEffect, useRef, useState, type RefObject } from 'react';
import { COLORS } from '../../src/domain/annotations';
import type { AnnotationView, MarkDraft, Outcome } from '../../src/domain/contracts';
import type { Focus } from '../../src/domain/reader';
import { readerRectToApp } from '../../src/reader/mapping';
import { LIMITS } from '../../src/security/limits';
import { explain } from './text';
import { Dialog, Icon } from './ui';

/** Writes of one book, by an open reader or, on the notes page, with a short-lived right to write. */
export type MarkActions = { create(draft: MarkDraft): Promise<Outcome<unknown>>; note(mark: AnnotationView, note: string): Promise<Outcome<unknown>>; remove(marks: AnnotationView[]): Promise<Outcome<unknown>> };

/** The note editor and the question before deleting something that was typed. */
export function useMarkEditor(actions: MarkActions, onClosed: () => void = () => {}) {
  const [editing, setEditing] = useState<AnnotationView | MarkDraft | null>(null);
  const [deleting, setDeleting] = useState<{ marks: AnnotationView[]; error: string | null } | null>(null);
  const close = (): void => { setEditing(null); setDeleting(null); onClosed(); };
  const remove = async (marks: AnnotationView[], confirmed = false): Promise<void> => {
    // A bare highlight is made again with one click; a note or tags are not.
    if (!confirmed && marks.some(mark => mark.note || mark.tags.length)) { setEditing(null); setDeleting({ marks, error: null }); return; }
    const result = await actions.remove(marks);
    if (result.ok) close(); else { setEditing(null); setDeleting({ marks, error: explain(result.code) }); }
  };
  const element = deleting ? (
    <Dialog title={deleting.marks.length > 1 ? `删除 ${deleting.marks.length} 条标注` : '删除这条标注'} onClose={close}>
      {deleting.error && <p className="notice error" role="alert">没有删除：{deleting.error}。</p>}
      {deleting.marks.filter(mark => mark.note || mark.tags.length).map(mark => <p key={mark.uuid} className="note-text clip">{mark.note || mark.tags.map(tag => `#${tag}`).join(' ')}</p>)}
      <p>写的笔记和标签会一起删除，不能撤销。同步后，其他设备上也会删除。</p>
      <div className="actions"><button type="button" className="danger" onClick={() => void remove(deleting.marks, true)}>删除标注</button><button type="button" onClick={close}>保留</button></div>
    </Dialog>
  ) : editing ? (
    <NoteEditor quote={editing.text} note={editing.note ?? ''} onClose={close} onDelete={'uuid' in editing ? () => void remove([editing]) : undefined}
      onSave={note => 'uuid' in editing ? actions.note(editing, note) : actions.create({ ...editing, note })} />
  ) : null;
  return { element, edit: setEditing, remove: (marks: AnnotationView[]) => void remove(marks), open: editing !== null || deleting !== null };
}

function NoteEditor({ quote, note, onSave, onDelete, onClose }: { quote: string; note: string; onSave: (note: string) => Promise<Outcome<unknown>>; onDelete?: () => void; onClose: () => void }) {
  const [text, setText] = useState(note), [busy, setBusy] = useState(false), [error, setError] = useState<string | null>(null), [leaving, setLeaving] = useState(false), [copied, setCopied] = useState(false);
  const input = useRef<HTMLTextAreaElement>(null), id = useId(), dirty = text.trim() !== note.trim();
  useEffect(() => { input.current?.focus(); }, []);
  useEffect(() => {
    if (!dirty) return;
    const here = location.hash, ask = (event: BeforeUnloadEvent): void => event.preventDefault();
    // Back or forward would drop the text. This comes before `hashchange`, so the router sees no change.
    const stay = (): void => { if (location.hash !== here) { history.pushState(null, '', here); setLeaving(true); } };
    window.addEventListener('beforeunload', ask); window.addEventListener('popstate', stay);
    return () => { window.removeEventListener('beforeunload', ask); window.removeEventListener('popstate', stay); };
  }, [dirty]);
  const save = async (): Promise<void> => {
    if (busy) return;
    setBusy(true); setError(null);
    const result = await onSave(text);
    setBusy(false);
    if (result.ok) onClose(); else setError(explain(result.code));
  };
  return (
    <Dialog title="笔记" onClose={() => { if (leaving) { setLeaving(false); input.current?.focus(); } else if (dirty) setLeaving(true); else onClose(); }}>
      {quote && <blockquote className="clip">{quote}</blockquote>}
      <label className="visually-hidden" htmlFor={id}>笔记内容</label>
      <textarea ref={input} id={id} rows={6} maxLength={LIMITS.note} value={text} placeholder="写下你的想法" onChange={event => { setText(event.target.value); setLeaving(false); }} onKeyDown={event => { if (event.key === 'Enter' && (event.ctrlKey || event.metaKey) && !event.nativeEvent.isComposing) { event.preventDefault(); void save(); } }} />
      {error && <div className="notice error" role="alert"><p>笔记没有保存：{error}。内容还在上面。</p><div className="actions"><button type="button" onClick={() => void navigator.clipboard.writeText(text).then(() => setCopied(true), () => {})}>{copied ? '已复制' : '复制笔记'}</button></div></div>}
      {leaving ? <div className="notice warning" role="alert"><p>笔记还没有保存。</p><div className="actions"><button type="button" className="primary" onClick={() => void save()}>保存笔记</button><button type="button" onClick={onClose}>放弃修改</button></div></div>
        : <div className="actions"><button type="button" className="primary" aria-disabled={busy} onClick={() => void save()}>{busy ? '正在保存…' : '保存笔记'}</button>{onDelete && <button type="button" className="quiet-danger" onClick={onDelete}>删除标注</button>}</div>}
    </Dialog>
  );
}

/** The menu next to selected text or a clicked mark. */
export function MarkMenu({ focus, canvas, mark, overlaps, writable, error, onStyle, onNote, onDelete }: {
  focus: Focus; canvas: RefObject<HTMLDivElement | null>; mark: AnnotationView | null; overlaps: AnnotationView[]; writable: boolean; error: string | null;
  onStyle: (type: 'highlight' | 'underline', color: string) => void; onNote: () => void; onDelete: () => void;
}) {
  const ref = useRef<HTMLDivElement>(null), [copied, setCopied] = useState(false);
  const text = focus.kind === 'selection' ? focus.text : mark?.text ?? '';
  useLayoutEffect(() => {
    const menu = ref.current, frame = canvas.current?.querySelector('iframe'), area = menu?.offsetParent?.getBoundingClientRect();
    if (!menu || !frame || !area) return;
    const rect = readerRectToApp(focus.rect, frame), { offsetWidth: width, offsetHeight: height } = menu;
    const above = rect.y - area.top - height - 10, below = rect.y + rect.height - area.top + 10, fits = below + height <= area.height - 4;
    // Phones put their own menu and handles above the selection.
    const under = above < 4 || (fits && focus.kind === 'selection' && window.matchMedia('(pointer: coarse)').matches);
    menu.style.left = `${Math.max(8, Math.min(rect.x + rect.width / 2 - area.left - width / 2, area.width - width - 8))}px`;
    menu.style.top = `${under ? fits ? below : Math.max(8, area.height - height - 8) : above}px`;
  });
  const type = mark?.type === 'underline' ? 'underline' : 'highlight', color = mark?.color.toUpperCase();
  return (
    <div ref={ref} className="mark-menu" role="group" aria-label={focus.kind === 'selection' ? '标注所选文字' : '标注'} data-testid="mark-menu">
      {mark?.note && <p className="note-text clip">{mark.note}</p>}
      {mark !== null && mark.tags.length > 0 && <p className="note-tags">{mark.tags.map(tag => `#${tag}`).join(' ')}</p>}
      {writable && <div className="colors">
        {COLORS.map(([value, name]) => <button key={value} type="button" className="color" aria-label={name} title={name} aria-pressed={mark ? color === value : undefined} ref={node => { node?.style.setProperty('--mark', `#${value}`); }} onClick={() => onStyle(type, value)} />)}
        <button type="button" className="color line" aria-label="下划线" title="下划线" aria-pressed={mark ? type === 'underline' : undefined} onClick={() => onStyle(mark && type === 'underline' ? 'highlight' : 'underline', mark?.color ?? COLORS[0][0])}><Icon name="underline" /></button>
      </div>}
      <div className="actions">
        {writable && <button type="button" onClick={onNote}>{mark?.note ? '改笔记' : '写笔记'}</button>}
        <button type="button" onClick={() => void navigator.clipboard.writeText(text).then(() => setCopied(true), () => {})}>{copied ? '已复制' : '复制'}</button>
        {writable && (mark || overlaps.length > 0) && <button type="button" onClick={onDelete}>删除标注</button>}
      </div>
      {error && <p className="error" role="alert">没有保存：{error}。</p>}
    </div>
  );
}
