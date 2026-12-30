// node --test test/awake.test.mjs
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'

const source = readFileSync(new URL('../public/js/awake.js', import.meta.url), 'utf8')
const { Awake } = await import(`data:text/javascript,${encodeURIComponent(source)}`)
const MINUTE = 60_000

function viewer() {
  const it = { time: 0, slept: 0, watching: { playing: true, left: 200 * MINUTE, calling: false } }
  it.awake = new Awake(() => it.slept++, () => it.time)
  it.wait = (minutes) => {
    for (const end = it.time + minutes * MINUTE; it.time < end; it.time += 1000) it.awake.tick(it.watching)
    it.awake.tick(it.watching)
  }
  return it
}

test('asks after 90 minutes and pauses once, 90 seconds later', () => {
  const it = viewer()
  it.wait(89.9)
  assert.equal(it.awake.asks, false)
  it.wait(0.2)
  assert.equal(it.awake.asks, true)
  it.wait(1.3)
  assert.equal(it.slept, 0)
  it.wait(0.3)
  assert.deepEqual([it.slept, it.awake.asks], [1, false])
})

test('a sign answers, and the time starts again', () => {
  const it = viewer()
  it.wait(90.5)
  assert.equal(it.awake.sign(), true)
  assert.equal(it.awake.sign(), false)
  it.wait(89.9)
  assert.deepEqual([it.slept, it.awake.asks], [0, false])
})

test('never asks while paused, in a call or in the last ten minutes', () => {
  for (const change of [{ playing: false }, { calling: true }, { left: 9 * MINUTE }]) {
    const it = viewer()
    Object.assign(it.watching, change)
    it.wait(100)
    assert.deepEqual([it.slept, it.awake.asks], [0, false])
  }
})

test('a pause starts the time again, and takes the question away', () => {
  const it = viewer()
  it.wait(90.5)
  it.watching.playing = false
  it.wait(1)
  assert.equal(it.awake.asks, false)
  it.watching.playing = true
  it.wait(89)
  assert.equal(it.awake.asks, false)
})
