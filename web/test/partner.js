const room = location.hash.slice(1)
const id = '00000000-0000-4000-8000-00000000000f'
const base = `/relay/rooms/${room}/${id}`
const log = (...words) => (document.getElementById('log').textContent += `${words.join(' ')}\n`)
const send = (type, more = {}) => fetch(`${base}/signals`, { method: 'POST', body: JSON.stringify({ type, ...more }) })
const act = (action) => fetch(base, { method: 'POST', body: JSON.stringify(action), headers: { 'Content-Type': 'application/json' } })

const canvas = document.getElementById('rabbit')
const ink = canvas.getContext('2d')
setInterval(() => {
  ink.fillStyle = '#d9c9b4'
  ink.fillRect(0, 0, 640, 480)
  ink.font = '300px sans-serif'
  ink.textAlign = 'center'
  ink.fillText('🐰', 320 + 20 * Math.sin(Date.now() / 500), 350)
}, 40)
const stream = canvas.captureStream(25)

let line = null
let early = []
let calling = false
function open() {
  line = new RTCPeerConnection()
  stream.getTracks().forEach((track) => line.addTrack(track, stream))
  line.onicecandidate = ({ candidate }) => candidate?.candidate
    && send('ice', { mid: candidate.sdpMid, index: candidate.sdpMLineIndex, candidate: candidate.candidate })
  line.ontrack = ({ streams }) => (document.getElementById('theirs').srcObject = streams[0])
  line.onconnectionstatechange = () => log('call:', line.connectionState)
}
async function offer() {
  await line.setLocalDescription()
  send('offer', { sdp: line.localDescription.sdp })
}
async function described(description) {
  await line.setRemoteDescription(description)
  for (const candidate of early.splice(0)) await line.addIceCandidate(candidate)
}
async function receive(message) {
  const { type } = message
  if (type !== 'ice') log('got', JSON.stringify(message).slice(0, 90))
  if (type === 'ring') {
    open()
    send('accept')
  }
  if (type === 'accept' && calling) {
    open()
    await offer()
  }
  if (type === 'offer') {
    await described({ type, sdp: message.sdp })
    await line.setLocalDescription()
    send('answer', { sdp: line.localDescription.sdp })
    send('camera', { on: true, screen: false })
  }
  if (type === 'answer') {
    await described({ type, sdp: message.sdp })
    send('camera', { on: true, screen: false })
  }
  if (type === 'ice') {
    const candidate = { sdpMid: message.mid, sdpMLineIndex: message.index, candidate: message.candidate }
    if (line?.remoteDescription) await line.addIceCandidate(candidate)
    else early.push(candidate)
  }
  if (type === 'react') setTimeout(() => send('react', { what: message.what }), 500)
  if (type === 'end') line?.close()
}
document.getElementById('ring').onclick = () => {
  calling = true
  send('ring', { number: 1 })
}
document.getElementById('end').onclick = () => {
  send('end')
  line?.close()
}

await fetch(base)
await act({ type: 'ready', duration: 90000, position: 0 })
log('in the room')
;(async () => {
  for (let seq = 0; ;) seq = (await (await fetch(`${base}?since=${seq}`)).json()).seq
})()
for (let after = 0; ;) {
  for (const signal of await (await fetch(`${base}/signals/${after}`)).json()) {
    after = Math.max(after, signal.id)
    await receive(JSON.parse(signal.text))
  }
}
