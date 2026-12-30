// Movies that the two of them want to go on with another day. The rules are the same on phone, TV and web.
import * as store from './store.js'

const MOST = 5
const SOON_LEFT = 30 // seconds; whoever left before that hadn't really begun
const SHORT = 600

export const isUnfinished = (position, duration) => position >= SOON_LEFT && duration - position >= (duration < SHORT ? 10 : 180)

const isSame = (a, b) => a.name === b.name && a.size === b.size

export class Places {
  constructor() {
    this.all = []
  }

  async open() {
    this.all = (await store.get('places').catch(() => null)) ?? []
    store.remove('place').catch(() => {}) // how it was kept before 0.1.7
  }

  /** Where to go on with this movie, in seconds, or 0. */
  of(file) {
    return this.all.find((place) => isSame(place, file))?.position ?? 0
  }

  get newest() {
    return this.all[0] ?? null
  }

  /** `handle` opens the same file again with one click, in browsers that have such a thing. */
  note(file, handle, position, duration) {
    const others = this.all.filter((place) => !isSame(place, file))
    const { name, size } = file
    if (!Number.isFinite(duration)) return
    this.keep(isUnfinished(position, duration) ? [{ name, size, handle, position, duration }, ...others] : others)
  }

  forget(place) {
    this.keep(this.all.filter((other) => !isSame(other, place)))
  }

  clear() {
    this.keep([])
  }

  keep(places) {
    this.all = places.slice(0, MOST)
    store.set('places', this.all).catch(() => {})
  }
}

/** "1 h 44 min left" */
export function leftOf({ position, duration }) {
  const minutes = Math.max(1, Math.round((duration - position) / 60))
  const hours = Math.floor(minutes / 60)
  return `${hours ? `${hours} h ` : ''}${minutes % 60 || !hours ? `${minutes % 60} min ` : ''}left`
}
