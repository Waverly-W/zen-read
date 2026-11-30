#!/usr/bin/env python3
"""Builds the Chinese conversion tables in src/main/assets/reader/opencc/ from OpenCC.

Usage: build_opencc_tables.py <OpenCC data/dictionary dir> <output dir>

Input: STCharacters.txt, STPhrases.txt, TSCharacters.txt, TSPhrases.txt from OpenCC
(Apache-2.0) at the commit recorded in src/main/assets/reader/UPSTREAM.md.

Output: s2t.txt and t2s.txt, one `source<TAB>target` mapping per line. The reader rewrites
text in place and every saved position addresses characters by UTF-16 offset, so only
length-preserving mappings are kept:
- characters: the first (most common) candidate, and only when it has the same UTF-16
  length as the source (a BMP character never becomes a surrogate pair or the reverse);
- phrases: the first candidate, only when it has the same UTF-16 length as the source and
  differs from what the character table alone would produce.
"""
import os
import sys


def u16(s):
    return len(s.encode('utf-16-le')) // 2


def entries(path):
    with open(path, encoding='utf-8') as f:
        for line in f:
            line = line.rstrip('\n')
            if not line or line.startswith('#'):
                continue
            key, values = line.split('\t')
            yield key, values.split(' ')[0]


def build(src, chars_name, phrases_name):
    chars = {}
    for key, target in entries(os.path.join(src, chars_name)):
        if key != target and u16(key) == u16(target):
            chars[key] = target
    phrases = {}
    for key, target in entries(os.path.join(src, phrases_name)):
        if len(key) < 2 or u16(key) != u16(target):
            continue
        if ''.join(chars.get(c, c) for c in key) != target:
            phrases[key] = target
    return chars, phrases


def write(path, header, chars, phrases):
    with open(path, 'w', encoding='utf-8', newline='\n') as f:
        f.write(header)
        for key in sorted(chars):
            f.write(f'{key}\t{chars[key]}\n')
        for key in sorted(phrases):
            f.write(f'{key}\t{phrases[key]}\n')


def main():
    src, out = sys.argv[1], sys.argv[2]
    os.makedirs(out, exist_ok=True)
    for name, chars_name, phrases_name in (
        ('s2t', 'STCharacters.txt', 'STPhrases.txt'),
        ('t2s', 'TSCharacters.txt', 'TSPhrases.txt'),
    ):
        chars, phrases = build(src, chars_name, phrases_name)
        header = (f'# Generated from OpenCC (Apache-2.0) {chars_name} + {phrases_name} by '
                  f'reader/engine/tools/build_opencc_tables.py; length-preserving mappings only.\n')
        write(os.path.join(out, f'{name}.txt'), header, chars, phrases)
        print(name, len(chars), 'characters', len(phrases), 'phrases')


if __name__ == '__main__':
    main()
