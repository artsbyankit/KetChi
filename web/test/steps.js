// What both people do in a test round. round.mjs runs it inside the page, with CODE, ENGINE and PART set:
// part 1 is everything up to the subtitles, part 2 calls, leaving, falling asleep, the network and the end.
const $ = (id) => document.getElementById(id)
const nap = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
const until = async (what, ms = 8_000) => {
  const end = performance.now() + ms
  for (;;) {
    const found = await what()
    if (found) return found
    if (performance.now() > end) throw new Error(`waited ${ms} ms for ${String(what).slice(0, 110)}`)
    await nap(30)
  }
}
const need = (fine, words) => {
  if (!fine) throw new Error(words)
}
const lines = (globalThis.roundLines = [])
const check = async (name, work) => {
  const start = performance.now()
  try {
    const detail = await work()
    lines.push(`ok  ${name}${detail ? `: ${detail}` : ''}${performance.now() - start > 9_000 ? ` (took ${Math.round((performance.now() - start) / 1000)} s)` : ''}`)
  } catch (error) {
    lines.push(`BAD ${name}: ${error.message} (after ${Math.round(performance.now() - start)} ms)`)
  }
}

const store = await import(new URL('js/store.js', document.baseURI))
const { Awake } = await import(new URL('js/awake.js', document.baseURI))
const tick = Awake.prototype.tick
let awake
Awake.prototype.tick = function (now) {
  awake = this
  return tick.call(this, now)
}
const toasts = []
new MutationObserver(() => $('toast').hidden || toasts.push($('toast').textContent)).observe($('toast'), { childList: true, attributes: true })
const toasted = (words) => until(() => toasts.some((toast) => toast.includes(words)))
let drawn = 0
const { drawImage } = CanvasRenderingContext2D.prototype
CanvasRenderingContext2D.prototype.drawImage = function (...all) {
  if (this.canvas.id === 'reactions') drawn++
  return drawImage.apply(this, all)
}

// ---- Talking with the phone, in real letters through the real page
const write = (words) => {
  $('field').value = words
  $('send').click()
}
let read = 0
const answers = []
const calls = []
const letters = []
setInterval(async () => {
  const chat = (await store.get('chat')) ?? []
  for (const line of chat.slice(read)) {
    if (line.ours) continue
    if (line.words[0] === '=') answers.push(line.words.slice(1))
    else if (line.words[0] === '~') calls.push(JSON.parse(line.words.slice(1)))
    else letters.push(line)
  }
  read = chat.length
}, 40)
const phone = async (words) => {
  answers.length = 0
  write(`!${words}`)
  const answer = await until(() => answers.shift(), 12_000)
  need(!answer.startsWith('failed'), `the phone ${answer} at ${words.slice(0, 40)}`)
  return JSON.parse(answer)
}
const room = () => phone('room')
const click = (id) => $(id).click()
const video = $('video')
const change = (input, value) => {
  input.value = value
  input.dispatchEvent(new Event('change'))
}
const give = (input, name, content, type) => {
  const files = new DataTransfer()
  files.items.add(new File([content], name, { type }))
  input.files = files.files
  input.dispatchEvent(new Event('change'))
}
/** How far apart the two are right now, in milliseconds. */
const apart = async () => {
  const seen = []
  const watch = setInterval(() => seen.push([Date.now(), video.currentTime * 1000]), 10)
  const { t, position, playing } = await phone('where')
  await nap(60)
  clearInterval(watch)
  const near = seen.reduce((a, b) => (Math.abs(b[0] - t) < Math.abs(a[0] - t) ? b : a))
  return Math.round(near[1] + (playing ? t - near[0] : 0) - position)
}
const inStep = async (most = 120) => {
  const gaps = []
  for (let tries = 0; tries < 6; tries++) {
    const gap = await apart()
    gaps.push(gap)
    if (Math.abs(gap) <= most) return `${gap} ms apart`
    await nap(700)
  }
  throw new Error(`${gaps.join(', ')} ms apart`)
}

// ---- Connecting
await until(() => !$('home').inert)
const connect = async () => {
  click('go')
  await nap(150)
  $('code').value = `Let's watch a movie together on KetChi 🩵\n\nKetChi code: ${CODE}`
  document.querySelector('#codeForm button').click()
}
await check('connect: a wrong code is refused with words', async () => {
  click('go')
  $('code').value = 'hello'
  document.querySelector('#codeForm button').click()
  await until(() => $('codeNote').textContent)
  click('pairBack')
})
await check('connect: the phone says No', async () => {
  await connect()
  const pictures = await until(() => $('pictures').textContent, 40_000)
  await until(() => $('pairText').textContent.includes('tapped No'))
  click('pairAgain')
  click('pairBack')
  return pictures
})
await check('connect: the phone says Yes', async () => {
  const start = performance.now()
  await connect()
  const pictures = await until(() => $('pictures').textContent, 40_000)
  await until(() => $('pill').textContent.includes('is here'), 25_000)
  return `${pictures}, online after ${Math.round(performance.now() - start)} ms`
})

// ---- Before the movie
if (PART === 1) {
await check('message from the web, and a heart from the phone', async () => {
  write('Hello from the web')
  const [letter] = await until(async () => (await phone('letters')).filter(({ text }) => text === 'Hello from the web'))
  await phone(`letter ${JSON.stringify({ id: 'heart001', kind: 'love', text: 'on', about: letter.id })}`)
  await until(async () => (await store.get('chat')).find(({ id }) => id === letter.id)?.loved)
})
await check('message from the phone, once though sent twice, and a heart from the web', async () => {
  const letter = JSON.stringify({ id: 'phone001', kind: 'say', text: 'नमस्ते from the phone 🩵', about: '' })
  await phone(`letter ${letter}`)
  await phone(`letter ${letter}`)
  await until(() => letters.length)
  await nap(400)
  need(letters.length === 1, `arrived ${letters.length} times`)
  click('rowChat')
  const bubble = [...document.querySelectorAll('.said:not(.ours)')].find((said) => said.textContent.startsWith('नमस्ते'))
  bubble.dispatchEvent(new MouseEvent('dblclick'))
  click('chatClose')
  await until(async () => (await phone('letters')).some(({ kind, about }) => kind === 'love' && about === 'phone001'))
})
await check('movie date from the web', async () => {
  click('rowDate')
  document.querySelectorAll('#dateChoices .row')[1]?.click()
  await until(async () => (await phone('plan')).date > Date.now())
})
await check('movie date changed by the phone', async () => {
  const before = $('dateWords').textContent
  await phone(`date ${Date.now() + 50 * 3_600_000}`)
  await until(() => $('dateWords').textContent !== before && $('dateWords').textContent.includes('In 2 days'), 14_000)
})
await check('shared list in both directions', async () => {
  click('rowNext')
  $('nextField').value = 'Web idea'
  document.querySelector('#nextForm button').click()
  const [ours] = await until(async () => (await phone('letters')).filter(({ kind }) => kind === 'next'))
  await phone(`letter ${JSON.stringify({ id: 'next0001', kind: 'next', text: 'Phone idea', about: '' })}`)
  await until(() => $('nextList').textContent.includes('Phone idea'))
  await phone(`letter ${JSON.stringify({ id: 'next0002', kind: 'nextDone', text: 'Web idea', about: ours.id })}`)
  await until(() => !$('nextList').textContent.includes('Web idea'))
  $('nextPage').close()
})
await check('only the phone has the movie: the web says so', async () => {
  await until(() => $('text').textContent.includes('Your bunny chose Film.'), 14_000)
  need($('title').textContent === 'Pick a movie', $('title').textContent)
})
}
const film = await (await fetch('demo/sample.mp4')).blob()
await check('the same movie is recognised', async () => {
  give($('movieFile'), 'My copy.mp4', film, 'video/mp4')
  await until(() => $('title').textContent === 'You’re both ready, bunnies 🩵', 14_000)
  await until(async () => (await phone('plan')).partner?.movie?.name === 'My copy.mp4')
})
if (PART === 1) {
await check('another movie on the phone is noticed', async () => {
  await phone('movie {"fingerprint":"other","duration":50000,"name":"Other.mkv"}')
  await until(() => $('title').textContent === 'You two have different movies', 14_000)
  await phone('movie {"duration":90000,"name":"Film.mkv"}')
  await until(() => $('title').textContent === 'You’re both ready, bunnies 🩵', 14_000)
})
await check('a file that is no movie is refused with words', async () => {
  // Leaves the good one alone afterwards.
  give($('movieFile'), 'Broken.mkv', new Blob(['nothing']), '')
  await toasted('MKV')
  give($('movieFile'), 'My copy.mp4', film, 'video/mp4')
  await until(() => $('go').textContent === 'Start watching' && !$('go').disabled, 14_000)
})

}

// ---- The movie
await check('the web starts alone', async () => {
  click('go')
  await until(() => video.readyState >= 3)
  await nap(300)
  click('play')
  await until(() => video.currentTime > 1.5)
})
await check('the phone joins where the web is', async () => {
  await phone('join')
  await until(async () => (await room()).playing)
  need(!video.paused, 'the movie stopped')
  return inStep()
})
if (PART === 1) {
await check('pause from the web', async () => {
  click('play')
  await until(async () => !(await room()).playing)
  return inStep(60)
})
await check('jump from the web', async () => {
  change($('seek'), 333)
  await until(async () => Math.abs((await room()).position - 30_000) < 400)
})
await check('play from the web', async () => {
  click('play')
  await until(async () => (await room()).playing)
  return inStep()
})
await check('pause from the phone', async () => {
  await phone('pause')
  await until(() => video.paused)
  return inStep(60)
})
await check('jump from the phone', async () => {
  await phone('seek 10000')
  await until(() => Math.abs(video.currentTime - 10) < 0.2)
})
await check('play from the phone', async () => {
  await phone('play')
  await until(() => !video.paused && video.currentTime > 10.3)
  return inStep()
})
await check('jump from the phone while it plays', async () => {
  await phone('seek 50000')
  await until(() => video.currentTime > 50)
  return inStep()
})
await check('pinned by the web, taken down by the phone', async () => {
  $('field').value = 'Wait for me 🥺'
  click('pin')
  await until(async () => (await room()).pinned?.text === 'Wait for me 🥺')
  await phone('act {"type":"unpin"}')
  await until(() => $('pinned').hidden)
})
await check('pinned by the phone, taken down by the web', async () => {
  await phone('act {"type":"pin","text":"Pause a second?"}')
  await until(() => !$('pinned').hidden && $('pinned').textContent.trim() === 'Pause a second?')
  click('pinned')
  await until(async () => !(await room()).pinned)
})
await check('feeling from the web', async () => {
  await phone('heard')
  document.querySelector('#feelings button').click()
  await until(async () => (await phone('heard')).some(({ type, what }) => type === 'react' && what === 'LOVE'))
})
await check('feeling from the phone', async () => {
  await nap(2_600)
  drawn = 0
  await phone('signal {"type":"react","what":"FUNNY"}')
  await until(() => drawn > 5)
})
await check('unknown signs from a newer phone do no harm', async () => {
  await phone('signal {"type":"somethingNew","x":1}')
  await phone('letter {"id":"new00001","kind":"secondScreen","text":"","about":""}')
  await phone('signal {"type":"react","what":"NEWONE"}')
  need(!video.paused, 'the movie stopped')
})
await check('subtitles from the phone', async () => {
  await phone('words 1\\n00:00:00,000 --> 00:01:29,000\\nPhone words')
  await until(() => $('subtitles').textContent.includes('Phone words'))
})
await check('subtitles from the web', async () => {
  give($('wordsFile'), 'Film.en.srt', '1\n00:00:00,000 --> 00:01:29,000\nWeb words\n', '')
  await until(() => $('subtitles').textContent.includes('Web words'))
  await until(async () => (await phone('ourWords')).includes('Web words'))
})
await check('ready-made message: pinned on both sides, with a pin and an x', async () => {
  const chip = document.querySelector('#chips button')
  chip.click()
  await until(async () => (await room()).pinned?.text === chip.textContent)
  need($('pinned').querySelectorAll('svg').length === 2, 'no signs')
  await phone('act {"type":"unpin"}')
})
await check('the phone has no movie and asks for ours: the web says that it can’t', async () => {
  await phone('leave')
  await until(() => $('status').textContent.startsWith('Your bunny hopped off. The movie goes on'))
  await phone('act {"type":"ask"}')
  await until(() => $('status').textContent.includes('A browser can’t send it'))
  await phone('join')
  await until(() => !$('status').textContent.includes('can’t send'))
})
return lines.join('\n')
}

// ---- The call. The other end is a second connection in this page, and its messages go through the phone.
const picture = (sign) => {
  const canvas = document.createElement('canvas')
  canvas.width = 640
  canvas.height = 480
  const ink = canvas.getContext('2d')
  setInterval(() => {
    ink.fillStyle = `hsl(${(Date.now() / 20) % 360} 40% 70%)`
    ink.fillRect(0, 0, 640, 480)
    ink.font = '300px sans-serif'
    ink.fillText(sign, 150, 350)
  }, 50)
  return canvas.captureStream(20)
}
// The engine alone, without Safari around it, has no camera to offer.
if (ENGINE === 'safari') Object.defineProperty(navigator, 'mediaDevices', { value: { getUserMedia: async () => picture('🦊') }, configurable: true })
// Safari plays a partner with sound by itself only while the real camera or microphone is on.
if (ENGINE === 'safari') $('theirs').muted = true
let far = null
let early = []
const seen = []
const farSend = (message) => phone(`signal ${JSON.stringify(message)}`)
let sending = Promise.resolve()
const farQueue = (message) => (sending = sending.then(() => farSend(message)).catch(() => {}))
const farOpen = () => {
  far = new RTCPeerConnection()
  early = []
  const stream = picture('🐰')
  stream.getTracks().forEach((track) => far.addTrack(track, stream))
}
/** With all its addresses inside, as one letter each would be too slow here. Phones send them one by one, as signs. */
const farDescribed = async () => {
  await far.setLocalDescription()
  await until(() => far.iceGatheringState === 'complete', 6_000).catch(() => {})
  return far.localDescription.sdp
}
const farDescribe = async (description) => {
  await far.setRemoteDescription(description)
  for (const candidate of early.splice(0)) await far.addIceCandidate(candidate)
}
let farAnswers = true
let working = false
setInterval(async () => {
  if (working) return
  working = true
  for (let message; (message = calls.shift());) {
    seen.push(message)
    if (message.type === 'ring' && farAnswers) {
      farOpen()
      await farQueue({ type: 'accept' })
    }
    if (message.type === 'accept') {
      farOpen()
      await farQueue({ type: 'offer', sdp: await farDescribed() })
    }
    if (message.type === 'offer') {
      await farDescribe({ type: 'offer', sdp: message.sdp })
      await farQueue({ type: 'answer', sdp: await farDescribed() })
      await farQueue({ type: 'camera', on: true, screen: false })
    }
    if (message.type === 'answer') {
      await farDescribe({ type: 'answer', sdp: message.sdp })
      await farQueue({ type: 'camera', on: true, screen: false })
    }
    if (message.type === 'ice') {
      const candidate = { sdpMid: message.mid, sdpMLineIndex: message.index, candidate: message.candidate }
      if (far?.signalingState === 'closed') continue // Safari would never answer
      if (far?.remoteDescription) await far.addIceCandidate(candidate).catch(() => {})
      else early.push(candidate)
    }
    if (message.type === 'end') far?.close()
  }
  working = false
}, 30)
await phone('calls on')
const connected = async () => {
  const start = performance.now()
  await until(() => far?.connectionState === 'connected' && $('theirs').videoWidth > 0 && !$('callText').textContent, 25_000).catch((error) => {
    const place = `far ${far?.connectionState}, words "${$('callText').textContent}", picture ${$('theirs').videoWidth}, came ${seen.map(({ type }) => type)}, toast ${toasts.at(-1)}`
    throw new Error(`${error.message.slice(0, 16)}: ${place}`)
  })
  return `picture after ${Math.round(performance.now() - start)} ms`
}
await check('camera and microphone open', async () => {
  const start = performance.now()
  const stream = await Promise.race([navigator.mediaDevices.getUserMedia({ audio: true, video: true }), nap(15_000)])
  need(stream, 'no answer within 15 s')
  stream.getTracks().forEach((track) => track.stop())
  return `${Math.round(performance.now() - start)} ms`
})
await check('call from the web', async () => {
  click('camera')
  return connected()
})
await check('in the call: feelings, camera off and on, microphone off', async () => {
  await nap(2_600)
  drawn = 0
  await phone('signal {"type":"react","what":"LOVE"}')
  await until(() => drawn > 5)
  seen.length = 0
  click('camera')
  await until(() => seen.some(({ type, on }) => type === 'camera' && !on))
  click('camera')
  await until(() => seen.some(({ type, on }) => type === 'camera' && on))
  click('mic')
  need($('mic').ariaLabel.includes('Turn on'), $('mic').ariaLabel)
  await phone('signal {"type":"camera","on":false}')
  await until(() => $('callText').textContent === 'Their camera is off')
})
await check('the web hangs up', async () => {
  click('hang')
  await until(() => seen.some(({ type }) => type === 'end'))
  need($('call').hidden, 'the picture stays')
})
await check('call from the phone, answered', async () => {
  await phone('signal {"type":"ring","number":1}')
  await until(() => !$('ringing').hidden)
  click('pickUp')
  return connected()
})
await check('the phone hangs up', async () => {
  far.close()
  await phone('signal {"type":"end"}')
  await until(() => $('call').hidden && $('hang').hidden)
})
await check('call from the phone, refused', async () => {
  await phone('signal {"type":"ring","number":1}')
  await until(() => !$('ringing').hidden)
  seen.length = 0
  click('notNow')
  await until(() => seen.some(({ type }) => type === 'end'))
})
await check('call from the web, refused', async () => {
  farAnswers = false
  click('camera')
  await until(() => seen.some(({ type }) => type === 'ring'), 12_000)
  await phone('signal {"type":"end"}')
  await toasted('can’t talk right now')
  need($('call').hidden, 'still calling')
})
await phone('calls off')
await check('in step after the calls', async () => {
  if (video.paused) await phone('play')
  await phone('seek 15000')
  await until(() => !video.paused && video.currentTime > 15 && video.currentTime < 30)
  return inStep()
})

// ---- Leaving and coming back
await check('the phone leaves: the web goes on', async () => {
  await phone('leave')
  await until(() => $('status').textContent.startsWith('Your bunny hopped off. The movie goes on'))
  const at = video.currentTime
  await nap(1_200)
  need(video.currentTime > at + 0.8, 'the movie stopped')
})
await check('the phone comes back at the same spot', async () => {
  await phone('join')
  await until(async () => (await room()).playing)
  return inStep()
})
await check('the web leaves: the phone sees it', async () => {
  click('leave')
  await until(async () => !(await room()).partnerHere)
})
await check('the web comes back at the same spot', async () => {
  await phone('act {"type":"state","playing":false,"position":40000}')
  await until(() => $('go').textContent === 'Hop in', 14_000)
  click('go')
  const start = performance.now()
  await until(() => !$('status').textContent.includes('Connecting'), 14_000)
  const took = Math.round(performance.now() - start)
  await until(async () => (await room()).partnerDuration, 14_000)
  need(!(await room()).playing && (await room()).position === 40_000, 'the newcomer moved the movie')
  // The phone was watching alone meanwhile, and says where, as phones do.
  await phone('act {"type":"state","playing":true,"position":45000}')
  await until(() => !video.paused && video.currentTime > 45)
  return `connected after ${took} ms, ${await inStep()}`
})

// ---- Asleep
await check('asleep on the web: pauses for both and tells the phone', async () => {
  await phone('heard')
  Object.defineProperty(video, 'duration', { get: () => 7_200, configurable: true })
  awake.lastSign -= 91 * 60_000
  await until(() => !$('still').hidden)
  awake.askedAt -= 91_000
  await until(() => video.paused)
  delete video.duration
  need($('status').textContent.includes('Paused at'), $('status').textContent)
  const heard = await phone('heard')
  need(heard.some(({ type, at }) => type === 'asleep' && at > 40_000), JSON.stringify(heard))
  need(!(await room()).playing, 'the phone plays on')
})
await check('asleep on the phone: the web says so', async () => {
  await phone('play')
  await until(() => !video.paused)
  await phone('signal {"type":"asleep","at":52000}')
  await phone('pause')
  await until(() => $('status').textContent.includes('may have fallen asleep'))
  await phone('play')
  await until(() => !video.paused && !$('status').textContent.includes('asleep'))
})

// ---- Losing the network
await check('the phone loses its network: the web says so and goes on', async () => {
  toasts.push('seen')
  await phone('seek 5000')
  await until(() => video.currentTime > 5 && video.currentTime < 20)
  write('!die 17') // it can't answer any more
  const start = performance.now()
  await until(() => $('status').textContent.startsWith('Your bunny hopped off'), 25_000)
  need(!video.paused, 'the movie stopped')
  return `after ${Math.round(performance.now() - start)} ms`
})
await check('the phone is back, and both are in step', async () => {
  const start = performance.now()
  await until(async () => toasts.at(-1) === 'Snuggled up together 🩵' && (toasts.push('seen'), true), 40_000)
  const back = Math.round(performance.now() - start)
  await until(async () => (await room()).playing, 14_000)
  return `back after ${back} ms, ${await inStep()}`
})

// ---- The end
await check('the end, on both sides', async () => {
  await phone('seek 86500')
  await until(() => !$('goodbye').hidden, 9_000)
  need($('watched').textContent === 'You two watched My copy together. Nose boop!', $('watched').textContent)
})
await check('watch again, for both', async () => {
  click('again')
  await until(() => $('goodbye').hidden && !video.paused && video.currentTime < 5)
  await until(async () => (await room()).position < 5_000 && (await room()).playing)
})
return lines.join('\n')
