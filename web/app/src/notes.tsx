import { useMemo, useState } from 'react';
import type { AnnotationView } from '../../src/domain/contracts';
import { useAnnotations, useSnapshot, useTitle } from './context';
import { href } from './routes';
import { explain } from './text';
import { Empty } from './ui';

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
export function Notes({ ws }: { ws: string }) {
  useTitle('笔记');
  const snapshot = useSnapshot(ws), annotations = useAnnotations(ws);
  const [query, setQuery] = useState('');
  const books = snapshot.state === 'ready' ? snapshot.value.books : null, all = annotations.state === 'ready' ? annotations.value : null;
  const needle = query.trim().toLocaleLowerCase();
  const groups = useMemo(() => {
    if (!books || !all) return [];
    const found = needle ? all.filter(note => [note.text, note.note, note.chapter, ...note.tags].join('\n').toLocaleLowerCase().includes(needle)) : all;
    return books.map(book => ({ book, notes: found.filter(note => note.book === book.hash) })).filter(group => group.notes.length > 0);
  }, [books, all, needle]);
  const failure = snapshot.state === 'error' ? snapshot.code : annotations.state === 'error' ? annotations.code : null;
  return (
    <>
      <header className="page-head"><div><h1>笔记</h1><p className="hint">来自 Android 应用，网页版目前只能查看。</p></div>
        {all && all.length > 0 && <div className="actions"><input type="search" value={query} onChange={event => setQuery(event.target.value)} placeholder="引文、笔记或标签" aria-label="搜索笔记" /></div>}
      </header>
      {failure ? <Empty title="笔记读不出来"><p role="alert">{explain(failure)}</p></Empty>
        : !books || !all ? <p role="status">正在读取笔记…</p>
          : all.length === 0 ? <Empty title="还没有笔记"><p>在 Android 应用里划线或写笔记，同步后会出现在这里。</p></Empty>
            : groups.length === 0 ? <Empty title={`没有找到「${query.trim()}」`}><button type="button" onClick={() => setQuery('')}>清除搜索</button></Empty>
              : groups.map(({ book, notes }) => (
                <section key={book.hash} className="note-group"><h2>{book.title} <small>{notes.length} 条</small></h2>
                  <ul className="notes">{notes.map(note => <li key={note.uuid}>{book.availability === 'unsupported' ? <div className="note"><NoteBody note={note} /></div> : <a className="note" href={href({ page: 'read', ws, book: book.hash, annotation: note.uuid })}><NoteBody note={note} /></a>}</li>)}</ul>
                </section>
              ))}
    </>
  );
}
