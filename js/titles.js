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
