// Feelings that float up for a moment. The movements are those of ReactionsView.kt in the Android app.
export const REACTIONS = {
  LOVE: { title: 'Love', says: 'Love you' },
  HAPPY: { title: 'Happy', sign: '😄', says: 'Yay!' },
  FUNNY: { title: 'Funny', sign: '😂', says: 'Haha!' },
  COOL: { title: 'Cool', sign: '😎', says: 'Nice!' },
  SAD: { title: 'Sad', sign: '😢', says: 'Aww…' },
  SCARY: { title: 'Scary', sign: '👻', says: 'Boo!' },
  BUBBLES: { title: 'Bubbles' },
}
export const HEART = 'M12 20.5c-1 0-8.8-5.2-8.8-11a4.9 4.9 0 0 1 8.8-3a4.9 4.9 0 0 1 8.8 3c0 5.8-7.8 11-8.8 11z'

const PIECE_MS = 2_400
const CALLOUT_MS = 2_200
const MOST_PIECES = 60
const SPRITE = 72

const random = (from, to) => from + Math.random() * (to - from)
const between = (value, least, most) => Math.min(Math.max(value, least), most)
const fade = (part) => between(Math.min(part / 0.15, (1 - part) / 0.35), 0, 1)
const system = matchMedia('(prefers-reduced-motion: reduce)')
export const isStill = () => system.matches || document.documentElement.dataset.motion === 'less'

export class Reactions {
  constructor(canvas) {
    this.canvas = canvas
    this.ink = canvas.getContext('2d')
    this.pieces = []
    this.callouts = []
    this.sprites = {}
    this.drawing = false
    new ResizeObserver(() => this.fit()).observe(canvas)
  }

  fit() {
    const sharp = Math.min(devicePixelRatio || 1, 2)
    this.width = this.canvas.clientWidth
    this.height = this.canvas.clientHeight
    this.canvas.width = this.width * sharp
    this.canvas.height = this.height * sharp
    this.ink.setTransform(sharp, 0, 0, sharp, 0, 0)
  }

  /** Drawn once and then only moved, which even an old phone does easily. */
  sprite(what) {
    if (this.sprites[what]) return this.sprites[what]
    const sprite = document.createElement('canvas')
    sprite.width = sprite.height = SPRITE * 2
    const ink = sprite.getContext('2d')
    ink.scale(2, 2)
    if (what === 'BUBBLES') {
      const middle = SPRITE / 2
      const circle = (x, y, radius) => {
        ink.beginPath()
        ink.arc(x, y, radius, 0, 2 * Math.PI)
      }
      circle(middle, middle, middle - 2)
      ink.fillStyle = 'rgba(147, 182, 231, .24)'
      ink.fill()
      ink.lineWidth = 3
      ink.strokeStyle = 'rgba(255, 255, 255, .75)'
      ink.stroke()
      circle(middle * 0.65, middle * 0.65, middle * 0.16)
      ink.fillStyle = 'rgba(255, 255, 255, .75)'
      ink.fill()
    } else if (what === 'LOVE') {
      ink.scale(SPRITE / 24, SPRITE / 24)
      ink.fillStyle = '#7CCBF5'
      ink.fill(new Path2D(HEART))
    } else {
      ink.font = `${SPRITE * 0.8}px sans-serif`
      ink.textAlign = 'center'
      ink.textBaseline = 'middle'
      ink.fillText(REACTIONS[what].sign, SPRITE / 2, SPRITE * 0.54)
    }
    return (this.sprites[what] = sprite)
  }

  /** `area` is where the partner's picture is, or null without one. Only a picture gets words. */
  play(what, area) {
    if (!REACTIONS[what] || !this.width || this.pieces.length > MOST_PIECES) return
    if (area) this.riseAround(what, area)
    else this.fanOut(what)
    if (!this.drawing) {
      this.drawing = true
      requestAnimationFrame(() => this.draw())
    }
  }

  /** Up from the middle of the bottom, and out to the far left and right like a fountain. */
  fanOut(what) {
    const bubbles = what === 'BUBBLES'
    const farthest = this.width / 2 - 28
    const now = performance.now()
    for (let index = 0; index < (bubbles ? 28 : 18); index++) {
      const far = 1 - Math.random() * Math.random() * 0.75
      this.pieces.push({
        what, x: this.width / 2 + random(-12, 12), y: this.height - 6,
        size: bubbles ? random(8, 26) : random(24, 42), rise: this.height * random(0.5, 1), sway: random(4, 12),
        turn: random(0, 2 * Math.PI), startsAt: now + index * 45, out: farthest * far * (index % 2 ? 1 : -1),
      })
    }
  }

  riseAround(what, area) {
    const bubbles = what === 'BUBBLES'
    const now = performance.now()
    for (let index = 0; index < (bubbles ? 14 : 8); index++) {
      // Mostly at the sides, so the face stays visible.
      const side = index % 2 ? random(0.7, 1) : random(0, 0.3)
      this.pieces.push({
        what, x: between(area.x + area.width * side, 24, this.width - 24),
        y: area.y + area.height * random(0.7, 1), size: bubbles ? random(8, 26) : random(24, 40),
        rise: area.height * random(0.7, 1.2), sway: random(6, 18), turn: random(0, 2 * Math.PI),
        startsAt: now + index * 90, out: 0,
      })
    }
    this.callOut(what, area.x + area.width / 2, area.y - 6)
  }

  callOut(what, x, y) {
    const words = REACTIONS[what].says
    if (!words) return
    const colour = what === 'LOVE' ? '#7CCBF5' : '#F9B8B9'
    x = between(x, 60, this.width - 60)
    this.callouts.push({ words, colour, x, y: Math.max(y, 40), startsAt: performance.now() + 150 })
  }

  clear() {
    this.pieces = []
    this.callouts = []
  }

  draw() {
    const now = performance.now()
    const { ink } = this
    this.pieces = this.pieces.filter((piece) => now - piece.startsAt < PIECE_MS)
    this.callouts = this.callouts.filter((callout) => now - callout.startsAt < CALLOUT_MS)
    ink.clearRect(0, 0, this.width, this.height)
    for (const piece of this.pieces) {
      const part = (now - piece.startsAt) / PIECE_MS
      if (part < 0) continue
      const moves = !isStill()
      const way = moves ? 1 - (1 - part) ** 2 : 0.4
      const sways = piece.out ? Math.min(1, part * 4) : 1
      const x = piece.x + piece.out * way + (moves ? Math.sin(piece.turn + part * 5) * piece.sway * sways : 0)
      // Those that fan out go to the side first and then up, so the middle of the picture stays free.
      const y = piece.y - piece.rise * (piece.out && moves ? part * (0.45 + 0.55 * part) : way)
      ink.globalAlpha = fade(part) * 0.92
      ink.drawImage(this.sprite(piece.what), x - piece.size / 2, y - piece.size / 2, piece.size, piece.size)
    }
    for (const callout of this.callouts) {
      const part = (now - callout.startsAt) / CALLOUT_MS
      if (part >= 0) this.drawCallout(callout, fade(part))
    }
    ink.globalAlpha = 1
    this.drawing = this.pieces.length + this.callouts.length > 0
    if (this.drawing) requestAnimationFrame(() => this.draw())
  }

  drawCallout({ words, colour, x, y }, alpha) {
    const { ink } = this
    ink.font = '600 15px -apple-system, system-ui, sans-serif'
    ink.textAlign = 'center'
    ink.textBaseline = 'middle'
    const half = ink.measureText(words).width / 2 + 14
    ink.globalAlpha = alpha * 0.92
    ink.fillStyle = colour
    ink.beginPath()
    ink.roundRect(x - half, y - 16, half * 2, 32, 16)
    ink.arc(x + half * 0.4, y + 18, 4, 0, 2 * Math.PI)
    ink.fill()
    ink.globalAlpha = alpha
    ink.fillStyle = '#262626'
    ink.fillText(words, x, y + 1)
  }
}
