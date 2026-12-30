// Plays the letters and the "I'm online" of an Android KetChi on the test phone's relay:
//   node test/letters.js http://127.0.0.1:PORT ROOMCODE [film.mp4]
// It says hello, confirms every letter, gives the first one a heart and answers it. With a film it offers the
// same file, so that the first screen says "You're both ready".
const crypto = require('node:crypto')
const fs = require('node:fs')

const [address, room, film] = process.argv.slice(2)
const id = '00000000-0000-4000-8000-00000000000f'
const post = (path, body) => fetch(address + path, {
  method: 'POST', body: JSON.stringify(body), headers: { 'Content-Type': 'application/json' },
})
const write = (letter) => post(`/mail/${room}/${id}`, letter)

// The same recipe as `fingerprint` in rust/client/src/plan.rs, written apart from the web app's.
function fingerprint(file) {
  const all = fs.readFileSync(file)
  const size = Buffer.alloc(8)
  size.writeBigUInt64LE(BigInt(all.length))
  const hash = crypto.createHash('sha256').update(size)
  const last = Math.max(0, all.length - 262144)
  for (let part = 0; part < 64; part++) {
    const from = Math.floor((last * part) / 63)
    hash.update(all.subarray(from, from + 262144))
  }
  return hash.digest('hex')
}
const movie = film ? { name: 'film.mkv', fingerprint: fingerprint(film), duration: 90000, height: 540, audioTracks: 0 } : null

let theirDate = null
const online = async () => {
  const answer = await post(`/plans/${room}/${id}`, { me: { zone: 'Europe/Paris', movie }, date: theirDate, watching: false })
  theirDate = null
  const plan = await answer.json()
  console.log('date:', plan.date && new Date(plan.date).toISOString())
  console.log('their movie:', plan.partner?.movie?.name, '| same file:', plan.partner?.movie?.fingerprint === movie?.fingerprint)
}

async function main() {
  online()
  setInterval(online, 10_000)
  await write({ hello: 1 })
  let after = 0
  let answered = false
  for (;;) {
    const mail = await (await fetch(`${address}/mail/${room}/${id}/${after}`)).json()
    for (const { id: number, text } of mail) {
      after = Math.max(after, number)
      const letter = JSON.parse(text)
      console.log(Date.now(), 'got', text)
      if (letter.hello) await write({ got: 'hello' })
      if (!letter.id) continue
      await write({ got: letter.id })
      if (letter.kind === 'next') {
        // Adds an idea of its own, and moves the date to a day later.
        await write({ id: 'bbbbbbb1', kind: 'next', text: 'Their idea', about: '' })
        theirDate = Date.now() + 26 * 3_600_000
        await online()
      }
      if (letter.kind !== 'say' || answered) continue
      answered = true
      await write({ id: 'aaaaaaa1', kind: 'love', text: 'on', about: letter.id })
      await write({ id: 'aaaaaaa2', kind: 'say', text: 'Hello from the phone 🩵', about: '' })
      await write({ id: 'aaaaaaa2', kind: 'say', text: 'Hello from the phone 🩵', about: '' }) // twice on purpose
    }
  }
}
main()
