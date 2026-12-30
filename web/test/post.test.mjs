// node --test test/post.test.mjs
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'

const address = (source) => `data:text/javascript;base64,${Buffer.from(source).toString('base64')}`
const read = (name) => readFileSync(new URL(`../public/js/${name}.js`, import.meta.url), 'utf8')
const { Post } = await import(address(read('post').replace("'./secrets.js'", `'${address(read('secrets'))}'`)
  .replace("'./store.js'", `'${address('export const get = () => {}')}'`)))

test('says no, once, to what a browser cannot do', () => {
  const post = new Post({}, () => {}, false)
  const letters = [{ id: 'a1', kind: 'tvAsk', text: 'tv-id' }, { id: 'a2', kind: 'ahead', text: '{"name":"Film","size":5}' }]
  for (const letter of [...letters, ...letters]) post.open(letter)
  assert.deepEqual(post.waiting.map(({ kind, text, about }) => [kind, text, about]), [['tvNo', 'tv-id', ''], ['aheadNo', '', 'a2']])
  assert.deepEqual(post.receipts, ['a1', 'a2', 'a1', 'a2'])
})
