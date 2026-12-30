// The matcher of text-filter.js against the vectors shared with the editor's preview
// (TextRulesTest in core:model). Run from the repository root:
//   node reader/engine/src/test/js/text-rules.mjs
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { matchTextRules, resolveTextRules, TEXT_RULE_LIMITS } from '../../main/assets/reader/src/text-filter.js'

const { cases } = JSON.parse(readFileSync(new URL('../resources/text-rules.json', import.meta.url), 'utf8'))
const toPage = rule => ({ ...rule, filterMode: rule.paragraph ? 'paragraph' : 'text' })
const show = (rules, text) => {
  const lines = text.split('\n')
  const { groups, invalid } = matchTextRules(
    resolveTextRules(rules.filter(rule => rule.enabled !== false).map(toPage), s => s), lines, TEXT_RULE_LIMITS.matches)
  assert.deepEqual(invalid, [])
  for (const { index, hide, ranges } of groups) {
    let out = '', at = 0
    for (const [start, end, replacement] of ranges) {
      assert.ok(start >= at && end > start)
      out += lines[index].slice(at, start) + replacement
      at = end
    }
    out += lines[index].slice(at)
    lines[index] = hide || !out.trim() ? null : out
  }
  return lines.filter(line => line !== null).join('\n')
}
for (const { name, rules, text, expected } of cases) assert.equal(show(rules, text), expected, name)

// Rules that cannot be used are left out or reported, never thrown.
assert.deepEqual(resolveTextRules([null, {}, { pattern: '  ' }, { pattern: 'x'.repeat(501) }], s => s), [])
assert.equal(resolveTextRules(Array(200).fill({ pattern: 'x' }), s => s).length, TEXT_RULE_LIMITS.rules)
const broken = resolveTextRules([{ pattern: '(', regex: true }, { pattern: 'b' }], s => s)
assert.deepEqual(matchTextRules(broken, ['ab'], 10),
  { groups: [{ index: 0, hide: false, ranges: [[1, 2, '']] }], invalid: [0], limited: false })
assert.equal(matchTextRules(resolveTextRules([{ pattern: 'x' }], s => s), ['x'.repeat(50)], 10).limited, true)
// The worker gets the function's source, so it must work without this module around it.
const alone = new Function(`return ${matchTextRules}`)()
assert.equal(alone(broken, ['ab'], 10).groups.length, 1)

console.log(`text rules: ${cases.length} vectors match`)
