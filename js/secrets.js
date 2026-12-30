// Words or a voice that wait at a place in a movie until the partner gets there. The rules are those of SecretNotes.kt on
// the phone. A found one becomes an ordinary message on both sides. Nothing tells the viewer about it before its scene.
export const HIDDEN = 'secret'
export const FOUND = 'secretFound'
export const MOST_LETTERS = 300
const MOST = 200

/** A note from a letter, or null if we can't use it. */
export function noteFrom(id, text) {
  try {
    const { at, duration, print = '', words = '', voice = '', sound = '' } = JSON.parse(text)
    if (!Number.isFinite(at) || !Number.isFinite(duration) || typeof words !== 'string') return null
    const hasVoice = typeof sound === 'string' && sound !== '' && /^\d+:/.test(voice)
    if (!words.trim() && !hasVoice) return null
    return { id, at, duration, print: String(print), words: [...words].slice(0, MOST_LETTERS).join(''), voice: hasVoice ? voice : '', sound: hasVoice ? sound : '' }
  } catch {
    return null
  }
}

/** The same file, or another copy that is as long. */
const isIn = (note, duration, print) => (note.print && note.print === print) || Math.abs(note.duration - duration) < 1_000

export class Secrets {
  /** `keep(all)` saves them. */
  constructor(keep) {
    this.keep = keep
    this.all = { theirs: [], ours: [] }
  }

  change(theirs, ours) {
    this.all = { theirs, ours }
    this.keep(this.all)
  }

  receive(note) {
    if (this.all.theirs.length < MOST) this.change([...this.all.theirs, note], this.all.ours)
  }

  hide(note) {
    this.change(this.all.theirs, [...this.all.ours, note].slice(-MOST))
  }

  /** Those between two places of this movie, in order. Milliseconds. */
  between(from, to, duration, print) {
    return this.all.theirs.filter((note) => note.at > from && note.at <= to && isIn(note, duration, print)).sort((a, b) => a.at - b.at)
  }

  /** `whose` is "theirs" or "ours". Returns it once. */
  take(whose, id) {
    const note = this.all[whose].find((one) => one.id === id)
    if (!note) return null
    const rest = { ...this.all, [whose]: this.all[whose].filter((one) => one !== note) }
    this.change(rest.theirs, rest.ours)
    return note
  }
}
