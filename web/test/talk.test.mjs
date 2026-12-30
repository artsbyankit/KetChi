// node --test test/talk.test.mjs   The same checks as in rust/core/src/talk.rs.
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'

const load = (name) => import(`data:text/javascript,${encodeURIComponent(readFileSync(new URL(`../public/js/${name}.js`, import.meta.url), 'utf8'))}`)
const { Talk } = await load('talk')
const { noteFrom, Secrets } = await load('secrets')
const count = (talk, checks, ours, theirs) => Array.from({ length: checks }).filter(() => talk.hear(ours, theirs)).length

test('either voice counts, a cough or two noises do not', () => {
  assert.equal(count(new Talk(), 20, 0.3, 0), 16)
  assert.equal(count(new Talk(), 20, 0, 0.3), 16)
  const talk = new Talk()
  for (let again = 0; again < 10; again++) assert.deepEqual([count(talk, 3, 0.9, 0), count(talk, 5, 0, 0)], [0, 0])
  const two = new Talk()
  assert.deepEqual([count(two, 4, 0.3, 0), count(two, 4, 0, 0.3)], [0, 0])
  assert.equal(count(new Talk(), 50, NaN, 0), 0)
})

test('stays between words and ends after them', () => {
  const talk = new Talk()
  count(talk, 8, 0.3, 0)
  for (let again = 0; again < 50; again++) assert.deepEqual([count(talk, 4, 0, 0), count(talk, 6, 0.3, 0)], [4, 6])
  assert.equal(count(talk, 20, 0, 0), 7)
})

test('a secret opens at its place, in its movie, once', () => {
  const secrets = new Secrets(() => {})
  const letter = (more) => JSON.stringify({ at: 5_000, duration: 90_000, print: 'abc', words: 'psst', voice: '', ...more })
  secrets.receive(noteFrom('a', letter()))
  assert.equal(secrets.between(4_900, 5_000, 90_500, 'other').length, 1) // another copy, as long
  assert.equal(secrets.between(4_900, 5_000, 10_000, 'abc').length, 1) // the same file
  assert.equal(secrets.between(4_900, 5_000, 10_000, 'other').length, 0)
  assert.equal(secrets.between(5_000, 5_100, 90_000, 'abc').length, 0)
  assert.equal(secrets.take('theirs', 'a').words, 'psst')
  assert.equal(secrets.take('theirs', 'a'), null)
  for (const bad of ['{', letter({ words: ' ' }), letter({ at: 'x' }), letter({ words: 5 })]) assert.equal(noteFrom('b', bad), null)
  assert.equal(noteFrom('c', letter({ words: '', voice: '1200:123', sound: 'T2dn' })).voice, '1200:123')
})
