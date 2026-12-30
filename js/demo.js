// A pretend partner, so that KetChi can be tried alone. It answers like the real connection in rust/src/lib.rs
// does, but nothing here leaves this page and nothing is kept.
const answers = ['Hiii bunny 🩵', 'I got popcorn and carrots 🥕', 'Look at the little rabbit!', 'Wait, go back a bit 😂', 'I love this part', 'Miss you, floppy ears']

export class DemoKetChi {
  constructor(event) {
    this.event = event
    this.link = { state: 'alone' }
    this.mail = []
    this.mailId = 0
    this.date = null
    this.said = 0
    this.leave()
  }

  state() {
    return JSON.stringify(this.link)
  }
  room() {
    return this.link.state === 'paired' ? 'DEMODEMO' : undefined
  }
  clientId() {
    return '00000000-0000-4000-8000-000000000001'
  }

  later(ms, what) {
    const link = this.link
    setTimeout(() => this.link === link && what(), ms)
  }

  join() {
    this.link = { state: 'looking' }
    this.later(1_600, () => {
      this.link = { state: 'awaitingYes', pictures: '🐰 🌙 🍿' }
      this.later(4_000, () => (this.link = { state: 'paired', reach: 'helper' }))
    })
  }
  cancel() {
    if (this.link.state !== 'paired') this.link = { state: 'alone' }
  }
  forget() {
    this.leave()
    this.link = { state: 'alone' }
  }
  wake() {}

  async request(method, path, body) {
    const answer = (value) => new TextEncoder().encode(JSON.stringify(value))
    if (path.startsWith('/plans')) {
      const { me: { movie }, date } = JSON.parse(body)
      if (date !== null) this.date = date || null
      return answer({ date: this.date, online: true, watching: false, partner: { zone: 'Europe/Paris', movie } })
    }
    if (path.startsWith('/mail') && method === 'POST') {
      this.receive(JSON.parse(body))
      return answer(null)
    }
    if (path.startsWith('/mail')) {
      await new Promise((resolve) => setTimeout(resolve, 250))
      return answer(this.mail.splice(0))
    }
    return answer([])
  }

  write(letter) {
    this.mail.push({ id: ++this.mailId, text: JSON.stringify(letter) })
  }

  receive(letter) {
    if (letter.hello) return this.write({ got: 'hello' })
    if (letter.got) return
    this.write({ got: letter.id })
    if (letter.kind === 'next') setTimeout(() => this.write({ id: `n${++this.said}`, kind: 'next', text: 'The one with the whale' }), 1_500)
    if (letter.kind !== 'say') return
    if (Math.random() < 0.4) setTimeout(() => this.write({ id: `l${++this.said}`, kind: 'love', text: 'on', about: letter.id }), 900)
    setTimeout(() => this.event('signal', '{"type":"typing"}'), 700)
    setTimeout(() => this.write({ id: `d${++this.said}`, kind: 'say', text: answers[this.said % answers.length] }), 2_200)
  }

  enter() {
    this.entered = performance.now()
    this.playing = false
    this.at = { position: 0, since: 0 }
  }
  /** Comes from the side and takes the hand, a little behind as a real one would be. */
  takeHand(x, y, on) {
    this.handAt ??= { x: x > 500 ? x - 320 : x + 320, y: Math.min(y + 160, 1_000), since: performance.now() }
    const from = this.handAt
    setTimeout(() => {
      const way = Math.min(1, Math.max(0, (performance.now() - from.since - 900) / 900))
      const [atX, atY] = [from.x + (x + 40 - from.x) * way, from.y + (y - from.y) * way]
      this.event('signal', JSON.stringify({ type: 'hand', x: Math.round(atX), y: Math.round(atY), on }))
    }, on ? 100 : 400)
    if (!on) this.handAt = null
  }
  leave() {
    this.entered = null
    this.playing = false
    this.pinned = null
    this.duration = null
  }
  opened(duration, position) {
    this.duration = duration
    // A little surprise for whoever tries it.
    const at = Math.round(Math.min(20_000, duration / 3))
    this.write({ id: `s${++this.said}`, kind: 'secret', text: JSON.stringify({ at, duration, print: '', words: 'Psst! I hid this here just for you 🩵', voice: '' }) })
    this.at = { position, since: performance.now() }
  }
  acted(playing, position) {
    this.playing = playing
    this.at = { position, since: performance.now() }
  }
  get partnerHere() {
    return this.entered !== null && performance.now() - this.entered > 1_500
  }

  tick(position) {
    const status = this.partnerHere ? 4 : 1
    if (this.duration === null) return [-1, -1, 1, status]
    const { since, position: from } = this.at
    const target = Math.min(this.duration, from + (this.playing ? performance.now() - since : 0))
    const far = Math.abs(position - target) > (this.playing ? 1_000 : 40)
    return [this.playing ? 1 : 0, far ? target : -1, 1, status]
  }

  snapshot() {
    if (this.entered === null) return undefined
    return JSON.stringify({ partnerHere: this.partnerHere, pinned: this.pinned, subtitles: null, partnerSaid: null, partnerAsks: false })
  }

  act(action) {
    const { type, text } = JSON.parse(action)
    if (type === 'pin') this.pinned = { text, mine: true }
    if (type === 'unpin') this.pinned = null
  }

  signal(text) {
    const { type, what, x, y, on } = JSON.parse(text)
    if (type === 'hand') this.takeHand(x, y, on)
    if (type === 'react') setTimeout(() => this.event('signal', JSON.stringify({ type: 'react', what })), 1_300)
    if (type === 'ring') setTimeout(() => this.event('signal', '{"type":"end"}'), 2_500)
  }
}
