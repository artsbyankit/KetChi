// Many files are called "The.Movie.2026.1080p.x264-Someone.mkv". The rules are those of Titles.kt on the phone.
/** Where a file's name stops being the movie's. */
const TECHNICAL = /[[(]|\b(\d{3,4}p|4k|uhd|web|web-?dl|web-?rip|blu-?ray|b[rd]rip|hd-?rip|dvd-?rip|dvd|hdtv|[xh] ?26[45]|hevc|avc|av1|10 ?bit|hdr\d*|remux|repack|aac.*|dts.*|ddp?\d.*)\b/gi

export function titleOf(file) {
  const name = file.replace(/\.[A-Za-z0-9]{2,4}$/, '')
  const count = (signs) => name.split(signs).length - 1
  const words = count(/[._]/) > count(' ') ? name.replace(/[._]/g, ' ') : name
  const end = [...words.matchAll(TECHNICAL)].find((found) => found.index > 0 && !found[0].startsWith('('))?.index ?? words.length
  // "Blade Runner 2049 2017" is from 2017, and a movie called "1917" has a title.
  const latest = new Date().getFullYear() + 1
  const year = [...words.matchAll(/\b(19|20)\d\d\b/g)].findLast((found) => found.index > 0 && found.index < end && Number(found[0]) <= latest)
  return words.slice(0, year?.index ?? end).replace(/^[ \-([.]+|[ \-([.]+$/g, '') || words
}

// The rules of Episode.kt on the phone, without lookbehind, which stops the whole page in Safari before 16.4.
// A file may hold more than one episode, but "S01E02 - 24 Hours" holds one.
const EPISODES = [
  /^(|.*?[^a-z0-9])s(\d{1,2})[ ._-]*e(\d{1,3})(?:(?:[ ._-]*e|-)(\d{1,3})(?=$|[ ._()[\]-]))?/i,
  /^(.*?)[ ._-]+(\d{1,2})x(\d{2,3})(?!\d)/i,
  /^(.*?)[ ._-]*season[ ._-]*(\d{1,2})\b.*?\bepisode[ ._-]*(\d{1,3})/i,
]
const YEARS = /(^|[^a-z0-9])((?:19|20)\d\d)(?![a-z0-9])/gi
const plain = (name) => name.toLowerCase().replace(/[^\p{L}\p{Nd}]/gu, '')

/** Null for a movie. `show` is for comparing, `named` is how the file writes it. */
export function episodeOf(file) {
  const found = EPISODES.map((pattern) => pattern.exec(file)).find(Boolean)
  if (!found) return null
  const named = found[1].replace(/[ ._-]+$/, '')
  const [season, first, second] = found.slice(2).map(Number)
  // "The.Show.2024." and "the show - " are the same show, but "1923" is a name.
  const name = plain(named.replace(YEARS, '$1'))
  const show = name || plain(named)
  const year = name ? Number([...named.matchAll(YEARS)].at(-1)?.[2]) || null : null
  return show ? { show, named, year, season, first, last: second > first && second <= first + 2 ? second : first } : null
}

/** A show may have been made twice. Only one of the names may tell the year. */
const sameShow = (a, b) => a.show === b.show && (!a.year || !b.year || a.year === b.year)

/** The very next one, or the first of the next season. We can't see whether this season has another. */
export const comesNext = (after, next) => sameShow(after, next) && (next.season === after.season
  ? next.first === after.last + 1
  : after.season > 0 && next.season === after.season + 1 && next.first === 1)

export const sameEpisode = (a, b) => sameShow(a, b) && a.season === b.season && a.first === b.first

export const episodeWords = ({ season, first }) => `season ${season}, episode ${first}`
