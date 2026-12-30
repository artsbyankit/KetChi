// The screens of KetChi for the web. The connection and the rules for staying in step are in rust/.
import './safari.js' // before anything connects
import init, { KetChi, Fingerprint } from '../core/ketchi_web.js'
import { Awake } from './awake.js'
import { blackBars } from './bars.js'
import { Call } from './call.js'
import { calendarFile, countdown, describe, forField, isSoon, stillComing, suggestions } from './dates.js'
import { DemoKetChi } from './demo.js'
import { Hands } from './hands.js'
import { hearts } from './hearts.js'
import { languageInName, Languages } from './languages.js'
import { compare, fingerprint, look, readText, toVtt, whyNot } from './movie.js'
import { leftOf, Places } from './places.js'
import { Post, voiceAddress } from './post.js'
import { isStill, REACTIONS, Reactions } from './reactions.js'
import { Previews } from './previews.js'
import { colourSky } from './sky.js'
import * as store from './store.js'
import { comesNext, episodeOf, episodeWords, sameEpisode, titleOf } from './titles.js'

const $ = (id) => document.getElementById(id)
const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const video = $('video')
const reactions = new Reactions($('reactions'))

const CONNECTING = 0, WAITING = 1, OPENING = 2, DIFFERENT = 3, TOGETHER = 4, FULL = 5
const NOTES = {
  [CONNECTING]: 'Connecting…',
  [WAITING]: 'Just you for now. Your bunny can hop in any time.',
  [OPENING]: 'Your bunny is opening the movie…',
  [DIFFERENT]: 'You two have different movies',
  [FULL]: 'Two bunnies are already in',
}
const CHIPS = ['Wait for me 🥺', 'Pause a sec? 🐰', 'I’m here 🩵', 'I’ll hop right back 🏃', 'I’m on a call 📞']
const apple = /iPhone|iPad/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1)
const onHomeScreen = navigator.standalone === true || matchMedia('(display-mode: standalone)').matches

let core = null
let post = null
let call = null
let demo = false
let link = { state: 'alone' }
const places = new Places()
let movie = null // { file, handle, name, info }, and its address while it is open
let plan = null // what the partner's phone last told us
let newDate = null // chosen here, and not yet with the partner's phone; 0 removes it
let pairing = false
let watching = false
let status = CONNECTING
let room = null
let unread = false

// ---------- Small helpers

const { ketchiLook } = globalThis
$('look').value = ketchiLook.get('look')
$('look').onchange = () => ketchiLook.set('look', $('look').value)
$('motion').checked = ketchiLook.get('motion') === 'less'
$('motion').onchange = () => ketchiLook.set('motion', $('motion').checked ? 'less' : '')

const setText = (element, words) => element.textContent !== (words = hearts(words)) && (element.textContent = words)
const icon = (button, name) => button.querySelector('use').setAttribute('href', `#i-${name}`)
const clock = (seconds) => {
  const whole = Math.max(0, Math.floor(seconds || 0))
  const [h, m, s] = [Math.floor(whole / 3600), Math.floor(whole / 60) % 60, whole % 60]
  return `${h ? `${h}:${String(m).padStart(2, '0')}` : m}:${String(s).padStart(2, '0')}`
}

let toastEnds = 0
function toast(words) {
  const element = $('toast')
  element.hidden = true
  void element.offsetWidth // starts its movement again
  element.textContent = hearts(words)
  element.hidden = false
  clearTimeout(toastEnds)
  toastEnds = setTimeout(() => (element.hidden = true), 5_000)
}

// ---------- Starting, and the demo

function event(kind, content) {
  if (kind === 'save') store.set('link', content).catch(() => toast('This browser doesn’t let KetChi keep your connection.'))
  if (kind === 'signal') hear(content)
}

async function begin(asDemo) {
  if (watching) leaveMovie()
  post?.stop()
  demo = asDemo
  plan = newDate = null
  core = demo ? new DemoKetChi(event) : (real ??= new KetChi((await store.get('link')) ?? '', event))
  post = new Post(core, lettersChanged, !demo)
  await post.start()
  $('demo').hidden = !demo
  draw()
}
let real = null

/** Two pages with one key would push each other out of the connection. */
function onlyOnePage() {
  if (!navigator.locks) return Promise.resolve(true)
  return new Promise((resolve) => {
    navigator.locks.request('ketchi', { ifAvailable: true }, (lock) => {
      resolve(Boolean(lock))
      return lock ? new Promise(() => {}) : undefined
    })
  })
}

async function main() {
  try {
    if (!(await onlyOnePage())) return stopHere('KetChi is already open', 'Use the other tab or window, or close it and load this page again.')
    await Promise.all([init(), places.open()])
    await begin(false)
  } catch (error) {
    console.error(error)
    return stopHere('KetChi can’t start here', 'This browser may be too old, or in a private window that keeps nothing.')
  }
  const invited = readCode(location.hash)
  if (location.hash) history.replaceState(null, '', location.pathname)
  if (invited && link.state === 'alone') {
    openPairing()
    $('code').value = invited
    drawCode()
  }
  $('home').inert = false
  setInterval(draw, 300)
  setInterval(follow, 100)
  sayHere()
}

function stopHere(title, text) {
  setText($('title'), title)
  setText($('text'), text)
  for (const id of ['rowMovie', 'rowChat', 'go', 'tryDemo', 'openSettings']) $(id).hidden = true
}

// ---------- The first screen

const partnersMovie = () => plan?.partner?.movie ?? null

/** What the first screen says, and what its button does. */
function step() {
  if (link.state !== 'paired') {
    return ['Movie night for two bunnies', 'You both see it at the same second, however far apart your burrows are.', 'Connect with your bunny', openPairing]
  }
  const offline = link.reach === 'offline'
  const theirs = partnersMovie()
  if (nextUp && !movie) {
    return ['On to the next episode 🩵', `Your bunny goes on with ${titleOf(nextUp.named)}, ${episodeWords(nextUp)}. Choose it here too.`, `Choose episode ${nextUp.first}`, chooseNext]
  }
  if (!movie) {
    const text = theirs ? `Your bunny chose ${titleOf(theirs.name)}.` : 'Something to snuggle up with. You both see it at the same second.'
    return ['Pick a movie', text, 'Choose a movie', chooseMovie]
  }
  if (!movie.info) return ['One moment', 'KetChi sniffs at the movie, nose twitching.', 'Start watching', null]
  if (plan?.watching && !partnersMovie()) return ['Your bunny is waiting for you 🥺', CANNOT_SEND, 'Start watching', enterMovie]
  if (plan?.watching) return ['Movie time! 🐰', 'Your bunny is in the movie already. Go and snuggle up!', 'Hop in', enterMovie]
  if (offline || !plan?.online) {
    return ['Waiting for your bunny…', 'KetChi connects by itself as soon as your bunny opens it too.', 'Start watching', enterMovie]
  }
  const match = compare(movie.info, theirs)
  if (!match) return ['Your bunny is choosing', 'They don’t have the movie yet.', 'Start watching', enterMovie]
  if (match === 'different') return ['You two have different movies', `Your bunny chose ${titleOf(theirs.name)}.`, 'Start anyway', enterMovie]
  const date = movieDate()
  if (date && isSoon(date)) return ['You’re both ready, bunnies 🩵', `${countdown(date)} your movie date starts. Fluff the pillows!`, 'Start watching', enterMovie]
  return ['You’re both ready, bunnies 🩵', 'Start whenever you like. Your bunny can hop in any time.', 'Start watching', enterMovie]
}

function draw() {
  const before = link.reach
  link = JSON.parse(core.state())
  if (link.reach !== before) hurry() // the connection has just come or gone
  drawPairing()
  const paired = link.state === 'paired'
  const [title, text, button] = step()
  setText($('title'), title)
  setText($('text'), text)
  setText($('go'), button)
  $('go').disabled = !step()[3]
  $('tryDemo').hidden = paired || demo
  for (const row of ['rowMovie', 'rowDate', 'rowNext', 'rowChat']) $(row).hidden = !paired
  $('pill').hidden = !paired
  const online = link.reach !== 'offline' && plan?.online
  setText($('pill').lastElementChild, online ? 'Your bunny is here 🩵' : 'Your bunny hopped off for now')
  $('pill').firstElementChild.style.display = online ? 'none' : '' // the words have a heart of their own then
  setText($('movieName'), movie ? titleOf(movie.name) : 'Choose a file on this device')
  const place = demo ? null : places.newest
  $('carry').hidden = !paired || !place || (movie && movie.name === place.name && movie.file.size === place.size)
  if (place) setText($('carryWords'), `${titleOf(place.name)} · ${leftOf(place)}`)
  const date = movieDate()
  setText($('dateWords'), date ? `${describe(date, plan?.partner?.zone)} · ${countdown(date)}` : 'When do you two want to snuggle up?')
  const next = post.next.at(-1)
  const more = post.next.length - 1
  setText($('nextWords'), !next ? 'Movies you two want to watch' : more ? `${next.title} and ${more} more` : next.title)
  const last = post.lines.at(-1)
  setText($('lastWords'), last ? last.words || 'Voice message' : 'Little notes for your bunny, movie or not')
  $('homeDot').hidden = $('movieDot').hidden = !unread
  const through = link.reach === 'offline' ? 'Your bunny’s KetChi isn’t reachable right now.' : 'Connected through a helper, encrypted from end to end.'
  setText($('reach'), !paired ? 'Not connected with anyone yet.' : demo ? 'This is a demo. Nobody is connected.' : through)
  $('disconnect').hidden = !paired || demo
}

/** Tells the partner's phone every ten seconds that we are here, and hears how they are. */
async function sayHere() {
  for (;;) {
    soon = false
    const asked = core
    if (link.state === 'paired' && link.reach !== 'offline' && document.visibilityState === 'visible') {
      const { name, fingerprint, duration, height } = movie?.info ?? {}
      const ours = fingerprint ? { name, fingerprint, duration, height, audioTracks: null } : null
      const me = { zone: Intl.DateTimeFormat().resolvedOptions().timeZone, movie: ours, web: true }
      const date = newDate
      const body = JSON.stringify({ me, date, watching })
      try {
        const answer = await core.request('POST', `/plans/${core.room()}/${core.clientId()}`, body)
        if (asked === core) {
          plan = JSON.parse(new TextDecoder().decode(answer))
          if (newDate === date) newDate = null
        }
      } catch {
        if (asked === core && plan) plan = { ...plan, online: false, watching: false } // the date still counts
      }
    }
    // Often at first, so that a new partner is seen soon.
    if (!soon) await Promise.race([wait(plan?.online || link.reach === 'offline' ? 10_000 : 2_000), new Promise((resolve) => (endWait = resolve))])
  }
}
let soon = false
let endWait = () => {}
function hurry() {
  soon = true
  endWait()
}

// ---------- The next movie date, and the list of what to watch

const movieDate = () => stillComing(newDate ?? plan?.date)

function setDate(date) {
  newDate = date
  $('datePage').close()
  hurry()
  draw()
}

const row = (words, small, done) => {
  const button = document.createElement('button')
  button.type = 'button'
  button.className = 'row'
  const [span, b, detail] = ['span', 'b', 'small'].map((name) => document.createElement(name))
  b.textContent = words
  detail.textContent = small
  span.append(b, detail)
  button.append(span)
  button.onclick = done
  return button
}

$('rowDate').onclick = () => {
  const date = movieDate()
  const zone = plan?.partner?.zone
  setText($('dateText'), date ? describe(date, zone) : 'KetChi shows the time in both your burrows, even in different countries.')
  $('dateChoices').replaceChildren(...(date ? [] : suggestions().map(([name, at]) => row(name, describe(at, zone), () => setDate(at)))))
  $('dateField').min = forField(Date.now())
  $('dateField').value = date ? forField(date) : ''
  $('dateCalendar').hidden = $('dateRemove').hidden = !date
  $('datePage').showModal()
}
// Taken over with Done, as some browsers report every turn of the wheel.
$('datePage').onclose = () => {
  const date = new Date($('dateField').value).getTime()
  $('dateField').value = ''
  if (!date || (movieDate() && forField(movieDate()) === forField(date))) return
  if (date < Date.now()) return toast('That time has already passed.')
  setDate(date)
}
$('dateRemove').onclick = () => {
  $('dateField').value = ''
  setDate(0)
}
$('dateCalendar').onclick = () => {
  const link = document.createElement('a')
  const file = calendarFile(movieDate())
  link.href = URL.createObjectURL(file)
  link.download = file.name
  link.click()
  setTimeout(() => URL.revokeObjectURL(link.href), 60_000)
}

function drawNext() {
  setText($('nextText'), post.next.length ? 'You both see this list. Tap the heart when you’ve watched a movie.' : 'Collect movies to snuggle up with. You both see this list.')
  $('nextList').replaceChildren(...post.next.toReversed().map((movie) => {
    const item = document.createElement('li')
    const words = document.createElement('span')
    const from = document.createElement('small')
    from.textContent = movie.ours ? 'Your idea' : 'Your bunny’s idea'
    words.append(movie.title, from)
    const button = (name, label, says) => {
      const element = document.createElement('button')
      element.className = `icon${name === 'heart' ? ' love' : ''}`
      element.setAttribute('aria-label', `${label}: ${movie.title}`)
      element.title = label
      element.innerHTML = `<svg><use href="#i-${name}"/></svg>`
      element.onclick = () => {
        post.removeNext(movie)
        drawNext()
        draw()
        toast(says)
      }
      return element
    }
    item.append(words, button('heart', 'We watched it', `You two watched ${movie.title}. Nose boop! 🩵`), button('close', 'Take it off the list', 'Taken off your list'))
    return item
  }))
}
$('rowNext').onclick = () => {
  drawNext()
  $('nextPage').showModal()
}
$('nextForm').onsubmit = (event) => {
  event.preventDefault()
  const title = $('nextField').value.trim()
  $('nextField').value = ''
  if (!title) return
  post.addNext(title)
  drawNext()
  draw()
}

// ---------- Connecting

/** Finds the code in whatever was pasted: the code itself, a link, or the whole message. */
function readCode(text) {
  const tidy = text.replaceAll('%20', ' ').toUpperCase()
  const marked = tidy.match(/(?:CODE:?\s*|PAIR[/=]|^#?)([A-HJ-NP-Z2-9]{4}[\s-]?[A-HJ-NP-Z2-9]{4})(?![A-Z0-9])/)
  return marked ? marked[1].replace(/[\s-]/g, '') : null
}

function openPairing() {
  pairing = true
  $('code').value = ''
  drawCode()
  $('codeNote').textContent = ''
  drawPairing()
  if (!apple) $('code').focus()
}

function closePairing() {
  if (link.state !== 'paired') core.cancel()
  pairing = false
  $('pair').hidden = true
}

const FAILED = {
  notFound: 'KetChi couldn’t find that code. Your bunny has to keep the page with the code open.',
  refused: 'Your bunny tapped No.',
  lost: 'The connection was lost. Please try again.',
}

function drawPairing() {
  if (pairing && link.state === 'paired') {
    pairing = false
    toast('Two bunnies, one burrow! You’re connected 🩵')
    navigator.storage?.persist?.()
    hurry()
  }
  $('pair').hidden = !pairing
  $('home').hidden = pairing
  if (!pairing) return
  const { state, pictures = '', reason } = link
  const [title, text] = {
    alone: ['Type in the code', 'On their phone, your bunny taps Show my code. Paste the code or the whole message they sent you.'],
    looking: ['Looking for your bunny', 'Ears up! This can take half a minute.'],
    awaitingYes: ['Found them! 🐰', 'Your bunny should see the same three pictures. If they do, they tap Yes. If not, go back.'],
    failed: ['That didn’t work', FAILED[reason]],
  }[state] ?? ['', '']
  setText($('pairTitle'), title)
  setText($('pairText'), text)
  setText($('pictures'), pictures)
  $('codeForm').hidden = state !== 'alone'
  $('looking').hidden = state !== 'looking' && state !== 'awaitingYes'
  $('pairAgain').hidden = state !== 'failed'
  $('homeScreen').hidden = state !== 'alone' || !apple || onHomeScreen || demo
}

/** Eight boxes, and still a whole message can be pasted. */
$('code').oninput = () => {
  const typed = $('code').value
  const letters = typed.toUpperCase().replace(/[^A-Z0-9]/g, '')
  $('code').value = letters.length <= 8 ? letters : readCode(typed) ?? letters.slice(0, 8)
  drawCode()
}
function drawCode() {
  const { value } = $('code')
  document.querySelectorAll('#codeBoxes i').forEach((box, index) => {
    setText(box, value[index] ?? '')
    box.classList.toggle('here', index === Math.min(value.length, 7))
  })
}

$('codeForm').onsubmit = (event) => {
  event.preventDefault()
  const code = readCode($('code').value)
  if (!code && !demo) return setText($('codeNote'), 'A code has 8 letters and numbers.')
  $('code').blur()
  core.join(code ?? '')
  draw()
}
$('pairBack').onclick = closePairing
$('pairAgain').onclick = () => {
  core.cancel()
  draw()
}

// ---------- Choosing a movie

async function chooseMovie() {
  carryingOn = null
  nextUp = null
  if (demo) return useSample()
  const picked = await pickWithHandle()
  if (picked) return useMovie(await picked.getFile(), picked)
  if (picked === undefined) $('movieFile').click()
}

/** Null if nothing was chosen, undefined where the browser has no handles, which open a file again another day. */
async function pickWithHandle() {
  if (!globalThis.showOpenFilePicker) return undefined
  const types = [{ description: 'Movies', accept: { 'video/*': ['.mp4', '.m4v', '.mov', '.mkv', '.webm'] } }]
  try {
    return (await showOpenFilePicker({ types }))[0]
  } catch (error) {
    return error.name === 'AbortError' ? null : undefined
  }
}

let carryingOn = null // the place whose file we are asking for
$('carryOn').onclick = async () => {
  const place = places.newest
  if (!place) return
  nextUp = null
  if (place.handle) {
    try {
      const allowed = (await place.handle.requestPermission?.({ mode: 'read' })) ?? 'granted'
      if (allowed !== 'granted') return
      await useMovie(await place.handle.getFile(), place.handle)
      if (movie?.info) enterMovie()
    } catch {
      places.forget(place) // moved or deleted; the next one may still be there
      draw()
      toast(`${titleOf(place.name)} isn’t where it was any more.`)
    }
    return
  }
  toast(`Choose ${place.name} again. KetChi goes on where you stopped.`)
  carryingOn = place
  $('movieFile').click()
}

$('carryOff').onclick = () => {
  places.clear()
  draw()
}

async function useSample() {
  const answer = await fetch('demo/sample.mp4')
  await useMovie(new File([await answer.blob()], 'Little rabbit, big moon.mp4', { type: 'video/mp4' }))
}

$('movieFile').onchange = () => {
  const [file] = $('movieFile').files
  $('movieFile').value = ''
  if (file) takeFile(file)
}
async function takeFile(file) {
  if (nextUp) return goOnWith(file)
  const place = carryingOn
  carryingOn = null
  await useMovie(file)
  if (!place || !movie?.info) return
  if (file.size === place.size && Math.abs(movie.info.duration / 1000 - place.duration) < 2) {
    if (file.name !== place.name) places.note(file, null, place.position, place.duration) // only its name has changed
    enterMovie()
  } else toast(`That isn’t the same file as ${place.name}, so it starts from the beginning.`)
}

async function lookAt(file) {
  const address = URL.createObjectURL(file)
  const details = await look(address)
  URL.revokeObjectURL(address)
  return details
}

async function useMovie(file, handle = null) {
  const chosen = (movie = { file, handle, name: file.name, info: null })
  draw()
  const details = await lookAt(file)
  if (movie !== chosen) return
  if (!details) {
    movie = null
    draw()
    return toast(whyNot(file.name))
  }
  try {
    chosen.info = { name: file.name.slice(0, 200), fingerprint: await fingerprint(file, Fingerprint), ...details }
  } catch {
    if (movie === chosen) movie = null
    toast('KetChi can’t read this file. Please choose it again.')
  }
  hurry()
  draw()
}

// ---------- The next episode. A page can't open it by itself, so somebody has to choose the file.

let nextUp = null // the episode whose file we are asking for
let goingOn = false
let comingAlong = false
const NEXT_AFTER_MS = 800

async function chooseNext() {
  carryingOn = null
  const picked = await pickWithHandle()
  if (picked) return goOnWith(await picked.getFile(), picked)
  if (picked === undefined) $('movieFile').click()
}

async function goOnWith(file, handle = null) {
  const wanted = nextUp
  if (!wanted || goingOn) return
  const chosen = episodeOf(file.name)
  // Another one would tell them what they haven't seen yet. An iPhone may have given the file a name that says nothing.
  const fits = !chosen || sameEpisode(chosen, wanted) || (wanted.after && comesNext(wanted.after, chosen))
  if (!fits) return toast(`That’s ${titleOf(file.name)}. Next is ${episodeWords(wanted)}.`)
  goingOn = true
  try {
    const ending = call
    if (!(await lookAt(file))) return toast(whyNot(file.name))
    // The partner may have gone on in the meantime. Then we only follow.
    const leading = watching && nextUp === wanted
    if (leading) {
      if (room?.partnerHere) {
        const name = chosen ? file.name : `${wanted.named} S${wanted.season}E${wanted.first}`
        core.signal(JSON.stringify({ type: 'next', name }))
        await wait(NEXT_AFTER_MS) // the word has to go out before this visit ends
      }
      if (!watching || call !== ending) return
      leaveMovie()
    } else if (watching) return
    await useMovie(file, handle)
    if (movie?.file !== file || !movie.info || watching) return
    enterMovie(wanted)
    // The other one may still stand at the end of the last episode, and nobody wants to begin there.
    leads = leading
  } finally {
    goingOn = false
  }
}

/** The other one goes on. Their room must not hear from us where the last episode ended, so we leave it. */
async function comeAlong(name) {
  const next = episodeOf(String(name))
  if (!next || !watching || comingAlong) return
  core.signal('{"type":"coming"}')
  // We may have tapped ourselves, just before.
  if ((episode && sameEpisode(episode, next)) || (goingOn && nextUp && sameEpisode(nextUp, next))) return
  comingAlong = true
  const ending = call
  await wait(NEXT_AFTER_MS) // the word has to go out before this visit ends
  comingAlong = false
  if (!watching || call !== ending) return
  leaveMovie()
  movie = null
  nextUp = next
  closeChat()
  draw()
  toast('On to the next episode 🩵')
}

// ---------- In the movie

let opened = false
let startsAt = 0
let startsOver = false
let episode = null // what we are watching, if it is one
let counted = false
let seekStarted = 0
let seekTakes = 0
let subtitlesSeen = null
let saidSeen = null
let asksForMovie = false
const CANNOT_SEND = 'Your bunny doesn’t have this movie. A browser can’t send it, so they need the file too.'

/** `next`: the episode we go on with. Its file may have a name that doesn't tell. */
function enterMovie(next = null) {
  watching = true
  startsOver = Boolean(next)
  comingAlong = false
  nextUp = null
  episode = demo ? null : episodeOf(movie.name) ?? next
  opened = counted = together = false
  sleepNote = null
  inStep = leads = playingNow = asksForMovie = false
  bars = null
  goneNote = startsAt = secretsFrom = differsSince = 0
  awake.sign()
  status = CONNECTING
  room = null
  subtitlesSeen = saidSeen = null
  document.body.classList.add('watching')
  document.body.classList.remove('calm')
  $('movie').hidden = false
  $('home').inert = true
  core.enter()
  call = new Call((text) => core.signal(text), iceServers, { changed: drawCall, problem: toast, theirs: showTheirs, ours: showOurs, talking: makeRoom })
  movie.address = URL.createObjectURL(movie.file)
  video.src = movie.address
  previews.open(movie.address)
  // Browsers let a movie with sound start by itself only after a tap has started it once.
  run(true).then(() => {
    if (playingNow) return
    run(false)
    video.currentTime = startsAt // a few pictures have gone by
  }, () => {})
  stayAwake()
  showControls()
  hurry()
}

function leaveMovie() {
  keepPlace()
  call?.end()
  call = null
  core.leave()
  watching = false
  nextUp = null
  languages.clear()
  showLanguages(false)
  video.pause()
  video.removeAttribute('src')
  video.load()
  reactions.clear()
  hands.clear()
  closeSecret()
  secretsDue = []
  previews.open(null)
  if (movie) URL.revokeObjectURL(movie.address)
  hidePreview()
  stopCount()
  if (document.fullscreenElement) document.exitFullscreen()
  document.body.classList.remove('watching', 'calm', 'ended')
  $('movie').hidden = true
  $('home').inert = false
  screenLock?.release().catch(() => {})
  screenLock = null
  hurry()
  draw()
}
$('leave').onclick = leaveMovie

video.onloadedmetadata = () => {
  if (!watching) return
  startsAt = demo || startsOver ? 0 : places.of(movie.file)
  if (startsAt) video.currentTime = startsAt
  opened = true
  core.opened(Math.round(video.duration * 1000), Math.round(startsAt * 1000))
  setTimeout(() => watching && lookForBars(), 1_500) // after the movie itself has what it needs
}
video.onerror = () => {
  if (!watching || !video.getAttribute('src')) return
  leaveMovie()
  movie = null
  toast('The movie can’t be read any more. Please choose it again.')
}
video.onseeking = () => (seekStarted = performance.now())
video.onseeked = () => (seekTakes = Math.min(performance.now() - seekStarted, 3_000))

function keepPlace() {
  if (!demo && watching && opened && movie) places.note(movie.file, movie.handle, video.ended ? video.duration : video.currentTime, video.duration)
}
setInterval(() => playingNow && keepPlace(), 30_000) // for the day the battery dies in the middle

let playingNow = false // for both, as the partner's phone sees it

/** Ten times a second: does what the party says. */
function follow() {
  if (!watching || comingAlong) return
  const position = Math.round(video.currentTime * 1000)
  const loading = video.seeking || video.readyState < 3
  const [playing, seek, speed, now] = core.tick(position, loading)
  status = now
  if (status === WAITING) leads = true
  if (opened && status === TOGETHER && inStep) {
    if (playing >= 0) playingNow = playing === 1
    if (playing === 1 && video.paused && !video.ended && !unlockAsked) {
      run(true).catch((error) => {
        if (error.name === 'NotAllowedError') unlockAsked = true
      })
    }
    if (playing === 0 && !video.paused) run(false)
    // While it jumps the partner goes on, so aim a little further.
    if (seek >= 0 && !video.seeking) video.currentTime = (seek + (playing === 1 ? seekTakes : 0)) / 1000
    if (video.playbackRate !== speed) video.playbackRate = speed
  } else if (opened && status === TOGETHER) meet(position)
  else {
    // Alone, the movie simply goes on. When they are back, they join where it is by then.
    // Whoever plays on alone knows best where the movie is, even if the partner's phone starts afresh meanwhile.
    if (inStep) leads = playingNow
    if (inStep && playingNow) partnerIsGone()
    inStep = false
    if (video.playbackRate !== 1) video.playbackRate = 1
  }
  readRoom()
  if (status === TOGETHER) together = true
  const left = (video.duration - video.currentTime) * 1000
  awake.tick({ playing: playingNow && !video.paused && !video.ended, left, calling: call?.state === 'on' })
  call?.follow(room?.partnerHere ?? false)
  lookForSecrets(position)
  languages.light()
  drawPlayer(position)
}
let inStep = false // following the room, as both are there
/** We were in the movie before the partner came. Then we say where it is, once. Whoever finds the other there only follows. */
let leads = false
function meet(position) {
  inStep = true
  goneNote = 0
  if (leads) core.acted(playingNow, position)
  leads = false
  toast('Snuggled up together 🩵')
}

let goneNote = 0 // until when we say so
const GONE = 'Your bunny hopped off. The movie goes on, and they can hop back in any time.'
const partnerIsGone = () => (goneNote = Date.now() + 10_000)
let unlockAsked = false
$('unlock').onclick = () => {
  unlockAsked = false
  run(true).catch(() => (unlockAsked = true))
}

function readRoom() {
  const news = core.snapshot()
  if (!news) return
  room = JSON.parse(news)
  if (room.partnerSaid && room.partnerSaid.id !== saidSeen) {
    // From a KetChi before 0.1.5, which knows no letters.
    saidSeen = room.partnerSaid.id
    post.addLine({ id: `said${saidSeen}`, words: room.partnerSaid.text, ours: false, at: Date.now() })
  }
  asksForMovie = room.partnerAsks && room.partnerDuration === null
  if (room.subtitles && room.subtitles.version !== subtitlesSeen) {
    subtitlesSeen = room.subtitles.version
    fetchSubtitles(room.subtitles.format)
  }
}

// ---------- Fallen asleep, and the end

const awake = new Awake(() => {
  const at = Math.round(video.currentTime * 1000)
  act(false, video.currentTime)
  core.signal(JSON.stringify({ type: 'asleep', at }))
  sleepNote = { words: `Sleepy bunny? Paused at ${clock(at / 1000)}, so you don’t miss anything.`, since: Date.now(), paused: false }
})
let sleepNote = null

/** Stays until the movie goes on. The partner's message may come a moment before the pause itself. */
function sleepWords() {
  if (!sleepNote) return ''
  if (!playingNow) sleepNote.paused = true
  else if (sleepNote.paused || Date.now() - sleepNote.since > 10_000) sleepNote = null
  return sleepNote?.words ?? ''
}

function partnerSleeps(at) {
  if (!Number.isFinite(at)) return
  const place = clock(Math.min(at / 1000, video.duration || 0))
  sleepNote = { words: `Your bunny may have fallen asleep 💤 Paused at ${place}.`, since: Date.now(), paused: false }
}

// Every sign of the viewer counts. A tap on the question is answered by its own click, so that nothing below gets it.
$('still').onclick = () => {
  awake.sign()
  $('still').hidden = true
}
document.addEventListener('pointerdown', (event) => $('still').contains(event.target) || awake.sign(), true)
document.addEventListener('pointermove', (event) => {
  if (event.pointerType === 'mouse' && (event.movementX || event.movementY)) awake.sign()
}, true)
document.addEventListener('keydown', (event) => {
  if (!awake.sign()) return
  event.preventDefault()
  event.stopImmediatePropagation()
}, true)

let together = false // for a moment at least
/** Only here: the two screens may have different shapes. */
const SIZES = ['Fit', 'Fill', 'Crop', 'Stretch']
let size = Math.max(0, SIZES.indexOf(ketchiLook.get('picture')))
// Upright, a phone has no button for it, so it always shows the whole picture there.
const upright = matchMedia('(max-width: 480px)')
let bars = null // black ones that are part of the film itself
let pictureArea = { x: 0, y: 0, width: 0, height: 0 }

$('size').onclick = () => {
  size = (size + 1) % SIZES.length
  ketchiLook.keep('picture', SIZES[size])
  placePicture()
  toast(SIZES[size])
}

async function lookForBars() {
  const looked = movie
  const found = await blackBars(looked.address, video.duration)
  if (watching && movie === looked) bars = found
}

/** Crop takes the whole height, and cuts off the film's own bars too. Below the picture, the subtitles get the black part if they fit. */
function placePicture() {
  if (!video.videoWidth) return
  const { offsetTop, offsetHeight: high, offsetWidth: wide } = video
  const shape = video.videoWidth / video.videoHeight
  const isWider = shape > wide / high
  const chosen = upright.matches ? 'Fit' : SIZES[size]
  const crop = chosen === 'Crop'
  const fit = { Fit: 'contain', Fill: 'cover', Crop: isWider ? 'cover' : 'contain', Stretch: 'fill' }[chosen]
  const larger = crop && bars ? 1 / (1 - bars.top - bars.bottom) : 1
  Object.assign(video.style, {
    objectFit: fit,
    transform: larger > 1 ? `scale(${larger})` : '',
    transformOrigin: bars ? `50% ${(100 * bars.top) / (bars.top + bars.bottom)}%` : '',
  })
  const across = fit === 'fill' ? wide : fit === 'cover' ? Math.max(wide, high * shape) : Math.min(wide, high * shape)
  const picture = fit === 'fill' ? high : fit === 'cover' ? Math.max(high, wide / shape) : Math.min(high, wide / shape)
  pictureArea = { x: (wide - across) / 2, y: offsetTop + (high - picture) / 2, width: across, height: picture }
  const inside = crop ? 0 : (bars?.bottom ?? 0) * picture
  const black = Math.max(0, (high - picture) / 2 + inside)
  const below = $('stage').offsetHeight - offsetTop - high
  // During a call on an upright screen, the faces are below the picture.
  const taken = below > 0 && document.body.classList.contains('calling')
  const [edge, bar] = taken ? [below, black] : [0, black + below]
  const lines = $('subtitles').offsetHeight
  const line = parseFloat(getComputedStyle($('subtitles')).fontSize) * 0.5
  const fits = lines + line <= bar
  // In a very large black part they stay close to the picture.
  const place = fits ? Math.max((bar - lines) / 2, bar - lines - line) : (taken ? high : $('stage').offsetHeight) * 0.05
  $('subtitles').style.setProperty('--words', `${Math.round(edge + place)}px`)
}

function drawGoodbye() {
  const ended = opened && video.ended
  document.body.classList.toggle('ended', ended)
  $('goodbye').hidden = !ended
  $('nextEpisode').hidden = !episode
  $('another').className = episode ? 'plain' : 'primary'
  if (ended && episode) setText($('nextEpisode'), `Next: ${episodeWords({ season: episode.season, first: episode.last + 1 })}`)
  if (ended) setText($('watched'), together ? `You two watched ${titleOf(movie.name)} together. Nose boop!` : `You watched ${titleOf(movie.name)}.`)
}
video.onended = () => {
  keepPlace()
  if (!opened || isStill()) return
  reactions.play('LOVE', null)
  setTimeout(() => watching && video.ended && reactions.play('LOVE', null), 700)
}
$('again').onclick = () => act(true, 0)
$('nextEpisode').onclick = () => {
  if (goingOn) return
  nextUp = { ...episode, first: episode.last + 1, after: episode }
  chooseNext()
}
$('another').onclick = () => {
  leaveMovie()
  chooseMovie()
}

// ---------- Secret notes

let secretsFrom = 0 // where the movie was a moment ago, to notice when it passes a note
let secretsDue = []
const PASSES_MS = 1_500

/** The partner's notes open when their scene comes. Those that were skipped wait for the end. */
function lookForSecrets(now) {
  if (!opened) return
  const { secrets } = post
  const length = video.duration * 1000
  const print = movie.info.fingerprint
  const steps = now - secretsFrom
  const passed = video.ended ? secrets.between(-1, Infinity, length, print)
    : !video.paused && steps > 0 && steps <= PASSES_MS ? secrets.between(secretsFrom, now, length, print) : []
  secretsFrom = now
  secretsDue.push(...passed.filter((note) => !secretsDue.some(({ id }) => id === note.id)))
  if (!secretsDue.length || document.hidden || languages.isSmall || !$('secretCard').hidden) return
  const note = secretsDue.shift()
  post.found(note)
  showSecret(note)
}

let secretEnds = 0
let secretVoice = null
function showSecret({ words, voice, sound }) {
  const [, text, sign] = $('secretCard').children
  text.textContent = hearts(words)
  sign.textContent = voice ? `🔊 ${clock(parseInt(voice, 10) / 1000)}` : ''
  $('secretCard').hidden = false
  navigator.vibrate?.(30)
  if (voice) {
    secretVoice = new Audio(`data:audio/ogg;base64,${sound}`)
    secretVoice.onended = () => (secretVoice = null, makeRoom())
    secretVoice.play().catch(() => {
      secretVoice = null
      sign.textContent = 'A voice message. This browser can’t play it.'
      makeRoom()
    })
    makeRoom()
  }
  // Long enough to read it twice, or to hear it twice.
  secretEnds = setTimeout(closeSecret, 8_000 + words.length * 80 + 2 * (parseInt(voice, 10) || 0))
}
function closeSecret() {
  clearTimeout(secretEnds)
  secretVoice?.pause()
  secretVoice = null
  $('secretCard').hidden = true
  makeRoom()
}
$('secretCard').onclick = closeSecret

const showSecretPlace = () => setText($('secretAt'), `Pops up at ${clock($('secretPlace').value)}`)
$('secretPlace').oninput = showSecretPlace
$('secret').onclick = () => {
  if (!opened) return
  if (video.duration < 60) return toast('This movie is too short for secrets.')
  $('secretPlace').max = Math.floor(video.duration)
  // Not for right now: that is what messages are for.
  $('secretPlace').value = Math.min(video.currentTime + 600, (video.currentTime + video.duration) / 2)
  $('secretWords').value = $('field').value.trim() // whoever has begun to write it can go on
  showSecretPlace()
  $('secretPage').showModal()
}
$('secretForm').onsubmit = (event) => {
  event.preventDefault()
  const words = $('secretWords').value.trim()
  if (!words) return $('secretWords').focus()
  const at = Math.min(Math.max($('secretPlace').value * 1000, 1_000), video.duration * 1000 - 1_000)
  post.hide({ at: Math.round(at), duration: Math.round(video.duration * 1000), print: movie.info.fingerprint, words })
  $('secretPage').close()
  $('field').value = ''
  toast(`Hidden at ${clock(at / 1000)}. Psst 🤫`)
}

// ---------- Room for voices

// iPhones and iPads don't let a page change how loud a movie is.
const probe = document.createElement('video')
probe.volume = 0.5
const hasVolume = probe.volume === 0.5
let fading = 0
/** The movie gets quieter while somebody speaks. */
function makeRoom() {
  if (!hasVolume) return
  const goal = secretVoice ? 0.15 : call?.talking ? 0.3 : 1
  const step = (goal - video.volume) / (goal < video.volume ? 5 : 23) // 150 ms down, 700 ms up
  clearInterval(fading)
  if (!step) return
  fading = setInterval(() => {
    const next = video.volume + step
    const arrived = step < 0 ? next <= goal : next >= goal
    video.volume = arrived ? goal : next
    if (arrived) clearInterval(fading)
  }, 30)
}

// ---------- The player

let dragging = false
let loadsSince = 0
const DIFFERS_MS = 8_000
let differsSince = 0
function drawPlayer(position) {
  if (!playingNow) unlockAsked = false // nothing to join while it's paused
  const isGone = Date.now() < goneNote
  // Worth a word, but not for the whole movie.
  if (status === DIFFERENT) differsSince ||= Date.now()
  const wasSaid = status === DIFFERENT && Date.now() - differsSince > DIFFERS_MS
  const stays = sleepWords() || (asksForMovie ? CANNOT_SEND : '') || (isGone ? GONE : '')
  const note = unlockAsked || video.ended ? '' : stays || (wasSaid ? '' : NOTES[status] ?? '')
  $('still').hidden = !awake.asks
  placePicture()
  drawGoodbye()
  $('status').hidden = !note
  setText($('status'), note)
  $('status').classList.toggle('stays', Boolean(stays) || status === DIFFERENT)
  $('unlock').hidden = !unlockAsked
  icon($('play'), playingNow ? 'pause' : 'play')
  $('play').setAttribute('aria-label', playingNow ? 'Pause' : 'Play')
  // Short waits, as after every jump, aren't worth a sign.
  const loads = playingNow && !video.ended && (video.seeking || video.readyState < 3)
  loadsSince = loads ? loadsSince || performance.now() : 0
  const loading = loads && performance.now() - loadsSince > 400
  $('play').classList.toggle('loading', loading)
  if (loading) showControls()
  const length = video.duration || 0
  const at = dragging ? ($('seek').value / 1000) * length : position / 1000
  if (!dragging && length) $('seek').value = (at / length) * 1000
  $('seek').style.setProperty('--part', `${length ? (at / length) * 100 : 0}%`)
  setText($('time'), `${clock(at)} / ${clock(length)}`)
  const ends = new Date(Date.now() + (length - at) * 1000)
  setText($('ends'), length ? `Ends at ${ends.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })}` : '')
  $('seek').setAttribute('aria-valuetext', clock(at))
  const pinned = room?.pinned
  $('pinned').hidden = !pinned
  if (pinned) setText($('pinned').querySelector('span'), pinned.text)
  if (!playingNow || video.ended) showControls()
}

/** What we last told the player. When it does something else, it wasn't us. */
let told = false
function run(on) {
  told = on
  if (on) return video.play()
  video.pause()
  return Promise.resolve()
}
// An iPhone in the background, unplugged headphones, the button in the small window: it counts for both.
video.onpause = () => {
  const over = video.ended || video.currentTime > video.duration - 0.3
  if (watching && opened && told && video.paused && !over) act(false, video.currentTime)
}
video.onplay = () => {
  if (watching && opened && !told) act(true, video.currentTime)
}

function act(playing, seconds) {
  if (!opened) return
  const to = Math.min(Math.max(seconds, 0), video.duration)
  if (Math.abs(to - video.currentTime) > 0.05) video.currentTime = to
  playingNow = playing
  run(playing).catch(() => {})
  // With movies of different length, starting anyway is for both too.
  if (inStep || status === DIFFERENT) core.acted(playing, Math.round(to * 1000))
}

function playOrPause() {
  showControls()
  if (playingNow) return act(false, video.currentTime)
  if (!opened) return
  const from = video.currentTime > video.duration - 0.5 ? 0 : video.currentTime
  if (counted || from > 1 || !inStep) return act(true, from)
  core.signal(JSON.stringify({ type: 'count', on: true }))
  countDown(() => act(true, from))
}

const skip = (seconds) => {
  showControls()
  act(playingNow, video.currentTime + seconds)
}
$('play').onclick = playOrPause
$('earlier').onclick = () => skip(-5)
$('later').onclick = () => skip(15)
$('seek').oninput = () => {
  dragging = true
  showPreview($('seek').value / 1000)
  // Two lines of text on top of each other can't be read.
  languages.hide(true)
  showControls()
}
$('seek').onchange = () => {
  dragging = false
  hidePreview()
  act(playingNow, ($('seek').value / 1000) * video.duration)
}
// With a mouse, looking is possible without holding the knob.
$('seek').onpointermove = (event) => {
  if (event.pointerType !== 'mouse' || dragging) return
  const { left, width } = $('seek').getBoundingClientRect()
  showPreview(Math.min(Math.max((event.clientX - left - KNOB / 2) / (width - KNOB), 0), 1))
}
$('seek').onpointerleave = () => dragging || hidePreview()

const KNOB = 16
const previews = new Previews($('previewPicture'))
function showPreview(part) {
  if (!opened) return
  const box = $('preview')
  const seconds = part * video.duration
  box.hidden = false
  setText($('previewTime'), clock(seconds))
  previews.show(seconds, video.duration)
  // Right above the knob, but never over the edge.
  const middle = $('seek').offsetLeft + KNOB / 2 + part * ($('seek').offsetWidth - KNOB)
  const most = box.parentElement.clientWidth - box.offsetWidth
  box.style.left = `${Math.min(Math.max(middle - box.offsetWidth / 2, 0), Math.max(most, 0))}px`
}
function hidePreview() {
  $('preview').hidden = true
  languages.hide(false)
}
new ResizeObserver(() => $('preview').hidden || dragging && showPreview($('seek').value / 1000)).observe($('previewPicture'))

let counting = 0
function countDown(done) {
  stopCount()
  counted = true
  let left = 3
  const next = () => {
    if (!left) {
      stopCount()
      return done()
    }
    const number = document.createElement('span')
    number.textContent = left--
    $('count').replaceChildren(number)
    $('count').hidden = false
    counting = setTimeout(next, 850)
  }
  next()
}
function stopCount() {
  clearTimeout(counting)
  $('count').hidden = true
}

// Controls go away by themselves while the movie plays.
let calmAt = 0
function showControls() {
  document.body.classList.remove('calm')
  clearTimeout(calmAt)
  calmAt = setTimeout(() => {
    const busy = !playingNow || video.ended || dragging || !$('feelings').hidden || !$('languages').hidden || $('controls').contains(document.activeElement) && document.activeElement.matches(':focus-visible')
    if (watching && !busy) document.body.classList.add('calm')
  }, matchMedia('(pointer: coarse)').matches ? 4_000 : 3_000)
}
$('stage').onpointermove = (event) => event.pointerType === 'mouse' && showControls()
const isEmptyPlace = ({ target }) => [video, $('controls')].includes(target) || target.matches('.middle, .bar, .space')
$('stage').onclick = (event) => {
  if (!isEmptyPlace(event)) return
  if (hasHeld) return (hasHeld = false)
  if (!$('feelings').hidden) return closeFeelings()
  if (!$('languages').hidden) return showLanguages(false)
  if (document.body.classList.contains('calm')) showControls()
  else if (playingNow) document.body.classList.add('calm')
}

// ---------- Holding hands

const REST_MS = 450
const SLOP = 10
const hands = new Hands($('hands'), () => pictureArea, (x, y, on) => (
  core.signal(JSON.stringify({ type: 'hand', x: Math.round(x * 1000), y: Math.round(y * 1000), on }))
))
let resting = 0
let hasHeld = false // so that letting go isn't a tap, too
$('stage').addEventListener('pointerdown', (event) => {
  hasHeld = false
  clearTimeout(resting)
  if (!event.isPrimary) return hands.letGo()
  if (event.button || !isEmptyPlace(event) || !room?.partnerHere || video.ended) return
  const { left, top } = $('stage').getBoundingClientRect()
  const [startX, startY] = [event.clientX, event.clientY]
  const stage = $('stage')
  const letGo = () => {
    clearTimeout(resting)
    hands.letGo()
    stage.removeEventListener('pointermove', move)
    for (const end of ['pointerup', 'pointercancel']) stage.removeEventListener(end, letGo)
  }
  const move = (event) => {
    if (hands.isHolding) hands.hold(event.clientX - left, event.clientY - top)
    else if (Math.hypot(event.clientX - startX, event.clientY - startY) > SLOP) letGo()
  }
  stage.addEventListener('pointermove', move)
  for (const end of ['pointerup', 'pointercancel']) stage.addEventListener(end, letGo)
  resting = setTimeout(() => {
    hasHeld = true
    stage.setPointerCapture(event.pointerId)
    document.body.classList.add('calm')
    hands.hold(startX - left, startY - top)
  }, REST_MS)
})
$('stage').addEventListener('contextmenu', (event) => (hands.isHolding || hasHeld) && event.preventDefault())
document.addEventListener('visibilitychange', () => document.hidden && hands.clear())

let screenLock = null
async function stayAwake() {
  screenLock = await navigator.wakeLock?.request('screen').catch(() => null)
}

$('full').hidden = !document.fullscreenEnabled
$('full').onclick = () => (document.fullscreenElement ? document.exitFullscreen() : document.documentElement.requestFullscreen().catch(() => {}))
const smallWindow = document.pictureInPictureEnabled || video.webkitSupportsPresentationMode?.('picture-in-picture')
$('small').hidden = !smallWindow
$('small').onclick = () => {
  if (document.pictureInPictureElement) document.exitPictureInPicture()
  else if (video.requestPictureInPicture) video.requestPictureInPicture().catch(() => {})
  else video.webkitSetPresentationMode('picture-in-picture')
}
$('pinned').onclick = () => core.act('{"type":"unpin"}')

let movesWithTab = false
document.addEventListener('keydown', (event) => event.key === 'Tab' && (movesWithTab = true), true)
document.addEventListener('pointerdown', () => (movesWithTab = false), true)
// Otherwise the button clicked last would answer the next key.
$('stage').addEventListener('click', (event) => movesWithTab || event.target.closest('button')?.blur())
document.onkeydown = (event) => {
  if (!watching || document.querySelector('dialog[open]') || event.target.matches('input:not([type=range])') || event.metaKey || event.ctrlKey || event.altKey) return
  const feeling = Object.keys(REACTIONS)[event.key - 1]
  const keys = {
    k: playOrPause, z: () => upright.matches || $('size').click(), f: () => $('full').click(), c: () => (chatOpen() ? closeChat() : openChat()),
    ArrowLeft: () => skip(-5), ArrowRight: () => skip(15), Escape: () => (closeFeelings(), showLanguages(false)), s: () => showLanguages($('languages').hidden),
  }
  // Someone who moves with Tab presses buttons with the space key. For everyone else it is play and pause.
  if (event.key === ' ' && !(movesWithTab && event.target.matches('button'))) keys[' '] = playOrPause
  const what = feeling ? () => react(feeling) : keys[event.key]
  if (!what) return
  event.preventDefault()
  what()
}

// ---------- Subtitles

const languages = new Languages(video, $('languageList'), $('subtitles'), ketchiLook, () => $('wordsFile').click())
languages.draw()
function showLanguages(open) {
  $('languages').hidden = !open
  $('words').setAttribute('aria-expanded', String(open))
  if (open) languages.draw()
  showControls()
}
$('words').onclick = () => showLanguages($('languages').hidden)
$('languagesClose').onclick = () => showLanguages(false)
$('wordsFile').onchange = async () => {
  const [file] = $('wordsFile').files
  $('wordsFile').value = ''
  if (!file) return
  const format = file.name.split('.').pop().toLowerCase()
  const text = readText(await file.arrayBuffer())
  if (showSubtitles(text, format, 'file', languageInName(file.name)) === null) return toast('KetChi for the web reads SRT and VTT subtitles.')
  if (demo) return
  try {
    await core.request('POST', `/rooms/${core.room()}/${core.clientId()}/subtitles/${format}`, text)
    toast('Your bunny gets these subtitles too.')
  } catch {
    toast('Your bunny didn’t get these subtitles.')
  }
}

/** Null if they are of a kind we can't read. Otherwise whether they show now, or only wait in the list. */
function showSubtitles(text, format, from, language) {
  const vtt = toVtt(text, format)
  return vtt ? languages.add(vtt, from, language) : null
}

async function fetchSubtitles(format) {
  try {
    const content = await core.request('GET', `/rooms/${core.room()}/${core.clientId()}/subtitles`, '')
    if (!watching) return
    const shown = showSubtitles(readText(content), format, 'partner')
    toast(shown ? 'These are your bunny’s subtitles.' : shown === false ? 'Your bunny’s subtitles are in the list.' : 'Your bunny’s subtitles are of a kind the web version can’t show yet.')
  } catch {
    subtitlesSeen = null // tries again
  }
}

// ---------- Feelings, and other small signs from the partner

let closeFeelingsAt = 0
function feelingButtons(place) {
  for (const [name, { title, sign }] of Object.entries(REACTIONS)) {
    const button = document.createElement('button')
    button.type = 'button'
    button.setAttribute('aria-label', title)
    button.title = title
    if (sign) button.textContent = sign
    else if (name === 'LOVE') button.innerHTML = '<svg><use href="#i-heart"/></svg>'
    else button.textContent = '🫧'
    button.onclick = () => {
      react(name)
      clearTimeout(closeFeelingsAt)
      closeFeelingsAt = setTimeout(closeFeelings, 2_000)
    }
    place.append(button)
  }
}
feelingButtons($('feelings'))
feelingButtons($('chatFeelings'))

function showFeeling(name) {
  const box = call?.state === 'on' && call.seesPartner ? $('theirs').getBoundingClientRect() : null
  const stage = $('stage').getBoundingClientRect()
  reactions.play(name, box && { x: box.x - stage.x, y: box.y - stage.y, width: box.width, height: box.height })
}

function react(name) {
  showFeeling(name)
  core.signal(JSON.stringify({ type: 'react', what: name }))
}

function closeFeelings() {
  $('feelings').hidden = true
  $('react').setAttribute('aria-expanded', 'false')
}
$('react').onclick = () => {
  $('feelings').hidden = !$('feelings').hidden
  $('react').setAttribute('aria-expanded', String(!$('feelings').hidden))
  showControls()
}

let hearing = Promise.resolve()
function hear(text) {
  let message
  try {
    message = JSON.parse(text)
  } catch {
    return
  }
  // One after the other: a call's messages have to be worked through in order.
  // But Safari never answers for a connection that has just been closed, and that must not hold up what comes next.
  hearing = hearing.then(() => Promise.race([receive(message), wait(6_000)])).catch((error) => console.warn('ignored a message', error))
}

async function receive(message) {
  if (!watching) return
  if (await call?.receive(message)) return
  if (message.type === 'react') showFeeling(message.what)
  if (message.type === 'typing') showTyping()
  if (message.type === 'hand') hands.follow(message.x / 1000, message.y / 1000, message.on === true)
  if (message.type === 'chat') sayFromTv(message)
  if (message.type === 'count') message.on ? countDown(() => {}) : stopCount()
  if (message.type === 'next') comeAlong(message.name)
  if (message.type === 'asleep') partnerSleeps(message.at)
  if (message.type === 'away' && message.on) toast('Your bunny hopped out of KetChi for a moment')
}

/** A TV has no letters of its own. What is spoken there comes like this. */
function sayFromTv({ id, words }) {
  if (typeof id !== 'string' || typeof words !== 'string' || !words.trim() || post.lines.some((line) => line.id === id)) return
  post.addLine({ id, words: words.slice(0, 2_000), ours: false, at: Date.now() })
}

// ---------- The call

async function iceServers() {
  try {
    const servers = JSON.parse(new TextDecoder().decode(await core.request('GET', '/ice', '')))
    return servers.filter(({ url }) => /^(stun|turns?):/.test(url)).map(({ url, username, password }) => (
      username ? { urls: url, username, credential: password } : { urls: url }
    ))
  } catch {
    return []
  }
}

const showTheirs = (stream) => ($('theirs').srcObject = stream)
const showOurs = (stream) => ($('ours').srcObject = stream)

function drawCall() {
  const state = call?.state ?? 'none'
  const going = state !== 'none' && state !== 'ringing'
  $('call').hidden = !going
  document.body.classList.toggle('calling', going)
  $('ringing').hidden = state !== 'ringing'
  $('hang').hidden = $('mic').hidden = !going
  icon($('camera'), going && !call.cameraOn ? 'off' : 'call')
  $('camera').setAttribute('aria-label', !going ? 'Video call' : call.cameraOn ? 'Turn off my camera' : 'Turn on my camera')
  icon($('mic'), call?.microphoneOn === false ? 'mute' : 'mic')
  $('mic').setAttribute('aria-label', call?.microphoneOn === false ? 'Turn on my microphone' : 'Turn off my microphone')
  const words = { calling: 'Calling…', connecting: 'Connecting…', reconnecting: 'Connecting again…', on: call?.seesPartner ? '' : 'Their camera is off' }
  setText($('callText'), words[state] ?? '')
  $('theirs').style.visibility = call?.seesPartner ? 'visible' : 'hidden'
  $('theirs').style.objectFit = call?.partnerShares ? 'contain' : 'cover'
  $('ours').hidden = !going || !call.cameraOn
}
$('camera').onclick = () => {
  if (call.state !== 'none') return call.switchCamera()
  if (!room?.partnerHere) return toast('Your bunny isn’t here yet.')
  call.start()
}
$('mic').onclick = () => call.switchMicrophone()
$('hang').onclick = () => call.end()
$('notNow').onclick = () => call.end()
$('pickUp').onclick = () => call.answer()

$('call').onpointerdown = (event) => {
  const box = $('call')
  if (getComputedStyle(box).display === 'grid') return // it has a place of its own
  const [startX, startY] = [event.clientX - box.offsetLeft, event.clientY - box.offsetTop]
  box.setPointerCapture(event.pointerId)
  box.onpointermove = (move) => {
    const [mostX, mostY] = [$('stage').clientWidth - box.offsetWidth, $('stage').clientHeight - box.offsetHeight]
    box.style.right = 'auto'
    box.style.left = `${Math.min(Math.max(move.clientX - startX, 0), mostX)}px`
    box.style.top = `${Math.min(Math.max(move.clientY - startY, 0), mostY)}px`
  }
  box.onpointerup = box.onpointercancel = () => (box.onpointermove = null)
}

// ---------- Messages

const chatOpen = () => !$('chat').hidden

function openChat() {
  unread = false
  $('chat').hidden = false
  document.body.classList.add('chatting')
  drawLines()
  if (!apple && matchMedia('(hover: hover)').matches) $('field').focus()
}
function closeChat() {
  $('chat').hidden = true
  document.body.classList.remove('chatting')
  $('field').blur()
}
$('openChat').onclick = $('rowChat').onclick = () => (chatOpen() ? closeChat() : openChat())
$('chatClose').onclick = closeChat

function lettersChanged(line, news) {
  if (news) {
    if (news.kind === 'secretFound') return toast('Your bunny found your secret note 🩵')
    if ($('nextPage').open) drawNext()
    else if (news.kind === 'next') toast(`New on your list: ${news.title}`)
    return
  }
  if (line && !line.ours && !chatOpen()) {
    unread = true
    if (watching) toast(line.words || 'Your bunny sent a voice message')
  }
  if (line && !line.ours) hideTyping()
  if (chatOpen()) drawLines(line)
}

const onlySigns = (words) => [...words].length <= 8 && /^(?:\p{Extended_Pictographic}|\p{Emoji_Component}|\s)+$/u.test(words) && !/[\d#*]/.test(words)

function bubble(line, last, fresh) {
  const element = document.createElement('div')
  element.className = `said${line.ours ? ' ours' : ''}${last ? ' last' : ''}${fresh ? ' new' : ''}`
  if (line.voice !== undefined) {
    element.classList.add('voice')
    const button = document.createElement('button')
    button.innerHTML = '<svg><use href="#i-play"/></svg>'
    button.setAttribute('aria-label', 'Play the voice message')
    button.onclick = () => playVoice(line.id)
    element.append(button, clock(parseInt(line.voice, 10) / 1000))
  } else {
    element.textContent = hearts(line.words)
    if (onlySigns(line.words)) element.classList.add('signs')
  }
  if (line.loved) {
    const heart = document.createElement('span')
    heart.className = 'heart'
    heart.innerHTML = '<svg><use href="#i-heart"/></svg>'
    element.append(heart)
  }
  if (!line.ours) element.ondblclick = () => post.love(line.id, !line.loved)
  return element
}

const HOUR = 3_600_000
function drawLines(newLine) {
  const box = $('lines')
  const atEnd = box.scrollHeight - box.scrollTop - box.clientHeight < 80
  const shown = post.lines.slice(-200)
  const parts = []
  shown.forEach((line, index) => {
    if (!index || line.at - shown[index - 1].at > HOUR) {
      const when = document.createElement('p')
      when.className = 'when'
      when.textContent = new Date(line.at).toLocaleString([], { weekday: 'short', day: 'numeric', month: 'short', hour: 'numeric', minute: '2-digit' })
      parts.push(when)
    }
    parts.push(bubble(line, shown[index + 1]?.ours !== line.ours, line === newLine))
  })
  if (!shown.length) {
    const empty = document.createElement('p')
    empty.className = 'when'
    empty.textContent = 'Your little notes are kept only on your two devices.'
    parts.push(empty)
  }
  if (post.isWaiting && !(link.reach !== 'offline' && plan?.online)) {
    const note = document.createElement('p')
    note.className = 'note'
    note.textContent = 'They’ll get this as soon as you both have KetChi open.'
    parts.push(note)
  } else if (shown.at(-1)?.ours && !post.isWaiting) {
    const note = document.createElement('p')
    note.className = 'note'
    note.textContent = 'Delivered'
    parts.push(note)
  }
  if (typing) parts.push(typing)
  box.replaceChildren(...parts)
  if (atEnd || !newLine || newLine.ours) box.scrollTop = box.scrollHeight
}

async function playVoice(id) {
  const address = demo ? null : await voiceAddress(id)
  if (!address) return toast('This voice message isn’t here any more.')
  new Audio(address).play().catch(() => toast('This browser can’t play voice messages from Android.'))
}

let typing = null
let typingEnds = 0
function showTyping() {
  clearTimeout(typingEnds)
  typingEnds = setTimeout(hideTyping, 4_000)
  if (typing || !chatOpen()) return
  typing = document.createElement('div')
  typing.className = 'typing dots'
  typing.setAttribute('aria-label', 'Your partner is writing')
  typing.append(...[1, 2, 3].map(() => document.createElement('i')))
  drawLines()
}
function hideTyping() {
  if (!typing) return
  typing = null
  if (chatOpen()) drawLines()
}

let toldTyping = 0
$('field').oninput = () => {
  if (!watching || !$('field').value.trim() || Date.now() - toldTyping < 2_000) return
  toldTyping = Date.now()
  core.signal('{"type":"typing"}')
}
const takeField = () => {
  const words = $('field').value.trim()
  $('field').value = ''
  return words
}
$('chatForm').onsubmit = (event) => {
  event.preventDefault()
  const words = takeField()
  if (words) post.say(words)
}
$('pin').onclick = () => {
  const words = takeField()
  if (!words) return toast('Write something first, then pin it to the movie.')
  pinWords(words)
}
/** On both screens until one of the two takes it down. */
function pinWords(words) {
  core.act(JSON.stringify({ type: 'pin', text: [...words].slice(0, 100).join('') }))
}
for (const words of CHIPS) {
  const chip = document.createElement('button')
  chip.type = 'button'
  chip.textContent = hearts(words)
  chip.onclick = () => pinWords(words)
  $('chips').append(chip)
}

// ---------- The rest

$('go').onclick = () => step()[3]?.()
$('rowMovie').onclick = chooseMovie
$('tryDemo').onclick = () => begin(true)
$('demoEnd').onclick = async () => {
  closeChat()
  pairing = false
  movie = null
  await begin(false)
}
$('openSettings').onclick = () => $('settings').showModal()
fetch('version.json').then((answer) => answer.json()).then(({ name }) => setText($('version'), `KetChi ${name} for the web`)).catch(() => {})
for (const page of document.querySelectorAll('.page')) page.addEventListener('click', (event) => event.target === page && page.close())

/** Things that can't be undone need a second tap. */
function sure(button, what) {
  const words = button.querySelector('b')
  const before = words.textContent
  let armed = 0
  button.onclick = async () => {
    if (!armed) {
      words.textContent = 'Tap again to do it'
      armed = setTimeout(() => {
        armed = 0
        words.textContent = before
      }, 4_000)
      return
    }
    clearTimeout(armed)
    armed = 0
    words.textContent = before
    $('settings').close()
    await what()
  }
}
/** For what nobody should do by accident: it counts only after 5 seconds. A screen reader's click counts at once. */
function hold(button, done) {
  let held = 0
  const letGo = () => {
    clearTimeout(held)
    held = 0
    button.classList.remove('held')
  }
  const start = () => {
    if (held) return
    button.classList.add('held')
    held = setTimeout(() => {
      letGo()
      done()
    }, 5_000)
  }
  const isKey = ({ key }) => key === 'Enter' || key === ' '
  let byKey = false
  button.onpointerdown = start
  button.onpointerup = button.onpointercancel = button.onpointerleave = button.onblur = letGo
  button.oncontextmenu = (event) => event.preventDefault()
  button.onkeydown = (event) => {
    if (!isKey(event)) return
    event.preventDefault()
    byKey = true
    start()
  }
  button.onkeyup = (event) => {
    if (!isKey(event)) return
    event.preventDefault()
    byKey = false
    letGo()
  }
  button.onclick = (event) => event.detail === 0 && !byKey && done()
}
async function forgetConnection(messagesToo) {
  $('forgetPage').close()
  core.forget()
  plan = newDate = nextUp = null
  await post.forget()
  if (messagesToo) await post.deleteLines()
  draw()
  toast(messagesToo ? 'The connection and your messages are gone from this browser.' : 'Forgotten. Your messages are still here.')
}
$('disconnect').onclick = () => {
  $('settings').close()
  $('forgetPage').showModal()
}
hold($('forgetKeep'), () => forgetConnection(false))
hold($('forgetAll'), () => forgetConnection(true))
sure($('deleteChat'), async () => {
  await post.deleteLines()
  draw()
  toast('Messages deleted from this browser')
})

const wake = () => core?.wake()
addEventListener('online', wake)
// Says goodbye while there is still time, so that the partner doesn't watch on alone for a quarter of a minute.
addEventListener('pagehide', () => {
  keepPlace()
  if (watching) core.leave()
})
// Firefox stops everything before a goodbye from there has gone out. If the page stays after all, we come back.
addEventListener('beforeunload', () => {
  if (!watching) return
  core.leave()
  setTimeout(() => watching && comeBack(), 2_000)
})
function comeBack() {
  core.enter()
  if (opened) core.opened(Math.round(video.duration * 1000), Math.round(video.currentTime * 1000))
}
addEventListener('pageshow', (event) => {
  if (event.persisted && watching) comeBack()
})
document.addEventListener('visibilitychange', () => {
  const here = document.visibilityState === 'visible'
  if (here) {
    wake()
    if (watching) stayAwake()
    hurry()
  } else keepPlace()
  if (watching) core.signal(JSON.stringify({ type: 'away', on: !here }))
})

// Safari lays its keyboard over the page and moves the page up, instead of making it smaller. So the movie and the
// messages follow the part that can be seen.
const fitKeyboard = () => {
  const { height, scale, offsetTop } = visualViewport
  const covered = scale === 1 && (innerHeight - height > 20 || offsetTop > 0)
  const { style } = document.documentElement
  style.setProperty('--tall', covered ? `${height}px` : '100dvh')
  style.setProperty('--shift', covered ? `${offsetTop}px` : '0px')
}
globalThis.visualViewport?.addEventListener('scroll', fitKeyboard)
globalThis.visualViewport?.addEventListener('resize', fitKeyboard)

colourSky(document.querySelectorAll('.sky'), isStill)
main()
