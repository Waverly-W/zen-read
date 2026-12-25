// node reader/engine/src/test/js/mobi-decode.mjs
// mobi.js collects MOBI text in growing buffers and reads HUFF codes with 32-bit integers. The
// bytes must be exactly those of the original foliate-js code, which is copied below.
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

// The decoders are private to mobi.js: evaluate the part of the file that defines them.
const source = readFileSync(new URL('../../main/assets/reader/src/mobi.js', import.meta.url), 'utf8')
const cut = (from, to) => source.slice(source.indexOf(from), source.indexOf(to))
const { ByteCollector, decompressPalmDOC, read32Bits, huffcdic } = new Function('getStruct', 'getUint', 'HUFF_HEADER', 'CDIC_HEADER',
  cut('class ByteCollector', 'const concatTypedArray3') + cut('const decompressPalmDOC', 'const getIndexData') +
  'return { ByteCollector, decompressPalmDOC, read32Bits, huffcdic }')(
  (header, buffer) => header(buffer), buffer => new Uint8Array(buffer).reduce((a, b) => a * 256 + b, 0),
  () => ({ magic: 'HUFF', offset1: 0, offset2: 1024 }),
  buffer => ({ magic: 'CDIC', length: 0, codeLength: 8, numEntries: 256 }))

const originalPalmDOC = array => {
  let output = []
  for (let i = 0; i < array.length; i++) {
    const byte = array[i]
    if (byte === 0) output.push(0)
    else if (byte <= 8)
      for (const x of array.subarray(i + 1, (i += byte) + 1))
        output.push(x)
    else if (byte <= 0b0111_1111) output.push(byte)
    else if (byte <= 0b1011_1111) {
      const bytes = (byte << 8) | array[i++ + 1]
      const distance = (bytes & 0b0011_1111_1111_1111) >>> 3
      const length = (bytes & 0b111) + 3
      for (let j = 0; j < length; j++)
        output.push(output[output.length - distance])
    }
    else output.push(32, byte ^ 0b1000_0000)
  }
  return Uint8Array.from(output)
}
const originalRead32Bits = (byteArray, from) => {
  const startByte = from >> 3
  const end = from + 32
  const endByte = end >> 3
  let bits = 0n
  for (let i = startByte; i <= endByte; i++)
    bits = bits << 8n | BigInt(byteArray[i] ?? 0)
  return (bits >> (8n - BigInt(end & 7))) & 0xffffffffn
}

let seed = 20261225
const random = n => (seed = (seed * 1103515245 + 12345) % 2147483648) % n
const bytes = (length, limit = 256) => Uint8Array.from({ length }, () => random(limit))

// PalmDOC: any input, also damaged records (back references before the start, cut-off pairs),
// and records that expand past the first buffer.
for (let i = 0; i < 400; i++) {
  const data = bytes(random(6000), i % 2 ? 256 : 192)
  assert.deepEqual(decompressPalmDOC(data), originalPalmDOC(data))
}
assert.deepEqual(decompressPalmDOC(new Uint8Array()), new Uint8Array())

// HUFF bit reads at every offset, past the end too.
const stream = bytes(64)
for (let from = 0; from < 64 * 8 + 40; from++)
  assert.equal(read32Bits(stream, from), Number(originalRead32Bits(stream, from)), `bit ${from}`)

// HUFF/CDIC with one 8-bit code per dictionary entry; every fourth entry is compressed itself.
{
  const plain = Array.from({ length: 256 }, (_, i) => bytes(1 + i % 7))
  const huff = new Uint8Array(1024 + 256)
  // table1: found, code length 8, value 255 -> entry 255 - code
  for (let i = 0; i < 256; i++) huff.set([0, 0, 255, 0b1000_1000], i * 4)
  const nested = i => i % 4 === 0 && i > 0
  const entries = plain.map((value, i) => nested(i) ? Uint8Array.of(255 - 1, 255 - 2, 255 - 3) : value)
  const cdic = []
  let offset = 512
  for (const [i, value] of entries.entries()) {
    cdic[i * 2] = offset >> 8; cdic[i * 2 + 1] = offset & 255
    const head = value.length | (nested(i) ? 0 : 0x8000)
    cdic[offset] = head >> 8; cdic[offset + 1] = head & 255
    value.forEach((byte, j) => { cdic[offset + 2 + j] = byte })
    offset += 2 + value.length
  }
  const records = [huff.buffer, Uint8Array.from(cdic).buffer]
  const decompress = await huffcdic({ huffcdic: 0, numHuffcdic: 2 }, async i => records[i])
  const expected = i => nested(i) ? [...plain[1], ...plain[2], ...plain[3]] : [...plain[i]]
  for (let round = 0; round < 20; round++) {
    const symbols = bytes(random(4000))
    const text = Uint8Array.from([...symbols].flatMap(symbol => expected(255 - symbol)))
    assert.deepEqual(decompress(symbols), text)
  }
}

// ByteCollector against plain concatenation, from both ends.
{
  const collector = new ByteCollector(16)
  let all = []
  for (let i = 0; i < 300; i++) {
    const chunk = bytes(random(500))
    if (random(2)) { collector.append(chunk); all = [...all, ...chunk] }
    else { collector.prepend(chunk); all = [...chunk, ...all] }
  }
  assert.equal(collector.length, all.length)
  assert.deepEqual(collector.view(), Uint8Array.from(all))
  assert.deepEqual(collector.slice(1000, 5000), Uint8Array.from(all.slice(1000, 5000)))
  assert.deepEqual(collector.slice(all.length - 10, all.length + 10), Uint8Array.from(all.slice(-10)))
}
console.log('MOBI decoding matches the original')
