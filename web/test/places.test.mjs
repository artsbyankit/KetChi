// node --test test/places.test.mjs
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'

const source = readFileSync(new URL('../public/js/places.js', import.meta.url), 'utf8')
  .replace(/import \* as store.*/, 'const store = { get: async () => null, set: async () => {}, remove: async () => {} }')
const { isUnfinished, leftOf, Places } = await import(`data:text/javascript,${encodeURIComponent(source)}`)

test('unfinished after 30 seconds, until 3 minutes before the end, or 10 seconds for short ones', () => {
  assert.deepEqual([[29, 6000], [30, 6000], [5820, 6000], [5821, 6000], [80, 90], [81, 90]].map((a) => isUnfinished(...a)), [false, true, true, false, true, false])
})

test('says how much is left', () => {
  assert.deepEqual([6240, 7200, 120, 20].map((duration) => leftOf({ position: 0, duration })), ['1 h 44 min left', '2 h left', '2 min left', '1 min left'])
})

test('keeps five, the newest first, and drops a movie that is over', () => {
  const places = new Places()
  const names = () => places.all.map(({ name }) => name).join('')
  for (const name of 'abcdefg') places.note({ name, size: 1 }, null, 100, 6000)
  places.note({ name: 'e', size: 1 }, null, 200, 6000)
  assert.deepEqual([names(), places.of({ name: 'e', size: 1 }), places.of({ name: 'e', size: 2 })], ['egfdc', 200, 0])
  places.note({ name: 'e', size: 1 }, null, 5990, 6000)
  assert.equal(names(), 'gfdc')
})
