// node reader/engine/src/test/js/page-run-segments.mjs
// pageRunSegments (text-page-layout.js) must split text exactly like the original foliate-js
// loop it replaced: word segments, with every CJK-containing word split into graphemes.
import assert from 'node:assert/strict'
import { pageRunSegments } from '../../main/assets/reader/src/text-page-layout.js'

const graphemes = new Intl.Segmenter(undefined, { granularity: 'grapheme' })
const words = new Intl.Segmenter(undefined, { granularity: 'word' })
const cjk = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}\p{Script=Hangul}]/u

const original = data => {
  const out = []
  for (const word of words.segment(data))
    for (const { segment } of cjk.test(word.segment) ? graphemes.segment(word.segment) : [word]) out.push(segment)
  return out
}

const samples = [
  '',
  '这是用于展示的示例文本。这是用于展示的示例文本，“引号”与《书名》——破折号……',
  '贾宝玉初试云雨情　刘姥姥一进荣国府',
  'Hello, world! It\'s 3.14 and e-mail: a@b.co — done.',
  '中文English混排123，数字4.5%以及emoji😀👍🏽和👨‍👩‍👧家庭。',
  '日本語のテキスト、カタカナ・ひらがなと漢字。ラーメン食べたい！',
  '한국어 문장입니다. 한국abc어 혼합 Hangul과 English.',
  '葛\u{E0100}城 異体字セレクタ 禰︀豆子',
  'क्षि हिन्दी पाठ और العربية النص',
  'é composed vs é decomposed, ﬁ ligature, 🇨🇳🇯🇵 flags',
  '   leading spaces\tand\ttabs\n新行\r\n结束',
]
// A long mixed text, close to a real chapter.
let long = ''
for (let i = 0; i < 200; i++) long += samples[1 + (i % (samples.length - 1))]
samples.push(long)

for (const data of samples) {
  const got = pageRunSegments(data, words, graphemes)
  assert.deepEqual(got, original(data), JSON.stringify(data.slice(0, 40)))
  assert.equal(got.join(''), data)
}
console.log(`All ${samples.length} page-run samples match`)
