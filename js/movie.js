// The movie file: what it is, whether this browser can play it, and its subtitles.
const PART = 256 * 1024
const PARTS = 64
const SAME_LENGTH_MS = 2_000

/** The same for every exact copy, on phones and here. It reads 64 parts, spread over the whole file. */
export async function fingerprint(file, Fingerprint) {
  const hash = new Fingerprint(file.size)
  const last = Math.max(0, file.size - PART)
  for (let part = 0; part < PARTS; part++) {
    const from = Number((BigInt(last) * BigInt(part)) / BigInt(PARTS - 1))
    hash.add(new Uint8Array(await file.slice(from, from + PART).arrayBuffer()))
  }
  return hash.finish()
}

/** Length and size, or null if this browser can't play it. */
export function look(address) {
  return new Promise((resolve) => {
    const video = document.createElement('video')
    const done = (found) => {
      clearTimeout(tooLong)
      video.removeAttribute('src')
      video.load()
      resolve(found)
    }
    const tooLong = setTimeout(() => done(null), 15_000)
    video.preload = 'metadata'
    video.muted = true
    video.onloadedmetadata = () => {
      // Without a picture, only the sound of this file can be played here.
      const works = Number.isFinite(video.duration) && video.videoWidth > 0
      done(works ? { duration: Math.round(video.duration * 1000), height: video.videoHeight } : null)
    }
    video.onerror = () => done(null)
    video.src = address
  })
}

export function whyNot(name) {
  const mkv = /\.mkv$/i.test(name)
  return mkv
    ? "This browser can't play this MKV file. Look for the movie as MP4. On a laptop, Firefox or Chrome play many MKV files."
    : "This browser can't play this file. MP4 with H.264 and AAC works everywhere."
}

export function compare(ours, theirs) {
  if (!ours || !theirs) return null
  if (ours.fingerprint === theirs.fingerprint) return 'sameFile'
  const near = ours.duration && theirs.duration && Math.abs(ours.duration - theirs.duration) <= SAME_LENGTH_MS
  return near ? 'sameLength' : 'different'
}

/** Subtitles for the browser, which only knows WebVTT. Null if they are of another kind. */
export function toVtt(text, format) {
  const clean = text.replace(/^\uFEFF/, '').replace(/\r\n?/g, '\n')
  if (format === 'vtt') return clean.startsWith('WEBVTT') ? clean : null
  if (format !== 'srt') return null
  return `WEBVTT\n\n${clean.replace(/(\d\d:\d\d:\d\d),(\d{3})/g, '$1.$2')}`
}

/** Old subtitle files are often not in UTF-8. */
export function readText(bytes) {
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes)
  } catch {
    return new TextDecoder('windows-1252').decode(bytes)
  }
}
