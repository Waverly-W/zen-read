import { expect, it } from 'vitest';
import * as full from 'css-tree';
import * as small from '../../reader-host/css-tree';

// What the book policy relies on: it rewrites and drops nodes of these kinds, so both builds must
// see the same tree. The odd ones are ways to hide a URL from a parser.
const sheets = [
  '@charset "utf-8"; @import url("a.css") screen and (min-width: 10px); @import "b.css";',
  '@font-face { font-family: "书"; src: url(fonts/a.ttf) format("truetype"), url("data:font/woff;base64,AA") }',
  '@media (prefers-color-scheme: dark) { p > a:not(.x):nth-child(2n + 1)::before { content: "\\201C" counter(c) } }',
  '@supports (display: grid) { :root { --img: url(x.png); --y: { a: b } } div { background: var(--img, url(y.png)) } }',
  '@namespace epub "http://www.idpf.org/2007/ops"; [epub|type~="noteref"] { vertical-align: super !important }',
  '@page :first { margin: 1in } @container card (width > 40em) { h1 { font-size: calc(1em + 2vw) } }',
  'p{background:u\\72l(evil.png);background:URL( "a\\"b.png" );behavior:url(#x);color:#FFF}',
  'p { color: red; ; broken; width: } } a { b: c',
  'a { background: image-set("a.png" 1x, url(b.png) 2x); filter: progid:DXImageTransform.Microsoft.Alpha(opacity=50) }',
  '<!-- .a { color: red } --> .b { unicode-range: U+26, U+0-7F, U+4E??; transform: translate(-50%, +1.5e3px) }',
];

it.each(sheets)('按子路径引入的 css-tree 与完整入口一致：%s', sheet => {
  const run = (css: typeof full | typeof small) => {
    const errors: string[] = [];
    const ast = css.parse(sheet, { context: 'stylesheet', parseValue: true, parseCustomProperty: true, onParseError: error => errors.push(error.message) });
    const seen: unknown[] = [];
    css.walk(ast, { enter(node: full.CssNode) { seen.push([node.type, 'name' in node ? node.name : undefined, 'value' in node && typeof node.value === 'string' ? node.value : undefined]); } });
    return { errors, seen, text: css.generate(ast) };
  };
  expect(run(small)).toEqual(run(full));
});

it('声明列表与解码工具一致', () => {
  const inline = 'color: red; background: u\\72l("a b.png")';
  const text = (css: typeof full | typeof small) => css.generate(css.parse(inline, { context: 'declarationList', parseCustomProperty: true }));
  expect(text(small)).toBe(text(full));
  expect(small.url.decode('url("a\\"b.png")')).toBe(full.url.decode('url("a\\"b.png")'));
  expect(small.ident.decode('u\\72l')).toBe('url');
  expect(small.string.decode('"\\201C"')).toBe(full.string.decode('"\\201C"'));
});
