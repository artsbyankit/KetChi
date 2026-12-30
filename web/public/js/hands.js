// Holding hands: both rest a finger on the movie, and see where the other one's is. When the two meet, a heart beats
// between them until one lets go. The rules and measures are those of HandsView.kt on the phone.
import { HEART, isStill } from './reactions.js'

const SEND_EVERY_MS = 60
const STILL_HERE_MS = 500
const GONE_MS = 2_500
/** Parts of the picture's height, for a picture that is about this much wider than high. */
const SHAPE = 2
const MEET = 0.2
const PART = 0.3 // a finger isn't quite still
const BEAT_LENGTH = 900
const BEAT = [70, 120, 90] // lub-dub

const part = (value) => Math.min(Math.max(value, 0), 1)
const bump = (at, middle) => Math.exp(-(((at - middle) / 60) ** 2))
const newHand = () => ({ on: false, x: 0, y: 0, shownX: 0, shownY: 0, light: 0 })

/** Whether two fingers hold each other. The same sum on both sides, so they meet on both or on neither. */
export const areTogether = (a, b, already) => a.on && b.on && Math.hypot((a.x - b.x) * SHAPE, a.y - b.y) < (already ? PART : MEET)

export class Hands {
  /** `picture` tells where the movie's picture is on the canvas. `tell(x, y, on)` sends our finger to the partner. */
  constructor(canvas, picture, tell) {
    Object.assign(this, { canvas, picture, tell, ours: newHand(), theirs: newHand(), heardAt: 0, sentAt: 0, metAt: 0, drawnAt: 0, drawing: false })
    this.ink = canvas.getContext('2d')
    this.heart = new Path2D(HEART)
  }

  get isHolding() {
    return this.ours.on
  }

  /** Our finger rests at this place of the canvas, or moves there. */
  hold(x, y) {
    const area = this.picture()
    if (!(area.width > 0 && area.height > 0)) return
    const { ours } = this
    const begins = !ours.on
    Object.assign(ours, { on: true, x: part((x - area.x) / area.width), y: part((y - area.y) / area.height) })
    if (begins) Object.assign(ours, { shownX: ours.x, shownY: ours.y })
    if (begins) this.sentAt = -Infinity
    this.say(SEND_EVERY_MS)
    this.begin()
  }

  letGo() {
    if (!this.ours.on) return
    this.ours.on = false
    this.tell(this.ours.x, this.ours.y, false)
    this.begin()
  }

  /** The partner's finger. */
  follow(x, y, on) {
    if (!Number.isFinite(x) || !Number.isFinite(y)) return
    const { theirs } = this
    ;[x, y] = [part(x), part(y)]
    if (on && !theirs.on && theirs.light < 0.05) Object.assign(theirs, { shownX: x, shownY: y })
    Object.assign(theirs, { on, x, y })
    this.heardAt = performance.now()
    this.begin()
  }

  clear() {
    this.letGo()
    Object.assign(this, { ours: newHand(), theirs: newHand() })
    this.beat(false)
  }

  say(every) {
    const now = performance.now()
    if (now - this.sentAt < every) return
    this.sentAt = now
    this.tell(this.ours.x, this.ours.y, true)
  }

  /** Android phones beat along. iPhones and computers have no such thing for web pages. */
  beat(on) {
    if (on === this.metAt > 0) return
    this.metAt = on ? performance.now() : 0
    clearInterval(this.beating)
    if (!on) return void navigator.vibrate?.(0)
    navigator.vibrate?.(BEAT)
    this.beating = setInterval(() => navigator.vibrate?.(BEAT), BEAT_LENGTH)
  }

  begin() {
    if (this.drawing) return
    this.drawing = true
    const sharp = Math.min(devicePixelRatio || 1, 2)
    this.canvas.width = this.canvas.clientWidth * sharp
    this.canvas.height = this.canvas.clientHeight * sharp
    this.sharp = sharp
    this.drawnAt = performance.now()
    requestAnimationFrame(() => this.draw())
  }

  draw() {
    const now = performance.now()
    const passed = Math.min(now - this.drawnAt, 50)
    this.drawnAt = now
    const { ours, theirs, ink, canvas } = this
    if (ours.on) this.say(STILL_HERE_MS) // also when it doesn't move
    if (theirs.on && now - this.heardAt > GONE_MS) theirs.on = false // their phone went away
    const soft = 1 - Math.exp(-passed / 60)
    for (const hand of [ours, theirs]) {
      hand.shownX += (hand.x - hand.shownX) * soft
      hand.shownY += (hand.y - hand.shownY) * soft
      hand.light += (Number(hand.on) - hand.light) * (1 - Math.exp(-passed / 120))
    }
    const [wide, high] = [canvas.clientWidth, canvas.clientHeight]
    ink.setTransform(1, 0, 0, 1, 0, 0)
    if (canvas.width !== Math.round(wide * this.sharp) || canvas.height !== Math.round(high * this.sharp)) {
      canvas.width = Math.round(wide * this.sharp) // the window was turned
      canvas.height = Math.round(high * this.sharp)
    }
    ink.clearRect(0, 0, canvas.width, canvas.height)
    if (!ours.on && !theirs.on && ours.light < 0.02 && theirs.light < 0.02) {
      this.beat(false)
      this.drawing = false
      return
    }
    this.beat(areTogether(ours, theirs, this.metAt > 0))
    ink.setTransform(this.sharp, 0, 0, this.sharp, 0, 0)
    const area = this.picture()
    const place = (hand) => [area.x + hand.shownX * area.width, area.y + hand.shownY * area.height]
    const [x, y] = place(ours)
    const [theirX, theirY] = place(theirs)
    this.glow(x, y, '124, 203, 245', ours.light)
    this.glow(theirX, theirY, '249, 184, 185', theirs.light)
    if (this.metAt) {
      const held = now - this.metAt
      const swell = isStill() ? 0 : bump(held % BEAT_LENGTH, 35) * 0.16 + bump(held % BEAT_LENGTH, 225) * 0.26
      const side = 30 * (1 + swell) * Math.min(1, held / 250)
      ink.save()
      ink.translate((x + theirX) / 2 - side, (y + theirY) / 2 - side)
      ink.scale(side / 12, side / 12)
      ink.fillStyle = '#7CCBF5'
      ink.fill(this.heart)
      ink.restore()
    } else if (theirs.on && !ours.on) this.words('Rest your finger on theirs to hold hands', theirX, theirY, wide)
    else if (ours.on && !theirs.on) this.words('Your bunny sees your finger', x, y, wide)
    requestAnimationFrame(() => this.draw())
  }

  glow(x, y, colour, light) {
    if (light < 0.02) return
    const { ink } = this
    const shade = ink.createRadialGradient(x, y, 0, x, y, 58)
    shade.addColorStop(0, `rgba(${colour}, ${0.9 * light})`)
    shade.addColorStop(0.45, `rgba(${colour}, ${0.45 * light})`)
    shade.addColorStop(1, `rgba(${colour}, 0)`)
    ink.fillStyle = shade
    ink.fillRect(x - 58, y - 58, 116, 116)
  }

  /** Above the finger, or it would hide them. */
  words(text, x, y, wide) {
    const { ink } = this
    ink.save()
    ink.font = '500 15px -apple-system, system-ui, sans-serif'
    ink.textAlign = 'center'
    ink.fillStyle = '#fff'
    ink.shadowColor = '#000a'
    ink.shadowBlur = 6 * this.sharp
    const half = ink.measureText(text).width / 2 + 12
    ink.fillText(text, wide > 2 * half ? Math.min(Math.max(x, half), wide - half) : wide / 2, y - 72 > 24 ? y - 72 : y + 84)
    ink.restore()
  }
}
