// Subtitles and sound, in a list at the side. The movie goes on beside it, so the choice can be seen and heard at
// once. The rules are those of Languages.kt on the TV: the viewer's language first, then English, then by name.
const OFF = 'off'
const names = new Intl.DisplayNames(['en'], { type: 'language', fallback: 'none' })

/** "en" for "eng", "EN" and "en-US". Null for what isn't a language. */
export function languageOf(code) {
  try {
    const language = new Intl.Locale(Intl.getCanonicalLocales(code)[0]).language
    return language !== 'und' && names.of(language) ? language : null
  } catch {
    return null
  }
}

/** The language in names like "Film.en.srt" or "Film.hin.sdh.srt". */
export function languageInName(file) {
  const code = file.match(/[._ -]([a-z]{2,3})(?:[._ -](?:sdh|cc|forced))?\.\w{3}$/i)?.[1]
  const language = code && languageOf(code)
  // Three letters are too often just a word, unless they have a short form.
  return language?.length === 2 ? language : null
}

export function rank(language, ours = languageOf(navigator.language)) {
  return language && language === ours ? 0 : language === 'en' ? 1 : 2
}

const nameOf = (language, label) => {
  const name = language ? names.of(language) : ''
  const more = label?.trim()
  return [name, more && more.toLowerCase() !== name?.toLowerCase() ? more : ''].filter(Boolean).join(' · ') || 'Unknown language'
}

// Words that light up as they are spoken, as in a song. Files only know when a whole line begins, so this goes at the pace
// people usually speak, or faster if the line is gone sooner. The rules are those of SpokenWords.kt on the phone.
const LETTERS_A_SECOND = 15
const AHEAD = 0.12 // seconds; eyes are a little ahead of ears
const wordsIn = globalThis.Intl?.Segmenter ? new Intl.Segmenter(undefined, { granularity: 'word' }) : null
const split = (text) => (wordsIn ? [...wordsIn.segment(text)].map(({ segment }) => segment) : text.split(/(?<=\s)/))

/** Puts every word into an element of its own, which knows when it is spoken. */
function spell(line, { startTime, endTime }) {
  const pace = Math.max(LETTERS_A_SECOND, line.textContent.length / Math.max(0.2, (endTime - startTime) * 0.9))
  const walker = document.createTreeWalker(line, NodeFilter.SHOW_TEXT)
  const texts = []
  while (walker.nextNode()) texts.push(walker.currentNode)
  let letters = 0
  for (const text of texts) {
    text.replaceWith(...split(text.data).map((word) => {
      const element = document.createElement('span')
      element.textContent = word
      element.spokenAt = startTime + letters / pace - AHEAD
      letters += word.length
      return element
    }))
  }
}

export class Languages {
  /**
   * `memory` has get(name) and keep(name, value). `chooseFile` opens the browser's own window for a file. We write
   * the subtitles into `lines` ourselves, as browsers put them at the edge of the screen instead of in the picture.
   */
  constructor(video, list, lines, memory, chooseFile) {
    Object.assign(this, { video, list, lines, memory, chooseFile })
    this.chosen = null
    this.hidden = false
    this.ownFile = false
    const later = () => queueMicrotask(() => this.found())
    for (const tracks of [video.textTracks, video.audioTracks]) tracks?.addEventListener?.('addtrack', later)
    // The small window shows only what the browser writes itself.
    for (const change of ['enterpictureinpicture', 'leavepictureinpicture', 'webkitpresentationmodechanged']) {
      video.addEventListener(change, () => this.show())
    }
  }

  get words() {
    return [...this.video.textTracks].filter((track) => ['subtitles', 'captions'].includes(track.kind) && !track.gone)
  }

  /** Only Safari lets a page choose the sound. */
  get sounds() {
    return [...(this.video.audioTracks ?? [])]
  }

  /** For a new movie, or none. */
  clear() {
    for (const element of this.video.querySelectorAll('track')) this.drop(element)
    this.chosen = null
    this.ownFile = false
    this.write()
  }

  drop(element) {
    element.track.gone = true
    element.track.mode = 'disabled'
    URL.revokeObjectURL(element.src)
    element.remove()
  }

  /** The movie turned out to have languages of its own. Begins with those chosen last time. */
  found() {
    const words = this.memory.get('words')
    if (!this.chosen && words && words !== OFF) this.chosen = this.words.find((track) => languageOf(track.language) === words) ?? null
    const sound = this.memory.get('sound')
    const wanted = sound && this.sounds.find((track) => languageOf(track.language) === sound)
    if (wanted && !wanted.enabled) this.hear(wanted)
    this.show()
  }

  /** `from` is "file" or "partner". Returns whether they are showing. */
  add(vtt, from, language) {
    for (const old of this.video.querySelectorAll(`track[data-from="${from}"]`)) {
      if (this.chosen === old.track) this.chosen = null
      this.drop(old)
    }
    const element = document.createElement('track')
    element.dataset.from = from
    element.kind = 'subtitles'
    element.label = from === 'file' ? 'Your file' : 'From your bunny'
    if (language) element.srclang = language
    element.src = URL.createObjectURL(new Blob([vtt], { type: 'text/vtt' }))
    this.video.append(element)
    // A file is chosen by choosing it. The partner's come by themselves, so they wait behind ours and behind "Off".
    const shows = from === 'file' || (!this.ownFile && this.memory.get('words') !== OFF)
    if (from === 'file') {
      this.ownFile = true
      this.memory.keep('words', language ?? '')
    }
    if (shows) this.chosen = element.track
    this.show()
    return shows
  }

  get isSmall() {
    return document.pictureInPictureElement === this.video || this.video.webkitPresentationMode === 'picture-in-picture'
  }

  show() {
    for (const track of this.video.textTracks) {
      const mode = track !== this.chosen ? 'disabled' : this.isSmall ? 'showing' : 'hidden' // hidden still tells us the lines
      if (track.mode !== mode) track.mode = mode
      track.oncuechange = track === this.chosen ? () => this.write() : null
    }
    this.write()
    this.draw()
  }

  write() {
    const cues = this.hidden || this.isSmall ? [] : [...(this.chosen?.activeCues ?? [])]
    const lights = this.lights
    this.lines.classList.toggle('lights', lights)
    this.lines.replaceChildren(...cues.map((cue) => {
      const line = document.createElement('p')
      line.dir = 'auto'
      line.append(cue.getCueAsHTML?.() ?? cue.text ?? '')
      if (lights) spell(line, cue)
      return line
    }))
    this.light()
  }

  get lights() {
    return this.memory.get('lights') === 'on'
  }

  /** Call this about ten times a second. */
  light() {
    if (!this.lights) return
    for (const word of this.lines.querySelectorAll('span')) word.classList.toggle('lit', this.video.currentTime >= word.spokenAt)
  }

  /** Out of the way for a moment. */
  hide(hidden) {
    if (this.hidden === hidden) return
    this.hidden = hidden
    this.write()
  }

  read(track) {
    this.chosen = track
    this.memory.keep('words', track ? languageOf(track.language) ?? '' : OFF)
    this.show()
  }

  hear(track) {
    for (const other of this.sounds) other.enabled = other === track
    this.memory.keep('sound', languageOf(track.language) ?? '')
    this.draw()
  }

  draw() {
    const parts = []
    const title = (words) => {
      const heading = document.createElement('h3')
      heading.textContent = words
      parts.push(heading)
    }
    const row = (words, on, choose) => {
      const button = document.createElement('button')
      button.type = 'button'
      button.textContent = words
      if (on !== null) button.setAttribute('aria-pressed', String(on))
      button.onclick = choose
      parts.push(button)
    }
    const sorted = (tracks) => tracks
      .map((track) => ({ track, language: languageOf(track.language) }))
      .map((one) => ({ ...one, name: nameOf(one.language, one.track.label) }))
      .sort((a, b) => rank(a.language) - rank(b.language) || a.name.localeCompare(b.name))
    title('Subtitles')
    row('Off', !this.chosen, () => this.read(null))
    for (const { track, name } of sorted(this.words)) row(name, track === this.chosen, () => this.read(track))
    row('Choose a file…', null, this.chooseFile)
    row('Light up words as they’re spoken', this.lights, () => {
      this.memory.keep('lights', this.lights ? '' : 'on')
      this.show()
    })
    if (this.sounds.length > 1) {
      title('Sound')
      for (const { track, name } of sorted(this.sounds)) row(name, track.enabled, () => this.hear(track))
    }
    const focused = [...this.list.children].indexOf(document.activeElement)
    this.list.replaceChildren(...parts)
    if (focused >= 0) this.list.children[focused]?.focus()
  }
}
