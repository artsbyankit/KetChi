// The test round: node round.mjs safari|chrome|firefox 1|2 PROGRAM FOLDER [KIT]
// PROGRAM is rust/link's `phone` example, built. The page is served by serve.js. Prints one line for each check.
import { spawn } from 'node:child_process'
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { nap, Phone } from './phone.mjs'

const [engine, part, program, folder, kit] = process.argv.slice(2)
const here = dirname(fileURLToPath(import.meta.url))
const page = process.env.PAGE ?? 'http://localhost:4180/'
mkdirSync(folder, { recursive: true })
const phone = new Phone(program, join(folder, 'phone'), join(here, '../public/demo/sample.mp4'))
await nap(1_200)
phone.type('forget')
await nap(300)
phone.type('new')
while (!phone.code) await nap(50)
await nap(2_000)
const steps = `const CODE=${JSON.stringify(phone.code)}, ENGINE=${JSON.stringify(engine)}, PART=${Number(part)};
const all = (async () => { ${readFileSync(process.env.STEPS ?? join(here, 'steps.js'), 'utf8')} })().catch((error) => roundLines.join('\\n') + '\\nSTOPPED ' + error);
const late = new Promise((resolve) => setTimeout(() => resolve(roundLines.join('\\n') + '\\nSTOPPED too long'), 240000));
return Promise.race([all, late])`

const LONGEST = 255_000
let browser
const talk = async (address, make) => {
  const socket = new WebSocket(address)
  await new Promise((resolve, reject) => Object.assign(socket, { onopen: resolve, onerror: reject }))
  const waiting = {}
  let number = 0
  socket.onmessage = ({ data }) => {
    const message = JSON.parse(data)
    waiting[message.id]?.(message)
  }
  return make((message) => new Promise((resolve) => {
    waiting[++number] = resolve
    socket.send(JSON.stringify({ id: number, ...message }))
  }))
}

const engines = {
  async safari() {
    const file = join(folder, 'steps.js')
    writeFileSync(file, steps)
    browser = spawn(kit, [page, '844', '390', 'dark', file, join(folder, 'end.png')], { env: { ...process.env, LIMIT: '262' } })
    let said = ''
    browser.stdout.on('data', (data) => (said += data))
    await new Promise((resolve) => browser.on('exit', resolve))
    return said.replace(/^0 /, '')
  },
  async chrome() {
    browser = spawn('/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', [
      '--headless=new', `--user-data-dir=${join(folder, 'profile')}`, '--remote-debugging-port=0', '--window-size=844,390', '--no-first-run',
      '--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--mute-audio', 'about:blank',
    ])
    const address = await new Promise((resolve) => browser.stderr.on('data', (data) => {
      const found = String(data).match(/ws:\/\/\S+/)
      if (found) resolve(found[0])
    }))
    return talk(address, async (send) => {
      const { result: { targetId } } = await send({ method: 'Target.createTarget', params: { url: page } })
      const { result: { sessionId } } = await send({ method: 'Target.attachToTarget', params: { targetId, flatten: true } })
      await nap(1_000)
      const expression = `(async()=>{${steps}})()`
      const answer = await send({ sessionId, method: 'Runtime.evaluate', params: { expression, awaitPromise: true, userGesture: true, returnByValue: true } })
      const said = answer.result?.result?.value ?? JSON.stringify(answer)
      phone.leftAt = Date.now()
      await send({ method: 'Target.closeTarget', params: { targetId } })
      return said
    })
  },
  async firefox() {
    const profile = join(folder, 'profile')
    mkdirSync(profile, { recursive: true })
    writeFileSync(join(profile, 'user.js'), 'user_pref("media.navigator.streams.fake", true);\nuser_pref("media.navigator.permission.disabled", true);\n')
    browser = spawn('/Applications/Firefox.app/Contents/MacOS/firefox', ['--headless', '--no-remote', '--profile', profile, '--remote-debugging-port', String(9550 + Number(part))])
    for (let tries = 0; ; tries++) {
      await nap(500)
      try {
        return await talk(`ws://127.0.0.1:${9550 + Number(part)}/session`, async (send) => {
          await send({ method: 'session.new', params: { capabilities: {} } })
          const { result: { contexts: [{ context }] } } = await send({ method: 'browsingContext.getTree', params: {} })
          await send({ method: 'browsingContext.navigate', params: { context, url: page, wait: 'complete' } })
          const expression = `(async()=>{${steps}})()`
          const answer = await send({ method: 'script.evaluate', params: { expression, target: { context }, awaitPromise: true, userActivation: true } })
          const said = answer.result?.result?.value ?? JSON.stringify(answer)
          phone.leftAt = Date.now()
          await send({ method: 'browsingContext.navigate', params: { context, url: 'about:blank', wait: 'none' } })
          return said
        })
      } catch (error) {
        if (tries > 40) throw error
      }
    }
  },
}

const said = await Promise.race([engines[engine](), nap(LONGEST).then(() => 'too long')])
console.log(`${engine} ${part}: phone saw ${phone.pictures.join(' / ')}`)
console.log(said)
if (phone.leftAt) {
  while (phone.snapshot.partnerHere && Date.now() - phone.leftAt < 25_000) await nap(50)
  console.log(phone.snapshot.partnerHere ? 'BAD' : 'ok ', 'the page is closed: the phone notices after', Date.now() - phone.leftAt, 'ms')
}
browser.kill()
phone.process.kill('SIGKILL')
process.exit()
