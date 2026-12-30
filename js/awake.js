// "Are you still watching?", for when one of the two falls asleep. Phone, TV and web follow the same rules:
// it asks after 90 minutes without a sign of the viewer, and gives up after 90 seconds without an answer.
const MINUTE = 60_000
const ASK_AFTER = 90 * MINUTE
const ANSWER_WITHIN = 90_000
const LAST_PART = 10 * MINUTE

export class Awake {
  /** `asleep` is called once when nobody answers. */
  constructor(asleep, now = () => performance.now()) {
    this.asleep = asleep
    this.now = now
    this.sign()
  }

  get asks() {
    return this.askedAt !== null
  }

  /** The viewer did something. Returns whether that answered the question. */
  sign() {
    const answered = this.askedAt !== undefined && this.asks
    this.lastSign = this.now()
    this.askedAt = null
    return answered
  }

  /** `left` is how much of the movie is left, in milliseconds. In a call the partner would notice. */
  tick({ playing, left, calling }) {
    if (!playing || calling) return this.sign()
    if (left < LAST_PART) {
      this.askedAt = null
      return
    }
    if (!this.asks) {
      if (this.now() - this.lastSign >= ASK_AFTER) this.askedAt = this.now()
    } else if (this.now() - this.askedAt >= ANSWER_WITHIN) {
      this.sign()
      this.asleep()
    }
  }
}
