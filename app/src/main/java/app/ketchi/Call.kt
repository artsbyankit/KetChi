package app.ketchi

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnection.PeerConnectionState
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStatsReport
import org.webrtc.RtpParameters
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.security.SecureRandom

enum class CallState { NONE, CALLING, RINGING, CONNECTING, ON, RECONNECTING }

/**
 * A video call between the two people in a party. The party only carries the messages that set it
 * up; picture and sound go straight from phone to phone, encrypted. Use it from the main thread.
 */
class Call(
    private val context: Context,
    private val party: Party,
    private val theirs: CallVideo,
    private val ours: CallVideo,
    private val changed: () -> Unit,
    private val photographed: () -> Unit,
) {
    var state = CallState.NONE
        private set(value) {
            if (field == value) return
            field = value
            if (value == CallState.CALLING || value == CallState.RINGING) waitingSince = SystemClock.elapsedRealtime()
            changed()
        }

    /** Since when one phone has been ringing for the other, and since when the partner has been away. */
    private var waitingSince = 0L
    private var awaySince = 0L

    /** Why a call didn't happen or stopped, as words to show. */
    var onProblem = { _: Int -> }
    /** The partner closed the movie, to talk. */
    var onFaces = {}

    /** The partner sent a feeling. This works without a video call too. */
    var onReaction = { _: Reaction -> }

    /** The chapters of the movie that the partner streams to us. */
    var onChapters = { _: String -> }
    var microphoneOn = true
        private set
    var cameraOn = true
        private set

    /** Whether the partner's camera is on. */
    var seesPartner = false
        private set

    private val main = Handler(Looper.getMainLooper())
    private val sound = context.getSystemService(AudioManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private var line: Line? = null

    /** If both call at the same moment, the higher number goes first. */
    private val number = SecureRandom().nextInt()

    fun start() {
        if (state != CallState.NONE) return
        send("ring") { put("number", number) }
        state = CallState.CALLING
    }

    fun answer() {
        if (state != CallState.RINGING) return
        open(offers = false)
        send("accept")
    }

    /** Hangs up, stops calling, or says "not now". */
    fun end() {
        if (state != CallState.NONE) send("end")
        close()
    }

    /** Without a message to the partner, for when the party itself is over. */
    fun close() {
        line?.close()
        line = null
        seesPartner = false
        microphoneOn = true
        cameraOn = true
        state = CallState.NONE
    }

    /** Call this about ten times a second. */
    fun follow(partnerIsHere: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (partnerIsHere) awaySince = 0 else if (awaySince == 0L) awaySince = now
        val gone = awaySince > 0 && now - awaySince > AWAY_MS
        if (state == CallState.RECONNECTING && gone) close() // their goodbye got lost
        if (state == CallState.RINGING && (gone || now - waitingSince > RING_MS + AWAY_MS)) close()
        if (state == CallState.CALLING && (gone || now - waitingSince > RING_MS)) {
            end()
            onProblem(R.string.call_no_answer)
        }
        party.takeSignals().forEach {
            try {
                receive(JSONObject(it))
            } catch (e: org.json.JSONException) {
                Log.w(TAG, "ignored a message", e)
            }
        }
    }

    fun switchMicrophone() {
        microphoneOn = !microphoneOn
        line?.microphone?.setEnabled(microphoneOn)
        changed()
    }

    fun switchCamera() {
        val line = line
        if (line != null && line.camera == null) return onProblem(R.string.call_no_camera)
        cameraOn = !cameraOn
        line?.showCamera(cameraOn)
        changed()
    }

    /** Collects a picture of everyone whose camera is on, and lets the partner know. */
    fun takeMoment(taken: (List<Bitmap>) -> Unit) {
        val videos = listOfNotNull(theirs.takeIf { seesPartner }, ours.takeIf { cameraOn })
        if (state != CallState.ON || videos.isEmpty()) return
        send("moment")
        val pictures = arrayOfNulls<Bitmap>(videos.size)
        videos.forEachIndexed { index, video ->
            video.nextPicture { picture ->
                main.post {
                    pictures[index] = picture
                    if (pictures.all { it != null }) taken(pictures.filterNotNull())
                }
            }
        }
    }

    /** Whether the partner sees what we see, instead of us. */
    var rearCamera = false

    fun turnCamera() = line?.camera?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
        override fun onCameraSwitchDone(front: Boolean) {
            main.post { rearCamera = !front }
        }

        override fun onCameraSwitchError(error: String?) {
            Log.w(TAG, "couldn't turn the camera: $error")
        }
    })

    val canTurnCamera get() = cameraOn && line?.camera != null

    /** Android doesn't let an app film from the background. */
    fun pauseCamera(pause: Boolean) {
        paused = pause
        line?.showCamera(cameraOn && !pause)
    }

    /** KetChi isn't on the screen. */
    private var paused = false

    /** Lets the partner know that we left KetChi for a moment, or are back. */
    fun sendAway(away: Boolean) = send("away") { put("on", away) }

    var onAway = { _: Boolean -> }

    fun showFaces() = send("faces")

    fun react(reaction: Reaction) = send("react") { put("what", reaction.name) }

    fun sendChapters(list: String) = send("chapters") { put("list", list) }

    /** How loud the partner is right now, from 0 to 1. */
    fun listen(heard: (Double) -> Unit) {
        line?.listen(heard)
    }

    private fun send(type: String, fill: JSONObject.() -> Unit = {}) =
        party.sendSignal(JSONObject().put("type", type).apply(fill).toString())

    private fun receive(message: JSONObject) {
        when (message.getString("type")) {
            "ring" -> when (state) {
                CallState.CALLING -> if (number > message.getInt("number")) open(offers = true) else open(offers = false)
                else -> {
                    close() // whatever call there was, the partner has started over
                    state = CallState.RINGING
                }
            }
            "accept" -> if (state == CallState.CALLING) open(offers = true)
            "end" -> {
                val refused = state == CallState.CALLING
                close()
                if (refused) onProblem(R.string.call_not_now)
            }
            "offer" -> line?.receiveOffer(message.getString("sdp"))
            "answer" -> line?.receiveAnswer(message.getString("sdp"))
            "ice" -> line?.receiveCandidate(
                IceCandidate(message.getString("mid"), message.getInt("index"), message.getString("candidate")),
            )
            "again" -> line?.connectAgain()
            "react" -> Reaction.entries.find { it.name == message.getString("what") }?.let(onReaction)
            "away" -> onAway(message.getBoolean("on"))
            "chapters" -> onChapters(message.getString("list"))
            "faces" -> if (state == CallState.ON) onFaces()
            "moment" -> if (state == CallState.ON) photographed()
            "camera" -> {
                seesPartner = message.getBoolean("on")
                changed()
            }
        }
    }

    private fun open(offers: Boolean) {
        state = CallState.CONNECTING
        line = Line(offers).also { if (offers) it.offer() }
    }

    /** The phone itself, headphones or a headset: wherever the partner's voice should come from. */
    fun routeVoice() {
        if (line == null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = sound.availableCommunicationDevices
            val best = devices.find { it.type in HEADPHONES }
                ?: devices.find { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: return
            if (sound.communicationDevice?.id != best.id) sound.setCommunicationDevice(best)
        } else {
            routeVoiceOnAndroid11()
        }
    }

    @Suppress("DEPRECATION") // the only way there
    private fun routeVoiceOnAndroid11() {
        val outputs = sound.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        val bluetooth = outputs.any { it == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        if (bluetooth != sound.isBluetoothScoOn) {
            if (bluetooth) sound.startBluetoothSco() else sound.stopBluetoothSco()
            sound.isBluetoothScoOn = bluetooth
        }
        val speaker = outputs.none { it in HEADPHONES }
        if (sound.isSpeakerphoneOn != speaker) sound.isSpeakerphoneOn = speaker
    }

    /** The connection of one call, from picking up to hanging up. */
    private inner class Line(private val offers: Boolean) {
        private val gl = EglBase.create()
        private val soundDevice = JavaAudioDeviceModule.builder(context).createAudioDeviceModule()
        private val factory: PeerConnectionFactory
        private val connection: PeerConnection
        private val microphoneSource: AudioSource
        val microphone: AudioTrack
        var camera: CameraVideoCapturer? = null
            private set
        private var cameraHelper: SurfaceTextureHelper? = null
        private var cameraSource: VideoSource? = null
        private var cameraTrack: VideoTrack? = null
        private var cameraSender: RtpSender? = null
        private var filming = false
        private val chooser = Native.qualityChooser()
        private var quality = emptyList<Int>()

        /** Candidates that arrived before the description they belong to. */
        private var early: MutableList<IceCandidate>? = mutableListOf()
        private var closed = false
        private var lostAt = SystemClock.elapsedRealtime() // until it connects

        private val check = object : Runnable {
            override fun run() {
                connection.getStats { report -> onMain { chooseQuality(report) } }
                if (lostAt > 0 && SystemClock.elapsedRealtime() - lostAt > GIVE_UP_MS) {
                    end()
                    return onProblem(R.string.call_lost)
                }
                main.postDelayed(this, CHECK_MS)
            }
        }

        init {
            sound.mode = AudioManager.MODE_IN_COMMUNICATION
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions(),
            )
            factory = PeerConnectionFactory.builder()
                .setAudioDeviceModule(soundDevice)
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(gl.eglBaseContext, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(gl.eglBaseContext))
                .createPeerConnectionFactory()
            val settings = PeerConnection.RTCConfiguration(iceServers()).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                // Moving from Wi-Fi to mobile data shouldn't end the call.
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            }
            connection = factory.createPeerConnection(settings, Observer())!!
            connection.setBitrate(150_000, 1_500_000, null)
            theirs.open(gl.eglBaseContext)
            ours.open(gl.eglBaseContext)

            microphoneSource = factory.createAudioSource(MediaConstraints())
            microphone = factory.createAudioTrack("microphone", microphoneSource)
            microphone.setEnabled(microphoneOn)
            connection.addTrack(microphone, listOf("us"))
            openCamera()
            preferHardwareCodec()
            main.postDelayed(check, CHECK_MS)
            routeVoice()
        }

        private fun iceServers(): List<PeerConnection.IceServer> {
            val servers = JSONArray(party.iceServers())
            // One wrong address would make WebRTC refuse all of them.
            val good = List(servers.length(), servers::getJSONObject)
                .filter { it.getString("url").matches(Regex("(stun|turn|turns):.+")) }
            return good.map { server ->
                PeerConnection.IceServer.builder(server.getString("url"))
                    .setUsername(server.getString("username"))
                    .setPassword(server.getString("password"))
                    .createIceServer()
            }
        }

        private fun openCamera() {
            val cameras = Camera2Enumerator(context)
            val name = cameras.deviceNames.find { cameras.isFrontFacing(it) != rearCamera } ?: cameras.deviceNames.firstOrNull()
            val allowed = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            if (name == null || !allowed) {
                cameraOn = false
                val receive = RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
                if (offers) connection.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, receive)
                return
            }
            val capturer = cameras.createCapturer(name, CameraTrouble())
            val helper = SurfaceTextureHelper.create("camera", gl.eglBaseContext)
            val source = factory.createVideoSource(false)
            capturer.initialize(helper, context, source.capturerObserver)
            source.adaptOutputFormat(1280, 720, 30) // until the connection has been measured
            val track = factory.createVideoTrack("camera", source)
            track.addSink(ours)
            camera = capturer
            cameraHelper = helper
            cameraSource = source
            cameraTrack = track
            cameraSender = connection.addTrack(track, listOf("us"))
            showCamera(cameraOn && !paused)
        }

        /** Every phone has a chip for H.264, which keeps 60 pictures a second cool. */
        private fun preferHardwareCodec() {
            val video = MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO
            val codecs = factory.getRtpSenderCapabilities(video).codecs
                .sortedBy { if (it.name.equals("H264", ignoreCase = true)) 0 else 1 }
            connection.transceivers.filter { it.mediaType == video }.forEach { it.setCodecPreferences(codecs) }
        }

        fun showCamera(on: Boolean) {
            val camera = camera ?: return
            cameraTrack?.setEnabled(on)
            if (on && !filming) camera.startCapture(CAMERA_WIDTH, CAMERA_HEIGHT, CAMERA_FPS)
            if (!on && filming) camera.stopCapture()
            filming = on
            send("camera") { put("on", on) }
        }

        fun offer() = connection.createOffer(
            Described { description -> describe(description, "offer") },
            MediaConstraints(),
        )

        private fun describe(description: SessionDescription, type: String) {
            connection.setLocalDescription(Described {}, description)
            send(type) { put("sdp", description.description) }
        }

        fun receiveOffer(sdp: String) {
            connection.setRemoteDescription(
                Described {
                    takeEarly()
                    connection.createAnswer(Described { describe(it, "answer") }, MediaConstraints())
                    send("camera") { put("on", filming) }
                },
                SessionDescription(SessionDescription.Type.OFFER, sdp),
            )
        }

        fun receiveAnswer(sdp: String) {
            connection.setRemoteDescription(
                Described {
                    takeEarly()
                    send("camera") { put("on", filming) }
                },
                SessionDescription(SessionDescription.Type.ANSWER, sdp),
            )
        }

        fun receiveCandidate(candidate: IceCandidate) {
            early?.add(candidate) ?: connection.addIceCandidate(candidate)
        }

        private fun takeEarly() {
            early?.forEach(connection::addIceCandidate)
            early = null
        }

        /** Looks for a new way to the partner, for example after changing networks. */
        fun connectAgain() {
            if (!offers) return send("again")
            connection.restartIce()
            offer()
        }

        fun listen(heard: (Double) -> Unit) = connection.getStats { report ->
            val voice = report.statsMap.values.find { it.type == "inbound-rtp" && it.members["kind"] == "audio" }
            val level = (voice?.members?.get("audioLevel") as? Number)?.toDouble() ?: 0.0
            onMain { heard(level) }
        }

        private fun chooseQuality(report: RTCStatsReport) {
            val stats = report.statsMap.values
            val pair = stats.find { it.type == "candidate-pair" && it.members["availableOutgoingBitrate"] != null }
            val available = (pair?.members?.get("availableOutgoingBitrate") as? Number)?.toDouble() ?: return
            val sending = stats.find { it.type == "outbound-rtp" && it.members["kind"] == "video" }?.members
            val slow = sending?.get("qualityLimitationReason") == "cpu"
            val warm = power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE
            val chosen = Native.chooseQuality(chooser, (available / 1000).toInt(), slow || warm).toList()
            if (BuildConfig.DEBUG) {
                val receiving = stats.find { it.type == "inbound-rtp" && it.members["kind"] == "video" }?.members
                fun picture(of: Map<String, Any>?) =
                    "${of?.get("frameWidth")}x${of?.get("frameHeight")}@${of?.get("framesPerSecond")}"
                val limit = sending?.get("qualityLimitationReason")
                val voice = stats.filter { it.type == "media-source" || it.type == "inbound-rtp" }
                    .mapNotNull { it.members["totalAudioEnergy"] }
                val codec = sending?.get("encoderImplementation")
                Log.i(
                    TAG,
                    "chosen=$chosen available=${(available / 1000).toInt()} sending=${picture(sending)} " +
                        "limit=$limit codec=$codec receiving=${picture(receiving)} voices=$voice delay=${pair.members["currentRoundTripTime"]}",
                )
            }
            if (chosen != quality) use(chosen)
        }

        private fun use(chosen: List<Int>) {
            val sender = cameraSender ?: return
            val (height, fps, most) = chosen
            val settings = sender.parameters
            // On a very bad connection a smaller picture is better than one that freezes.
            settings.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
            settings.encodings.forEach {
                it.maxBitrateBps = most * 1000
            }
            val done = sender.setParameters(settings)
            if (!done) return
            // Shrinking it here works on every phone; the sender's own scaling is ignored by some encoders.
            cameraSource?.adaptOutputFormat(height * 16 / 9, height, fps)
            quality = chosen
        }

        private fun connectionChanged(new: PeerConnectionState) {
            when (new) {
                PeerConnectionState.CONNECTED -> {
                    lostAt = 0
                    state = CallState.ON
                }
                PeerConnectionState.DISCONNECTED, PeerConnectionState.FAILED -> {
                    if (lostAt == 0L) lostAt = SystemClock.elapsedRealtime()
                    if (state == CallState.ON) state = CallState.RECONNECTING
                    if (new == PeerConnectionState.FAILED) connectAgain()
                }
                else -> {}
            }
        }

        fun close() {
            closed = true
            main.removeCallbacks(check)
            if (filming) camera?.stopCapture()
            connection.dispose()
            camera?.dispose()
            cameraTrack?.dispose()
            cameraSource?.dispose()
            cameraHelper?.dispose()
            microphone.dispose()
            microphoneSource.dispose()
            theirs.close()
            ours.close()
            factory.dispose()
            soundDevice.release()
            gl.release()
            Native.closeChooser(chooser)
            restoreSound()
        }

        private fun onMain(action: () -> Unit) {
            main.post { if (!closed) action() }
        }

        /** The camera stopped by itself, for example because another app took it. */
        private inner class CameraTrouble : CameraVideoCapturer.CameraEventsHandler {
            private fun stopped() = onMain {
                if (!filming) return@onMain
                filming = false
                send("camera") { put("on", false) }
                main.postDelayed({ if (!closed) showCamera(cameraOn && !paused) }, CAMERA_AGAIN_MS)
            }

            override fun onCameraError(error: String?) = stopped()
            override fun onCameraDisconnected() = stopped()
            override fun onCameraFreezed(error: String?) = Unit
            override fun onCameraOpening(name: String?) = Unit
            override fun onFirstFrameAvailable() = Unit
            override fun onCameraClosed() = Unit
        }

        private inner class Described(private val done: (SessionDescription) -> Unit) : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) = onMain { done(description) }
            override fun onSetSuccess() = onMain { done(NOTHING) }
            override fun onCreateFailure(error: String?) = failed(error)
            override fun onSetFailure(error: String?) = failed(error)
            private fun failed(error: String?) {
                Log.w(TAG, "couldn't set up the call: $error")
            }
        }

        private inner class Observer : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) = onMain {
                send("ice") {
                    put("mid", candidate.sdpMid)
                    put("index", candidate.sdpMLineIndex)
                    put("candidate", candidate.sdp)
                }
            }

            override fun onTrack(transceiver: RtpTransceiver) {
                val track = transceiver.receiver.track()
                if (track is VideoTrack) onMain { track.addSink(theirs) }
            }

            override fun onConnectionChange(newState: PeerConnectionState) = onMain { connectionChanged(newState) }
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {}
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {}
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
        }
    }

    private fun restoreSound() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            sound.clearCommunicationDevice()
        } else {
            @Suppress("DEPRECATION") // the only way there
            if (sound.isBluetoothScoOn) sound.stopBluetoothSco()
        }
        sound.mode = AudioManager.MODE_NORMAL
    }

    companion object {
        private const val TAG = "KetChiCall"
        private const val CHECK_MS = 2_000L
        private const val GIVE_UP_MS = 45_000L
        private const val CAMERA_AGAIN_MS = 3_000L
        private const val RING_MS = 45_000L
        private const val AWAY_MS = 6_000L
        private const val CAMERA_WIDTH = 1920
        private const val CAMERA_HEIGHT = 1080
        private const val CAMERA_FPS = 60
        private val NOTHING = SessionDescription(SessionDescription.Type.ROLLBACK, "")
        private val HEADPHONES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        )
    }
}
