import { describe, expect, it } from 'vitest';
import { imageType } from '../../../reader/engine/src/main/assets/reader/src/image-gallery.js';

const blob = (head: string, type = '') => new Blob([Uint8Array.from(head, c => c.charCodeAt(0))], { type });

describe('Picture type for the long-press preview (actual engine module)', () => {
  // The archive hands pictures over untyped; fetched back they read as '' or 'text/plain'.
  it.each([
    ['image/jpeg', '\xff\xd8\xff\xe0\x00\x10JFIF\x00\x01'],
    ['image/png', '\x89PNG\r\n\x1a\n\x00\x00\x00\x0d'],
    ['image/gif', 'GIF89a\x01\x00\x01\x00\x00\x00'],
    ['image/webp', 'RIFF\x24\x00\x00\x00WEBPVP8 '],
    ['image/avif', '\x00\x00\x00\x20ftypavif\x00\x00\x00\x00'],
  ])('recognises %s by its first bytes', async (type, head) => {
    expect(await imageType(blob(head))).toBe(type);
    expect(await imageType(blob(head, 'text/plain'))).toBe(type);
  });
  it('keeps a type the book already gives', async () => {
    expect(await imageType(blob('<svg/>', 'image/svg+xml'))).toBe('image/svg+xml');
  });
  it('does not call anything else a picture', async () => {
    expect(await imageType(blob('hello, reader', 'text/plain'))).toBe('text/plain');
    expect(await imageType(blob(''))).toBe('');
  });
});
