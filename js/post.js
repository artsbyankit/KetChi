// Letters to and from the partner, each brought once and in order. The rules are those of Post.kt in the
// Android app: a letter stays here until the partner's phone confirms it, so nothing is lost in between.
import { FOUND, HIDDEN, noteFrom, Secrets } from './secrets.js'
import * as store from './store.js'

const AGAIN_MS = 6_000
const GREET_AGAIN_MS = 5_000
const MOST_KNOWN = 300
const MOST_LINES = 2_000

const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const newId = () => crypto.getRandomValues(new Uint32Array(1))[0].toString(16).padStart(8, '0')

export class Post {
  /** `changed` is called when something new is in `lines`, or a letter has arrived. `keeps` is off in the demo. */
  constructor(core, changed, keeps = true) {
    this.core = core
    this.changed = changed
    this.keeps = keeps
    this.lines = []
    this.waiting = []
    this.known = []
    this.next = []
    this.receipts = []
    this.secrets = new Secrets((all) => this.keep('secrets', all))
    this.partnerKnows = false
    this.sentAt = 0
    this.greetedAt = -GREET_AGAIN_MS
    this.running = false
    this.wake = () => {}
  }

  async start() {
    if (this.keeps) {
      const kept = await Promise.all(['chat', 'waiting', 'known', 'next', 'partnerKnows', 'secrets'].map(store.get))
      this.lines = kept[0] ?? []
      this.waiting = kept[1] ?? []
      this.known = kept[2] ?? []
      this.next = kept[3] ?? []
      this.partnerKnows = kept[4] ?? false
      this.secrets.all = kept[5] ?? this.secrets.all
    }
    this.running = true
    this.changed()
    this.sendAll()
    this.receiveAll()
  }

  stop() {
    this.running = false
    this.wake()
  }

  keep(name, value) {
    // A full disk must not stop the conversation.
    if (this.keeps) store.set(name, value).catch(() => {})
  }

  get isWaiting() {
    return this.waiting.length > 0
  }

  say(text) {
    const id = this.send('say', text)
    this.addLine({ id, words: text, ours: true, at: Date.now() })
  }

  love(id, on) {
    this.setLoved(id, on)
    this.send('love', on ? 'on' : 'off', id)
  }

  /** For a later scene. `note` has at, duration, print and words. */
  hide(note) {
    this.secrets.hide({ ...note, id: this.send(HIDDEN, JSON.stringify({ ...note, voice: '' })) })
  }

  /** We have found one of theirs. From now on it is an ordinary message. */
  async found({ id }) {
    const note = this.secrets.take('theirs', id)
    if (!note) return
    if (note.voice && this.keeps) await store.set(`voice:${id}`, note.sound).catch(() => {})
    this.addLine({ id, words: note.words, ...(note.voice && { voice: note.voice }), ours: false, at: Date.now() }, true)
    this.send(FOUND, '', id)
  }

  /** Both of us see the list. */
  addNext(title) {
    this.keepNext([...this.next, { id: this.send('next', title), title, ours: true }])
  }

  /** Off the list, watched or not. */
  removeNext({ id, title }) {
    this.keepNext(this.next.filter((movie) => movie.id !== id))
    this.send('nextDone', title, id)
  }

  keepNext(movies) {
    this.next = movies.slice(-200)
    this.keep('next', this.next)
  }

  send(kind, text, about = '') {
    const letter = { id: newId(), kind, text, about }
    this.waiting.push(letter)
    this.keep('waiting', this.waiting)
    this.wake()
    return letter.id
  }

  /** `quietly` is for what the viewer has just seen anyway. */
  addLine(line, quietly = false) {
    this.lines.push(line)
    if (this.lines.length > MOST_LINES) this.lines.shift()
    this.keep('chat', this.lines)
    this.changed(quietly ? undefined : line)
  }

  setLoved(id, on) {
    const line = this.lines.find((line) => line.id === id)
    if (!line) return
    line.loved = on
    this.keep('chat', this.lines)
    this.changed()
  }

  /** For a new partner: these were meant for someone else. */
  async forget() {
    Object.assign(this, { waiting: [], known: [], next: [], receipts: [], partnerKnows: false })
    this.secrets.all = { theirs: [], ours: [] }
    if (this.keeps) await Promise.all(['waiting', 'known', 'next', 'partnerKnows', 'secrets'].map(store.remove))
  }

  async deleteLines() {
    this.lines = []
    if (this.keeps) {
      const voices = (await store.names()).filter((name) => String(name).startsWith('voice:'))
      await Promise.all(['chat', ...voices].map(store.remove))
    }
    this.changed()
  }

  /** Receipts first, then the oldest letter. One at a time, so they arrive in order. */
  nextToSend() {
    const now = performance.now()
    if (this.receipts.length) return { got: this.receipts.shift() }
    if (!this.partnerKnows && now - this.greetedAt > GREET_AGAIN_MS) {
      this.greetedAt = now
      return { hello: 1 }
    }
    if (!this.waiting.length || !this.partnerKnows || (this.sentAt && now - this.sentAt < AGAIN_MS)) return null
    this.sentAt = now
    return this.waiting[0]
  }

  get path() {
    return `/mail/${this.core.room()}/${this.core.clientId()}`
  }

  get reachable() {
    const { state, reach } = JSON.parse(this.core.state())
    return state === 'paired' && reach !== 'offline'
  }

  async sendAll() {
    while (this.running) {
      const letter = this.reachable ? this.nextToSend() : null
      if (!letter) {
        await new Promise((resolve) => {
          this.wake = resolve
          setTimeout(resolve, 400)
        })
        continue
      }
      try {
        await this.core.request('POST', this.path, JSON.stringify(letter))
      } catch {
        if (letter.got) this.receipts.unshift(letter.got)
        await wait(1_000)
      }
    }
  }

  async receiveAll() {
    let after = 0
    let path = ''
    while (this.running) {
      if (!this.reachable) {
        await wait(400)
        continue
      }
      if (this.path !== path) after = 0
      path = this.path
      try {
        const answer = await this.core.request('GET', `${path}/${after}`, '')
        for (const mail of JSON.parse(new TextDecoder().decode(answer))) {
          after = Math.max(after, mail.id)
          try {
            this.open(JSON.parse(mail.text))
          } catch {
            // From a newer KetChi, perhaps.
          }
        }
      } catch {
        await wait(1_000)
      }
    }
  }

  open(letter) {
    if (!this.partnerKnows) {
      this.partnerKnows = true
      this.keep('partnerKnows', true)
    }
    if ('hello' in letter) this.receipts.push('hello')
    else if ('got' in letter) this.delivered(letter.got)
    else this.read(letter)
    this.wake()
  }

  read({ id, kind, text = '', about = '' }) {
    if (typeof id !== 'string' || typeof kind !== 'string') return
    this.receipts.push(id)
    if (this.known.includes(id)) return
    this.known = [...this.known, id].slice(-MOST_KNOWN)
    this.keep('known', this.known)
    if (kind === 'say') this.addLine({ id, words: text, ours: false, at: Date.now() })
    // A browser can do neither, and their phone shouldn't wait for an answer for ever.
    if (kind === 'tvAsk') this.send('tvNo', text)
    if (kind === 'ahead') this.send('aheadNo', '', id)
    if (kind === 'love') this.setLoved(about, text === 'on')
    if (kind === 'voice') {
      this.keep(`voice:${id}`, text)
      this.addLine({ id, words: '', voice: about, ours: false, at: Date.now() })
    }
    if (kind === HIDDEN) {
      const note = noteFrom(id, text)
      if (note) this.secrets.receive(note)
    }
    if (kind === FOUND) {
      const note = this.secrets.take('ours', about)
      if (note) {
        this.addLine({ id: about, words: note.words, ours: true, at: Date.now() }, true)
        this.changed(null, { kind })
      }
    }
    if (kind === 'next') this.keepNext([...this.next.filter((movie) => movie.id !== id), { id, title: text, ours: false }])
    if (kind === 'nextDone') this.keepNext(this.next.filter((movie) => movie.id !== about))
    if (kind.startsWith('next')) this.changed(null, { kind, title: text })
  }

  delivered(id) {
    if (this.waiting[0]?.id !== id) return
    this.waiting.shift()
    this.sentAt = 0
    this.keep('waiting', this.waiting)
    this.changed()
  }
}

/** The sound of a voice message, as an address for <audio>. */
export const voiceAddress = async (id) => {
  const sound = await store.get(`voice:${id}`)
  return sound ? `data:audio/ogg;base64,${sound}` : null
}
