import { useMemo, useState } from 'react';
import type { AnnotationView, Outcome } from '../../src/domain/contracts';
import { fileName, hasQuotes, markdown } from '../../src/domain/export';
import { useAnnotations, useServices, useSnapshot, useTitle } from './context';
import { useMarkEditor } from './marks';
import { href } from './routes';
import { explain } from './text';
import { Empty, Icon, download, useSteps } from './ui';

const byBook = (notes: AnnotationView[]): Map<string, AnnotationView[]> => { const map = new Map<string, AnnotationView[]>(); for (const note of notes) { const list = map.get(note.book); if (list) list.push(note); else map.set(note.book, [note]); } return map; };
export const KIND = { highlight: '高亮', underline: '下划线', bookmark: '书签' } as const;
export function NoteBody({ note }: { note: AnnotationView }) {
  return (
    <>
      <span className="note-kind"><i className={`swatch ${note.type}`} ref={node => { if (node && /^[0-9a-f]{6}$/i.test(note.color)) node.style.setProperty('--mark', `#${note.color}`); }} />{KIND[note.type]}{note.chapter && ` · ${note.chapter}`}</span>
      {note.text && <q>{note.text}</q>}
      {note.note && <span className="note-text">{note.note}</span>}
      {note.tags.length > 0 && <span className="note-tags">{note.tags.map(tag => `#${tag}`).join(' ')}</span>}
    </>
  );
}
export function NoteActions({ note, onEdit, onDelete }: { note: AnnotationView; onEdit: (note: AnnotationView) => void; onDelete: (note: AnnotationView) => void }) {
  return note.type === 'bookmark' ? <button type="button" className="icon-button" aria-label="删除书签" title="删除书签" onClick={() => onDelete(note)}><Icon name="trash" /></button>
    : <button type="button" className="icon-button" aria-label="编辑笔记" title="编辑笔记" onClick={() => onEdit(note)}><Icon name="edit" /></button>;
}
export function Notes({ ws }: { ws: string }) {
  useTitle('笔记');
  const { client, auto } = useServices();
  const snapshot = useSnapshot(ws), annotations = useAnnotations(ws);
  const [query, setQuery] = useState('');
  const write = async (book: string, work: Parameters<typeof client.withWriter<unknown>>[2]): Promise<Outcome<unknown>> => { const result = await client.withWriter(ws, book, work); if (result.ok) auto.afterReading(ws); return result; };
  const editor = useMarkEditor({
    create: () => Promise.resolve({ ok: false, code: 'READ_ONLY' }),
    note: (mark, note) => write(mark.book, writer => client.changeMark(ws, writer, mark.uuid, { note })),
    remove: marks => write(marks[0]!.book, writer => client.removeMarks(ws, writer, marks.map(mark => mark.uuid))),
  });
  const books = snapshot.state === 'ready' ? snapshot.value.books : null, all = annotations.state === 'ready' ? annotations.value : null;
  const writable = snapshot.state === 'ready' && snapshot.value.workspace.type !== 'backup';
  const needle = query.trim().toLocaleLowerCase();
  const owned = useMemo(() => byBook(all ?? []), [all]);
  const { groups, total } = useMemo(() => {
    const found = needle && all ? byBook(all.filter(note => [note.text, note.note, note.chapter, ...note.tags].join('\n').toLocaleLowerCase().includes(needle))) : owned;
    // `before`: notes listed above this book, to draw a long page in steps.
    let total = 0;
    const groups = (books ?? []).flatMap(book => { const notes = found.get(book.hash); if (!notes) return []; const before = total; total += notes.length; return [{ book, notes, before }]; });
    return { groups, total };
  }, [books, all, owned, needle]);
  const { count, end } = useSteps(total, `notes/${ws}`);
  // Exports are whole books: a search narrows what is shown, not what is saved.
  const text = (hash: string): string => { const book = books!.find(item => item.hash === hash)!; return markdown(book, owned.get(hash) ?? []); };
  const save = (name: string, content: string): void => download(name, new Blob([content], { type: 'text/markdown;charset=utf-8' }));
  const exportAll = (): void => save('Zen Read 笔记.md', books!.filter(book => hasQuotes(owned.get(book.hash) ?? [])).map(book => text(book.hash)).join('\n'));
  const failure = snapshot.state === 'error' ? snapshot.code : annotations.state === 'error' ? annotations.code : null;
  return (
    <>
      <header className="page-head"><div><h1>笔记</h1></div>
        {books && all && all.length > 0 && <div className="actions"><input type="search" value={query} onChange={event => setQuery(event.target.value)} placeholder="引文、笔记或标签" aria-label="搜索笔记" />{hasQuotes(all) && <button type="button" onClick={exportAll}>全部导出为 Markdown</button>}</div>}
      </header>
      {failure ? <Empty title="笔记读不出来"><p role="alert">{explain(failure)}</p></Empty>
        : !books || !all ? <p role="status">正在读取笔记…</p>
          : all.length === 0 ? <Empty title="还没有笔记"><p>读书时选中文字，就能划线或写笔记。{snapshot.state === 'ready' && snapshot.value.workspace.type === 'account' && '手机上的笔记同步后也会出现在这里。'}</p></Empty>
            : groups.length === 0 ? <Empty title={`没有找到「${query.trim()}」`}><button type="button" onClick={() => setQuery('')}>清除搜索</button></Empty>
              : <>{groups.filter(({ before }) => before < count).map(({ book, notes, before }) => (
                <section key={book.hash} className="note-group"><header><h2>{book.title} <small>{notes.length} 条</small></h2>{hasQuotes(owned.get(book.hash) ?? []) && <button type="button" onClick={() => save(fileName(book.title), text(book.hash))} aria-label={`把《${book.title}》的笔记导出为 Markdown`}>导出</button>}</header>
                  <ul className="notes">{notes.slice(0, count - before).map(note => <li key={note.uuid} className="note-row">{book.availability === 'unsupported' || book.availability === 'absent' ? <div className="note"><NoteBody note={note} /></div> : <a className="note" href={href({ page: 'read', ws, book: book.hash, annotation: note.uuid })}><NoteBody note={note} /></a>}{writable && <NoteActions note={note} onEdit={editor.edit} onDelete={mark => editor.remove([mark])} />}</li>)}</ul>
                </section>
              ))}{end}</>}
      {editor.element}
    </>
  );
}
