// Small pictures of the movie while someone chooses a place on the time bar. They come from a second, silent
// player on the same file, which is there only while it's needed: phones have few video decoders.
const EVERY = 10 // seconds from one picture to the next
const MOST_KEPT = 120
const WIDTH = 320
const REST_AFTER = 20_000

export class Previews {
  constructor(canvas) {
    this.canvas = canvas
    this.ink = canvas.getContext('2d')
    this.address = null
    this.kept = new Map()
    this.player = null
    this.wanted = null
    this.busy = false
    this.shown = null
    this.resting = 0
  }

  /** Another movie, or null for none. */
  open(address) {
    this.rest()
    this.kept.clear()
    this.shown = null
    this.address = address
  }

  /** Shows the picture nearest to `seconds` as soon as there is one. Until then there is none. */
  show(seconds, duration) {
    if (!this.address || !duration) return
    clearTimeout(this.resting)
    this.resting = setTimeout(() => this.rest(), REST_AFTER)
    this.wanted = Math.min(Math.round(seconds / EVERY) * EVERY, Math.max(0, Math.floor(duration - 1)))
    const picture = this.kept.get(this.wanted)
    if (picture) this.draw(picture)
    else {
      this.canvas.hidden = true
      this.fetch()
    }
  }

  draw(picture) {
    this.canvas.hidden = false
    if (this.shown === picture) return
    this.shown = picture
    this.canvas.width = picture.width
    this.canvas.height = picture.height
    this.ink.drawImage(picture, 0, 0)
  }

  /** One after the other. Places passed on the way are left out. */
  async fetch() {
    if (this.busy) return
    this.busy = true
    const { address } = this
    try {
      while (this.address === address && !this.kept.has(this.wanted)) {
        const place = this.wanted
        const picture = await this.take(place)
        if (this.address !== address) break
        this.kept.set(place, picture)
        if (this.kept.size > MOST_KEPT) this.kept.delete(this.kept.keys().next().value)
        if (this.wanted === place) this.draw(picture)
      }
    } catch {
      // Without a picture, the time alone has to do. The next try starts afresh.
      this.rest()
    }
    this.busy = false
  }

  async take(place) {
    return pictureAt((this.player ??= startPlayer(this.address)), place, WIDTH)
  }

  rest() {
    clearTimeout(this.resting)
    if (this.player) endPlayer(this.player)
    this.player = null
  }
}

/** A second, silent player on the same file. */
export function startPlayer(address) {
  const video = document.createElement('video')
  video.muted = true
  video.playsInline = true
  video.preload = 'auto'
  const ready = happens(video, 'loadeddata')
  video.src = address
  return { video, ready }
}

export function endPlayer({ video }) {
  video.removeAttribute('src')
  video.load()
}

/** The picture near `place`, in seconds. Without a height it keeps its shape. */
export async function pictureAt({ video, ready }, place, width, height) {
  await ready
  const there = happens(video, 'seeked')
  // The nearest complete picture is found much faster than the exact one.
  if (video.fastSeek) video.fastSeek(place)
  else video.currentTime = place
  await there
  if (video.readyState < 2) await happens(video, 'loadeddata')
  await painted(video)
  const picture = document.createElement('canvas')
  picture.width = width
  picture.height = height ?? Math.round((width * video.videoHeight) / video.videoWidth)
  picture.getContext('2d').drawImage(video, 0, 0, picture.width, picture.height)
  return picture
}

const happens = (video, what) => new Promise((resolve, reject) => {
  const tooLong = setTimeout(() => reject(new Error(`no ${what}`)), 5_000)
  const done = (result) => () => {
    clearTimeout(tooLong)
    result()
  }
  video.addEventListener(what, done(resolve), { once: true })
  video.addEventListener('error', done(reject), { once: true })
})

/** Safari says that it has arrived a moment before the new picture is there. */
const painted = (video) => new Promise((resolve) => {
  video.requestVideoFrameCallback?.(resolve)
  setTimeout(resolve, video.requestVideoFrameCallback ? 120 : 40)
})
