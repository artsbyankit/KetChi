// Whether somebody speaks in a call, so the movie can get quieter. The rules are those of rust/core/src/talk.rs.
const LEAST = 0.06 // anything quieter is no voice
const SURE = 5 // so many of the last eight checks have to be loud, as a cough or a bang in the movie isn't a voice
const PAUSE = 8 // checks without a voice before the movie comes back

class Voice {
  last = []
  /** Whoever is already talking needs only one loud check to go on after a pause. */
  speaks(level, already) {
    const loud = level > LEAST
    this.last = [...this.last, loud].slice(-8)
    return loud && (already || this.last.filter(Boolean).length >= SURE)
  }
}

/** Asked about seven times a second with how loud both are, from 0 to 1. */
export class Talk {
  ours = new Voice()
  theirs = new Voice()
  stays = 0

  hear(ours, theirs) {
    const already = this.stays > 0
    const speaking = [this.ours.speaks(ours, already), this.theirs.speaks(theirs, already)] // both listen every time
    this.stays = speaking.includes(true) ? PAUSE : Math.max(0, this.stays - 1)
    return this.stays > 0
  }
}
