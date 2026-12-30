// node --test test/titles.test.mjs
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { test } from 'node:test'

const source = readFileSync(new URL('../public/js/titles.js', import.meta.url), 'utf8')
const { titleOf } = await import(`data:text/javascript,${encodeURIComponent(source)}`)

test('finds the title in long file names', () => {
  const names = {
    'The.Movie.2026.1080p.x264-Someone.mkv': 'The Movie', 'Blade Runner 2049 2017.mkv': 'Blade Runner 2049', '1917.mkv': '1917',
    'Eerie (2018) [1080p] [WEBRip] [5.1] [YTS.MX].mp4': 'Eerie', 'Up.mp4': 'Up', 'Little rabbit, big moon.mp4': 'Little rabbit, big moon',
    'My copy (1).mp4': 'My copy (1)', 'Heat_1995_BluRay.mkv': 'Heat',
  }
  assert.deepEqual(Object.keys(names).map(titleOf), Object.values(names))
})
