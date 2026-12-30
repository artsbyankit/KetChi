// The video call. Picture and sound go straight to the phone; the messages that set it up are those of
// Call.kt in the Android app, and travel on the encrypted connection.
import { Talk } from './talk.js'

const HEAR_MS = 150
const RING_MS = 45_000
const AWAY_MS = 6_000
const GIVE_UP_MS = 45_000

/**
 * Whether this browser can really send H.264. Some say so and then send nothing, and the partner sees black. A tiny call
 * with ourselves shows it, while the other phone is still ringing.
 */
let h264 = null
const canSendH264 = () => (h264 ??= tryH264().catch(() => false))
async function tryH264() {
  const codecs = RTCRtpReceiver.getCapabilities?.('video')?.codecs.filter(({ mimeType }) => /h264/i.test(mimeType))
  if (!codecs?.length) return false
  const canvas = document.createElement('canvas')
  canvas.width = 640
  canvas.height = 480
  const ink = canvas.getContext('2d')
  const moves = setInterval(() => {
    ink.fillStyle = `hsl(${Date.now() % 360} 50% 50%)`
    ink.fillRect(0, 0, 640, 480)
  }, 40)
  const [here, there] = [new RTCPeerConnection(), new RTCPeerConnection()]
  try {
    here.onicecandidate = ({ candidate }) => candidate && there.addIceCandidate(candidate).catch(() => {})
    there.onicecandidate = ({ candidate }) => candidate && here.addIceCandidate(candidate).catch(() => {})
    const sender = here.addTrack(canvas.captureStream(25).getVideoTracks()[0])
    here.getTransceivers()[0].setCodecPreferences(codecs)
    await here.setLocalDescription()
    await there.setRemoteDescription(here.localDescription)
    await there.setLocalDescription()
    await here.setRemoteDescription(there.localDescription)
    for (let tries = 0; tries < 25; tries++) {
      await new Promise((resolve) => setTimeout(resolve, 100))
      for (const report of (await sender.getStats()).values()) {
        if (report.type === 'outbound-rtp' && report.framesEncoded > 2) return true
      }
    }
    return false
  } finally {
    clearInterval(moves)
    here.close()
    there.close()
  }
}

export class Call {
  /** `on` has: changed(), problem(words), theirs(stream), ours(stream), talking(on). */
  constructor(send, iceServers, on) {
    this.sendText = send
    this.iceServers = iceServers
    this.on = on
    // If both call at the same moment, the higher number goes first.
    this.number = crypto.getRandomValues(new Int32Array(1))[0]
    this.reset()
  }

  reset() {
    this.state = 'none'
    this.line = null
    this.stream = null
    this.early = []
    this.microphoneOn = true
    this.cameraOn = true
    this.seesPartner = false
    this.partnerShares = false
    this.waitingSince = 0
    this.awaySince = 0
    this.lostAt = 0
    this.talking = false
  }

  send(type, more = {}) {
    this.sendText(JSON.stringify({ type, ...more }))
  }

  show(state) {
    this.state = state
    this.on.changed()
  }

  /** Asks for camera and microphone right away, while the tap still counts for the browser. */
  async film() {
    const sound = { echoCancellation: true, noiseSuppression: true, autoGainControl: true }
    const picture = { facingMode: 'user', width: { ideal: 1280 }, height: { ideal: 720 }, frameRate: { ideal: 30 } }
    const ask = (video) => navigator.mediaDevices.getUserMedia({ audio: sound, video })
    try {
      this.stream = await ask(picture)
    } catch {
      try {
        this.stream = await ask(false)
        this.cameraOn = false
      } catch {
        this.on.problem('KetChi needs the microphone for calls. You can allow it in your browser’s settings.')
        return false
      }
    }
    this.on.ours(this.stream)
    return true
  }

  async start() {
    if (this.state !== 'none') return
    this.show('calling')
    canSendH264()
    if (!(await this.film())) return this.close()
    if (this.state !== 'calling') return this.close()
    this.waitingSince = Date.now()
    this.send('ring', { number: this.number })
  }

  async answer() {
    if (this.state !== 'ringing') return
    this.show('connecting')
    if (!(await this.film())) return this.end()
    if (this.state !== 'connecting') return
    await this.open(false)
    this.send('accept')
  }

  end() {
    if (this.state !== 'none') this.send('end')
    this.close()
  }

  close() {
    clearInterval(this.hearing)
    if (this.talking) this.on.talking(false)
    this.line?.close()
    this.stream?.getTracks().forEach((track) => track.stop())
    this.reset()
    this.on.theirs(null)
    this.on.ours(null)
    this.on.changed()
  }

  /** Call this about ten times a second. */
  follow(partnerIsHere) {
    const now = Date.now()
    if (partnerIsHere) this.awaySince = 0
    else this.awaySince ||= now
    const gone = this.awaySince && now - this.awaySince > AWAY_MS
    const waited = this.waitingSince && now - this.waitingSince
    if (this.state === 'reconnecting' && gone) this.close()
    if (this.state === 'ringing' && (gone || waited > RING_MS + AWAY_MS)) this.close()
    if (this.state === 'calling' && waited && (gone || waited > RING_MS)) {
      this.end()
      this.on.problem('No answer. You can leave a little note instead.')
    }
    if (this.lostAt && now - this.lostAt > GIVE_UP_MS) {
      this.end()
      this.on.problem('The call was lost. You can start it again.')
    }
  }

  async open(offers) {
    this.offers = offers
    this.show('connecting')
    this.lostAt = Date.now()
    const [iceServers, usesH264] = await Promise.all([this.iceServers(), canSendH264()])
    const line = new RTCPeerConnection({ iceServers })
    if (this.state !== 'connecting') return line.close()
    this.line = line
    this.listen(line)
    line.onicecandidate = ({ candidate }) => {
      if (!candidate?.candidate) return
      this.send('ice', { mid: candidate.sdpMid, index: candidate.sdpMLineIndex, candidate: candidate.candidate })
    }
    line.ontrack = ({ streams, track }) => this.on.theirs(streams[0] ?? new MediaStream([track]))
    line.onconnectionstatechange = () => this.lineChanged(line)
    this.stream.getTracks().forEach((track) => line.addTrack(track, this.stream))
    if (!this.cameraOn && offers) line.addTransceiver('video', { direction: 'recvonly' })
    // Every phone has a chip for H.264, which keeps it cool. Next comes VP8, which works everywhere. H.265 is left out:
    // Safari would take it before VP8, and then not every partner sees something.
    const good = usesH264 ? ['video/H264', 'video/VP8'] : ['video/VP8']
    const place = ({ mimeType }) => (good.indexOf(mimeType) + 1 || good.length + 1)
    const codecs = RTCRtpReceiver.getCapabilities?.('video')?.codecs
      .filter(({ mimeType }) => mimeType !== 'video/H265' && (usesH264 || mimeType !== 'video/H264'))
      .sort((a, b) => place(a) - place(b))
    if (codecs) {
      for (const transceiver of line.getTransceivers()) {
        if (transceiver.receiver.track.kind === 'video') transceiver.setCodecPreferences?.(codecs)
      }
    }
    if (offers) await this.offer()
  }

  /** Tells when somebody speaks, and when they have stopped. */
  listen(line) {
    const talk = new Talk()
    clearInterval(this.hearing)
    this.hearing = setInterval(async () => {
      const reports = [...(await line.getStats()).values()].filter(({ kind }) => kind === 'audio')
      if (line !== this.line) return
      const level = (type) => reports.find((report) => report.type === type)?.audioLevel ?? 0
      // While the microphone is off, it keeps the last level it had.
      const now = talk.hear(this.microphoneOn ? level('media-source') : 0, level('inbound-rtp'))
      if (now === this.talking) return
      this.talking = now
      this.on.talking(now)
    }, HEAR_MS)
  }

  async offer(options) {
    await this.line.setLocalDescription(await this.line.createOffer(options))
    this.send('offer', { sdp: this.line.localDescription.sdp })
  }

  lineChanged(line) {
    if (line !== this.line) return
    if (line.connectionState === 'connected') {
      this.lostAt = 0
      this.show('on')
      this.send('size', { height: 720, fps: 30 })
    } else if (['disconnected', 'failed'].includes(line.connectionState)) {
      this.lostAt ||= Date.now()
      this.show('reconnecting')
      if (line.connectionState === 'failed') this.connectAgain()
    }
  }

  connectAgain() {
    if (!this.line) return
    if (this.offers) this.offer({ iceRestart: true })
    else this.send('again')
  }

  sayCamera() {
    this.send('camera', { on: this.cameraOn, screen: false })
  }

  /** Returns false for messages that are not about the call. */
  async receive(message) {
    switch (message.type) {
      case 'ring':
        if (this.state === 'calling') await this.open(this.number > message.number)
        else {
          if (this.state !== 'none') this.close()
          this.waitingSince = Date.now()
          this.show('ringing')
          canSendH264()
        }
        return true
      case 'accept':
        if (this.state === 'calling') await this.open(true)
        return true
      case 'end': {
        const refused = this.state === 'calling'
        this.close()
        if (refused) this.on.problem('Your bunny can’t talk right now.')
        return true
      }
      case 'offer':
        if (!this.line) return true
        await this.line.setRemoteDescription({ type: 'offer', sdp: message.sdp })
        await this.takeEarly()
        await this.line.setLocalDescription(await this.line.createAnswer())
        this.send('answer', { sdp: this.line.localDescription.sdp })
        this.sayCamera()
        return true
      case 'answer':
        if (!this.line) return true
        await this.line.setRemoteDescription({ type: 'answer', sdp: message.sdp })
        await this.takeEarly()
        this.sayCamera()
        return true
      case 'ice': {
        const candidate = { sdpMid: message.mid, sdpMLineIndex: message.index, candidate: message.candidate }
        if (this.line?.remoteDescription) await this.line.addIceCandidate(candidate).catch(() => {})
        else this.early.push(candidate)
        return true
      }
      case 'again':
        this.connectAgain()
        return true
      case 'camera':
        this.seesPartner = message.on === true
        this.partnerShares = this.seesPartner && message.screen === true
        this.on.changed()
        return true
      case 'size':
        await this.fit(message.height, message.fps)
        return true
      default:
        return false
    }
  }

  async takeEarly() {
    const early = this.early
    this.early = []
    for (const candidate of early) await this.line.addIceCandidate(candidate).catch(() => {})
  }

  /** Sends no more than the partner's phone shows. */
  async fit(height, fps) {
    const sender = this.line?.getSenders().find((sender) => sender.track?.kind === 'video')
    if (!sender) return
    const settings = sender.getParameters()
    // The short side counts: a phone held upright films taller than wide.
    const { width = 1280, height: tall = 720 } = sender.track.getSettings()
    const ours = Math.min(width, tall)
    for (const encoding of settings.encodings ?? []) {
      encoding.scaleResolutionDownBy = Math.max(1, ours / Math.min(Math.max(height, 180), 1080))
      encoding.maxFramerate = Math.min(Math.max(fps, 5), 30)
      encoding.maxBitrate = height <= 180 ? 200_000 : height <= 540 ? 1_600_000 : 3_000_000
    }
    await sender.setParameters(settings).catch(() => {})
  }

  switchMicrophone() {
    this.microphoneOn = !this.microphoneOn
    this.stream?.getAudioTracks().forEach((track) => (track.enabled = this.microphoneOn))
    this.on.changed()
  }

  switchCamera() {
    if (!this.stream?.getVideoTracks().length) return this.on.problem('KetChi can’t use the camera.')
    this.cameraOn = !this.cameraOn
    this.stream.getVideoTracks().forEach((track) => (track.enabled = this.cameraOn))
    this.sayCamera()
    this.on.changed()
  }
}
