/// <reference path="./css-tree-subpaths.d.ts" />
// css-tree's main entry also bundles its lexer with the syntax of every CSS property (about 38 KB
// compressed), which the book policy never uses. These subpaths are the same parser, walker and
// generator without it; test/unit/css-tree.test.ts checks that they agree with the main entry.
import parse from 'css-tree/parser';
import walk from 'css-tree/walker';
import generate from 'css-tree/generator';
import { url, ident, string } from 'css-tree/utils';

export { parse, walk, generate, url, ident, string };
