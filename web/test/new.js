// What came to the web with 0.2.3, through the real connection. It needs the beginning of steps.js up to "phone says Yes":
//   (sed '/^await check(.connect: the phone says No/,$d' steps.js; cat new.js) > all.js; STEPS=all.js node round.mjs chrome 1 …
await check('connect', async () => {
  for (const answer of ['No', 'Yes']) {
    await connect()
    await until(() => $('pictures').textContent, 40_000)
    if (answer === 'No') {
      await until(() => $('pairText').textContent.includes('tapped No'), 20_000)
      click('pairAgain')
      click('pairBack')
    } else await until(() => $('pill').textContent.includes('is here'), 25_000)
  }
})
video.muted = true
let print = ''
await check('a secret hidden before the movie: nothing shows', async () => {
  const film = await (await fetch('demo/sample.mp4')).arrayBuffer()
  give($('movieFile'), 'Film.mp4', film, 'video/mp4')
  await until(() => $('movieName').textContent === 'Film')
  print = (await until(async () => (await phone('plan')).partner?.movie)).fingerprint
  const note = { at: 6_000, duration: 1, print, words: 'You found me', voice: '' }
  await phone(`letter ${JSON.stringify({ id: 'secret-1', kind: 'secret', text: JSON.stringify(note), about: '' })}`)
  await phone(`letter ${JSON.stringify({ id: 'secret-2', kind: 'secret', text: JSON.stringify({ ...note, print: 'another', words: 'Wrong movie' }), about: '' })}`)
  await until(async () => (await store.get('secrets'))?.theirs.length === 2)
  need(!toasts.some((toast) => /secret|found/i.test(toast)) && !letters.length, 'it was given away')
})
await check('in the movie together', async () => {
  await phone('join')
  click('go')
  await until(async () => (await room()).partnerHere, 12_000)
  await until(() => toasts.some((toast) => toast.includes('Snuggled up')), 15_000)
  await phone('play')
  await until(() => !video.paused && video.currentTime > 0.5)
  return inStep(200)
})
await check('the secret opens at its scene, and the phone hears of it', async () => {
  await until(() => !$('secretCard').hidden, 14_000)
  need($('secretCard').textContent.includes('You found me'), $('secretCard').textContent)
  const at = video.currentTime
  click('secretCard')
  await until(async () => (await phone('letters')).some(({ kind, about }) => kind === 'secretFound' && about === 'secret-1'))
  need((await store.get('secrets')).theirs.length === 1, 'the other one is gone too')
  return `at ${at.toFixed(1)} s`
})
await check('ours arrives as a letter the phone understands, and "found" makes it a message', async () => {
  click('openChat')
  click('secret')
  $('secretPlace').value = 50
  $('secretWords').value = 'Psst from the browser'
  $('secretForm').requestSubmit()
  const letter = await until(async () => (await phone('letters')).find(({ kind }) => kind === 'secret'))
  const note = JSON.parse(letter.text)
  need(note.at === 50_000 && note.print === print && note.words === 'Psst from the browser' && note.voice === '' && Math.abs(note.duration - 90_000) < 500, letter.text)
  need(!(await store.get('chat')).some(({ words }) => words === note.words), 'it is in the chat too early')
  await phone(`letter ${JSON.stringify({ id: 'found-01', kind: 'secretFound', text: '', about: letter.id })}`)
  await toasted('found your secret note')
  await until(async () => (await store.get('chat')).some(({ words, ours }) => ours && words === note.words))
  click('chatClose')
})
await check('holding hands both ways', async () => {
  await nap(500) // the chat is still sliding away
  $('stage').setPointerCapture = () => {}
  const box = $('stage').getBoundingClientRect()
  const finger = (kind, x, y) => video.dispatchEvent(new PointerEvent(kind, { bubbles: true, isPrimary: true, pointerId: 1, button: 0, clientX: box.x + box.width * x, clientY: box.y + box.height * y }))
  await phone('heard')
  let beats = 0
  navigator.vibrate = (what) => (Array.isArray(what) && beats++, true)
  finger('pointerdown', 0.5, 0.5)
  await nap(700)
  await phone('signal {"type":"hand","x":520,"y":520,"on":true}')
  await until(() => beats > 1)
  finger('pointerup', 0.5, 0.5)
  const told = (await phone('heard')).filter(({ type }) => type === 'hand')
  need(told.length > 1 && Math.abs(told[0].x - 500) < 5 && Math.abs(told[0].y - 500) < 5, JSON.stringify(told.slice(0, 3)))
  need(told.at(-1).on === false || (await phone('heard')).some(({ type, on }) => type === 'hand' && !on), 'it never let go')
  return `${told.length} signs, ${beats} heartbeats`
})
await check('a message spoken at a TV', async () => {
  for (let twice = 0; twice < 2; twice++) await phone('signal {"type":"chat","id":"tv-1","words":"Hello from the TV"}')
  await until(async () => (await store.get('chat')).some(({ words }) => words === 'Hello from the TV'))
  await nap(500)
  need((await store.get('chat')).filter(({ words }) => words === 'Hello from the TV').length === 1, 'it came twice')
})
await check('unknown and broken signs do no harm', async () => {
  for (const sign of ['{"type":"lighter?"}', '{"type":"introduce"}', '{"type":"hand"}', '{"type":"chat"}', '{"type":"draw","points":[1],"ends":true}']) await phone(`signal ${sign}`)
  await phone('letter {"id":"odd-1","kind":"secret","text":"{","about":""}')
  return inStep(200)
})
await check('hop back in, and putting it away', async () => {
  await phone('seek 45000')
  await until(() => video.currentTime > 44)
  click('leave')
  await until(() => $('carry').hidden && !document.body.classList.contains('watching'))
  click('carryOff')
  await until(async () => (await store.get('places')).length === 0)
})
await check('a pause stops both even if their movies are not equally long', async () => {
  await phone('leave')
  await phone('join')
  await phone('act {"type":"ready","duration":84000,"position":0}')
  click('go')
  await until(async () => (await room()).partnerHere && $('status').textContent.includes('different movies'), 12_000)
  await phone('play')
  await until(() => !video.paused && video.currentTime > 0.5)
  await phone('pause')
  await nap(2_500)
  need(video.paused, 'the page plays on alone')
  need($('status').hidden, $('status').textContent)
  const before = video.currentTime
  await phone('play')
  await until(() => !video.paused && video.currentTime > before + 0.5)
  return inStep(200)
})
return lines.join('\n')
