// A whole pretend phone for the test round: rust/link's `phone` example, and on top of it a partner who does
// what the page tells them in letters that begin with "!", and answers with letters that begin with "=".
import { spawn } from 'node:child_process'
import { createHash } from 'node:crypto'
import { mkdirSync, readFileSync } from 'node:fs'

const ME = '00000000-0000-4000-8000-00000000000f'
const JSON_TYPE = { 'Content-Type': 'application/json' }
export const nap = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

/** The recipe of `fingerprint` in rust/client/src/plan.rs. */
function fingerprint(file) {
  const all = readFileSync(file)
  const size = Buffer.alloc(8)
  size.writeBigUInt64LE(BigInt(all.length))
  const hash = createHash('sha256').update(size)
  const last = Math.max(0, all.length - 262144)
  for (let part = 0; part < 64; part++) {
    const from = Math.floor((last * part) / 63)
    hash.update(all.subarray(from, from + 262144))
  }
  return hash.digest('hex')
}

export class Phone {
  constructor(program, folder, film) {
    Object.assign(this, { program, folder, room: null, address: null, state: '', pictures: [], answers: ['no', 'yes'] })
    this.movie = { name: 'Film.mkv', fingerprint: fingerprint(film), duration: 90000, height: 540, audioTracks: 1 }
    this.inRoom = false
    this.snapshot = {}
    this.signals = []
    this.letters = []
    this.date = null
    mkdirSync(folder, { recursive: true })
    this.start()
    this.loop(() => this.readMail())
    this.loop(() => this.follow())
    this.loop(() => this.hear())
    this.loop(() => this.sayHere())
  }

  start() {
    this.process = spawn(this.program, [this.folder])
    this.process.stdout.on('data', (data) => {
      for (const line of String(data).split('\n').filter(Boolean)) this.changed(line)
    })
  }
  type(words) {
    this.process.stdin.write(`${words}\n`)
  }
  changed(line) {
    this.address = line.match(/address=(\S+)/)?.[1] ?? this.address
    this.room = line.match(/room=Some\("(\w+)"\)/)?.[1] ?? null
    this.code = line.match(/code: "(\w+)"/)?.[1] ?? this.code
    const pictures = line.match(/^Asked \{ pictures: "(.+?)"/)?.[1]
    if (!pictures) return
    this.pictures.push(pictures)
    setTimeout(() => this.type(this.answers.shift() ?? 'yes'), 700)
  }

  async loop(work) {
    for (;;) {
      if (!this.room || this.away) await nap(60)
      else await work().catch(() => nap(300))
    }
  }
  get base() {
    return `${this.address}/rooms/${this.room}/${ME}`
  }
  async ask(path, body) {
    const how = body === undefined ? {} : { method: 'POST', headers: JSON_TYPE, body: typeof body === 'string' ? body : JSON.stringify(body) }
    const answer = await fetch(path, { ...how, signal: AbortSignal.timeout(15_000) })
    if (!answer.ok) throw new Error(String(answer.status))
    return answer.text()
  }
  act = async (action) => {
    const answer = JSON.parse(await this.ask(this.base, action))
    if (answer) this.snapshot = answer
  }
  signal = (message) => this.ask(`${this.base}/signals`, message)
  write = (letter) => this.ask(`${this.address}/mail/${this.room}/${ME}`, letter)
  say = (text) => this.write({ id: Math.random().toString(16).slice(2, 10), kind: 'say', text, about: '' })

  async sayHere() {
    const body = { me: { zone: 'Europe/Paris', movie: this.movie }, date: this.date, watching: this.inRoom }
    this.date = null
    this.plan = JSON.parse(await this.ask(`${this.address}/plans/${this.room}/${ME}`, body))
    await nap(1_000)
  }
  async follow() {
    if (!this.inRoom) return nap(60)
    const news = JSON.parse(await this.ask(`${this.base}?since=${this.snapshot.seq ?? 0}`))
    if (this.inRoom) this.snapshot = news
  }
  async hear() {
    if (!this.inRoom) return nap(60)
    for (const { id, text } of JSON.parse(await this.ask(`${this.base}/signals/${this.heard ?? 0}`))) {
      this.heard = id
      const message = JSON.parse(text)
      this.signals.push(message)
      if (this.passesCalls && ['ring', 'accept', 'offer', 'answer', 'ice', 'end', 'camera', 'size', 'again'].includes(message.type)) await this.say(`~${text}`)
    }
  }
  async readMail() {
    const mail = JSON.parse(await this.ask(`${this.address}/mail/${this.room}/${ME}/${this.after ?? 0}`))
    for (const { id, text } of mail) {
      this.after = id
      const letter = JSON.parse(text)
      if (letter.hello) await this.write({ got: 'hello' })
      if (letter.hello || letter.got) continue
      await this.write({ got: letter.id })
      this.letters.push(letter)
      if (letter.kind === 'say' && letter.text[0] === '!') this.obey(letter.text.slice(1)).catch((error) => this.say(`=failed ${error.message}`))
    }
  }

  async where() {
    const { playing, position, at } = this.snapshot
    const { now } = JSON.parse(await this.ask(`${this.address}/time`))
    return { t: Date.now(), playing, position: position + (playing ? now - at : 0) }
  }

  async obey(text) {
    const [what, ...more] = text.split(' ')
    const rest = more.join(' ')
    const done = {
      join: async () => {
        this.inRoom = true
        this.snapshot = {}
        await this.act({ type: 'ready', duration: 90000, position: 0 })
      },
      leave: async () => {
        this.inRoom = false
        await this.act({ type: 'leave' })
      },
      play: async () => this.act({ type: 'state', playing: true, position: Math.round((await this.where()).position) }),
      pause: async () => this.act({ type: 'state', playing: false, position: Math.round((await this.where()).position) }),
      seek: () => this.act({ type: 'state', playing: this.snapshot.playing, position: Number(rest) }),
      act: () => this.act(JSON.parse(rest)),
      signal: () => this.signal(rest),
      letter: () => this.write(JSON.parse(rest)),
      date: async () => (this.date = Number(rest)),
      movie: async () => (this.movie = { ...this.movie, ...JSON.parse(rest) }),
      words: () => this.ask(`${this.base}/subtitles/srt`, rest.replaceAll('\\n', '\n')),
      calls: async () => (this.passesCalls = rest === 'on'),
      where: () => this.where(),
      room: async () => this.snapshot,
      plan: async () => this.plan,
      heard: async () => this.signals.splice(0),
      letters: async () => this.letters.filter(({ text }) => text[0] !== '!'),
      ourWords: async () => (await this.ask(`${this.base}/subtitles`)).slice(0, 200),
      die: async () => {
        setTimeout(async () => {
          this.away = true
          this.process.kill('SIGKILL')
          await nap(Number(rest) * 1000)
          Object.assign(this, { snapshot: {}, after: 0, heard: 0, address: null, room: null })
          this.start()
          while (!this.room) await nap(50)
          this.away = false
          if (this.inRoom) for (;;) if (await this.act({ type: 'ready', duration: 90000, position: 0 }).then(() => true, () => nap(300))) break
        }, 300)
      },
    }[what]
    await this.say(`=${JSON.stringify((await done()) ?? 'ok')}`)
  }
}
