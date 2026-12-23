// Highlights and notes as Markdown, laid out like the app's `AnnotationMarkdown.kt`, for reading
// and for note apps. Not a backup: ids, colours and times are left out.
import type { AnnotationView, BookView } from './contracts';

const oneLine = (text: string): string => text.replace(/\s+/g, ' ').trim();
/** Text from a book: shown as it is, never as formatting, links, images or HTML. */
const literal = (text: string): string => text.replace(/[\\`*_[\]<>&|~]/g, '\\$&').replace(/^(\s*)([#+=-]|\d+(?=[.)]))/gm, (_, space: string, mark: string) => /\d/.test(mark) ? `${space}${mark}\\` : `${space}\\${mark}`);
/** The reader's own note keeps its Markdown; only HTML tags and entities are shown as text. */
const own = (text: string): string => text.replace(/<(?=[a-z/!?])|&(?=#?\w+;)/gi, '\\$&');

export function markdown(book: Pick<BookView, 'title' | 'author'>, annotations: AnnotationView[]): string {
  const lines = [`# ${literal(oneLine(book.title))}`];
  if (book.author.trim()) lines.push('', literal(oneLine(book.author)));
  let chapter: string | null = null;
  for (const mark of annotations.filter(item => item.type !== 'bookmark').sort((a, b) => a.position - b.position || a.createdAt - b.createdAt)) {
    if (mark.chapter !== chapter) { chapter = mark.chapter; lines.push('', `## ${literal(oneLine(chapter)) || '—'}`); }
    lines.push('', ...literal(mark.text.trim()).split(/\r?\n/).map(line => `> ${line}`.trimEnd()));
    if (mark.note.trim()) lines.push('', own(mark.note.trim()));
    if (mark.tags.length) lines.push('', mark.tags.map(tag => `#${own(oneLine(tag)).replaceAll(' ', '-')}`).join(' '));
    // The place in the book, out of sight in rendered text. A comment must not contain "--" or ">".
    lines.push('', `<!-- ${mark.cfi.replace(/--+|[<>]/g, text => encodeURIComponent(text).replaceAll('-', '%2D'))} -->`);
  }
  return `${lines.join('\n')}\n`;
}
export const hasQuotes = (annotations: AnnotationView[]): boolean => annotations.some(item => item.type !== 'bookmark');
/** The title without characters that file systems reject. */
export const fileName = (title: string): string => `${[...title.replace(/[\\/:*?"<>|\u0000-\u001f]/g, ' ').trim()].slice(0, 80).join('') || 'notes'}.md`;
