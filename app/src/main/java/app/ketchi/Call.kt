package app.ketchi

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.security.SecureRandom
import kotlin.math.roundToInt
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
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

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
    private val goEasy = Strength.goEasy(context)

    /** How large the partner's picture is on a screen, and so what is worth sending. */
    enum class View { HIDDEN, SOFT, FULL }

    /** The most a picture should have: its short side, and how many a second. */
    private class Size(val height: Int, val fps: Int) {
        fun within(other: Size) = Size(minOf(height, other.height), minOf(fps, other.fps))
    }

    private fun sizeFor(view: View) = when (view) {
        View.HIDDEN -> Size(180, 8)
        View.SOFT -> if (goEasy) Size(540, 20) else Size(720, 30)
        View.FULL -> if (goEasy) Size(720, 30) else Size(1080, 60)
    }

    /** What the partner's phone asked for. A KetChi before 0.1.5 doesn't ask. */
    private var wanted: Size? = null

    /** How we show the partner right now. Their phone then doesn't film and send more than that. */
    var view = View.SOFT
        set(value) {
            if (field == value) return
            field = value
            if (line != null) sayWanted()
        }

    private fun sayWanted() = sizeFor(view).let { send("size") { put("height", it.height).put("fps", it.fps) } }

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
        wanted = null
        seesPartner = false
        partnerShares = false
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

    /** The keyboard is open in our messages. If it starts to listen, for voice typing, it may have the microphone. */
    var writing = false
        set(value) {
            if (field == value) return
            field = value
            line?.keyboardOpened(value)
        }

    /** Letters arrived, from keys or from a voice. */
    fun wrote() = line?.wroteSomething()

    /** The keyboard has the microphone now, so the partner doesn't hear us. */
    var onDictating = { _: Int -> }

    fun switchMicrophone() {
        microphoneOn = !microphoneOn
        line?.microphone?.setEnabled(microphoneOn)
        line?.holdMicrophone()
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

    val canTurnCamera get() = cameraOn && !sharesScreen && line?.camera != null

    /** The partner sees this phone's screen instead of the camera. */
    val sharesScreen get() = line?.sharesScreen == true

    /** We see theirs. */
    var partnerShares = false
        private set

    /** [allowed] is Android's answer after the viewer agreed. A service for it has to run already. */
    fun shareScreen(allowed: Intent) {
        if (line?.shareScreen(allowed) == false) onProblem(R.string.screen_failed)
        changed()
    }

    fun stopScreen() {
        line?.stopScreen()
        changed()
    }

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

    /** Both phones count down together before the movie starts. */
    fun count(on: Boolean) = send("count") { put("on", on) }

    var onCount = { _: Boolean -> }

    /** Points of a line on the movie, as parts of its width and height. */
    fun draw(points: List<Float>, ends: Boolean) =
        send("draw") { put("points", JSONArray(points.map { (it * 1_000).roundToInt() })).put("ends", ends) }

    var onDrawing = { _: List<Float>, _: Boolean -> }

    /** Our internet is too slow for the original. */
    fun askForLighter() = send("lighter?")

    /** From now on they get a smaller copy in this many parts, or the original again with 0. */
    fun sayLighter(parts: Int) = send("lighter") { put("parts", parts) }

    var onAskLighter = {}
    var onLighter = { _: Int -> }

    /** Theirs is a TV with too little memory for that. */
    var onNoLighter = {}

    /** A message for a TV, which gets no letters. */
    fun sendChat(id: String, words: String, from: String = "") =
        send("chat") { put("id", id).put("words", words).apply { if (from.isNotEmpty()) put("from", from) } }

    /** Friends of ours watch too, see [Group]. */
    fun sayCompany() = send("company")

    var onCompany = {}

    /** Our finger on the movie, see [HandsView]. */
    fun hand(x: Float, y: Float, on: Boolean) =
        send("hand") { put("x", (x * 1_000).roundToInt()).put("y", (y * 1_000).roundToInt()).put("on", on) }

    var onHand = { _: Float, _: Float, _: Boolean -> }

    /** The movie paused, as nobody seems to be awake here. */
    fun sayAsleep(at: Long) = send("asleep") { put("at", at) }

    var onAsleep = { _: Long -> }

    /** We are writing something. */
    fun sayTyping() = send("typing")

    var onTyping = {}

    var onHello = {}
    var onChat = { _: String, _: String, _: String -> }
    var onReceipt = { _: String -> }

    fun react(reaction: Reaction) = send("react") { put("what", reaction.name) }

    fun sendChapters(list: String) = send("chapters") { put("list", list) }

    /** Somebody speaks in the call, or has stopped. */
    var onTalk = { _: Boolean -> }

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
            "typing" -> onTyping()
            "asleep" -> onAsleep(message.getLong("at"))
            "size" -> {
                wanted = Size(message.getInt("height").coerceIn(180, 1080), message.getInt("fps").coerceIn(5, 60))
                line?.fit()
            }
            "draw" -> {
                val points = message.getJSONArray("points")
                onDrawing(List(minOf(points.length(), 400)) { points.getInt(it) / 1_000f }, message.getBoolean("ends"))
            }
            "lighter?" -> onAskLighter()
            "lighter" -> if (message.optBoolean("cannot")) onNoLighter() else onLighter(message.getInt("parts").coerceIn(0, 2_000))
            "chat" -> onChat(message.optString("id"), message.getString("words"), message.optString("from"))
            "company" -> onCompany()
            "hand" -> onHand(
                message.getInt("x").coerceIn(0, 1_000) / 1_000f, message.getInt("y").coerceIn(0, 1_000) / 1_000f, message.getBoolean("on"),
            )
            "count" -> onCount(message.getBoolean("on"))
            "away" -> onAway(message.getBoolean("on"))
            "chapters" -> onChapters(message.getString("list"))
            "faces" -> if (state == CallState.ON) onFaces()
            "moment" -> if (state == CallState.ON) photographed()
            "camera" -> {
                seesPartner = message.getBoolean("on")
                partnerShares = seesPartner && message.optBoolean("screen")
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

        /** Android lets only one app hear something during a call, and gives all others silence. */
        private var lent = false
        private val listeners = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(now: List<AudioRecordingConfiguration>) = shareMicrophone(now)
        }

        fun shareMicrophone(now: List<AudioRecordingConfiguration> = sound.activeRecordingConfigurations) {
            val others = now.any { it.clientAudioSource in DICTATION }
            val time = SystemClock.elapsedRealtime()
            if (writing && others) {
                // Keyboards give up at once when the microphone is taken, so the next try has to find it free.
                if (!listening && microphoneOn) onDictating(if (lent) R.string.dictating else R.string.dictating_again)
                lentUntil = time + LENT_MS
                if (!dictates.getBoolean(DICTATES, false)) dictates.edit().putBoolean(DICTATES, true).apply()
            }
            listening = others
            val lend = writing && (others || time < lentUntil)
            if (closed || lend == lent) return
            lent = lend
            holdMicrophone()
        }

        /** Muted, we let go of it completely, so other apps can use it. */
        fun holdMicrophone() = connection.setAudioRecording(microphoneOn && !lent)

        private var listening = false
        private var lentUntil = 0L
        private val dictates = context.getSharedPreferences("ketchi", Context.MODE_PRIVATE)

        /** Whoever dictates now and then finds the microphone free as soon as the keyboard is there. */
        fun keyboardOpened(open: Boolean) {
            lentUntil = if (open && dictates.getBoolean(DICTATES, false)) SystemClock.elapsedRealtime() + LENT_MS else 0
            shareMicrophone()
        }

        /** They use the keys, or have finished a sentence. A moment later we take the microphone back. */
        fun wroteSomething() {
            if (lent && !listening) lentUntil = minOf(lentUntil, SystemClock.elapsedRealtime() + LAST_WORDS_MS)
        }
        private val chooser = Native.qualityChooser()
        private var quality = emptyList<Int>()
        private var measured: List<Int>? = null
        private var warm = false

        /** What the camera itself delivers. Filming large pictures only to shrink them is hard work. */
        private var filmed = Size(720, if (goEasy) 20 else 30)

        /** Candidates that arrived before the description they belong to. */
        private var early: MutableList<IceCandidate>? = mutableListOf()
        private var closed = false
        private var lostAt = SystemClock.elapsedRealtime() // until it connects

        private val talk = Native.talk()
        private var talking = false
        private val hear = object : Runnable {
            override fun run() {
                connection.getStats { report ->
                    val stats = report.statsMap.values.filter { it.members["kind"] == "audio" }
                    fun level(type: String) = (stats.find { it.type == type }?.members?.get("audioLevel") as? Number)?.toDouble() ?: 0.0
                    val theirs = level("inbound-rtp")
                    val ours = level("media-source")
                    onMain {
                        // While the microphone is off, it keeps the last level it had.
                        val now = Native.hear(talk, if (microphoneOn && !lent) ours else 0.0, theirs)
                        if (BuildConfig.BUILD_TYPE == "trial") Log.i(TAG, "ours=%.3f theirs=%.3f talking=$now".format(ours, theirs))
                        if (now != talking) {
                            talking = now
                            onTalk(now)
                        }
                    }
                }
                main.postDelayed(this, HEAR_MS)
            }
        }

        private val check = object : Runnable {
            override fun run() {
                connection.getStats { report -> onMain { chooseQuality(report) } }
                shareMicrophone()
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
            main.postDelayed(hear, HEAR_MS)
            routeVoice()
            sound.registerAudioRecordingCallback(listeners, main)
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

        // Replaces the camera in the same place, so nothing has to be agreed on again.
        private var screen: ScreenCapturerAndroid? = null
        private var screenHelper: SurfaceTextureHelper? = null
        private var screenSource: VideoSource? = null
        private var screenTrack: VideoTrack? = null
        val sharesScreen get() = screen != null

        fun shareScreen(allowed: Intent): Boolean {
            val sender = cameraSender ?: return false
            if (screen != null) return true
            val capturer = ScreenCapturerAndroid(allowed, object : MediaProjection.Callback() {
                override fun onStop() = onMain(::stopScreen) // from Android's own sign, or a locked phone
            })
            val helper = SurfaceTextureHelper.create("screen", gl.eglBaseContext)
            val source = factory.createVideoSource(true)
            capturer.initialize(helper, context, source.capturerObserver)
            // Android delivers as many as the screen shows, whatever we ask for.
            source.adaptOutputFormat(VideoSource.AspectRatio.UNDEFINED, null, VideoSource.AspectRatio.UNDEFINED, null, if (goEasy) 15 else 24)
            val size = context.resources.displayMetrics
            val scale = SCREEN_LONG_SIDE / maxOf(size.widthPixels, size.heightPixels).toFloat()
            try {
                capturer.startCapture((size.widthPixels * scale).toInt() / 2 * 2, (size.heightPixels * scale).toInt() / 2 * 2, 24)
            } catch (e: RuntimeException) {
                Log.w(TAG, "couldn't share the screen", e)
                capturer.dispose()
                source.dispose()
                helper.dispose()
                return false
            }
            if (filming) camera?.stopCapture()
            filming = false
            val track = factory.createVideoTrack("screen", source)
            sender.setTrack(track, false)
            screen = capturer
            screenHelper = helper
            screenSource = source
            screenTrack = track
            send("camera") { put("on", true).put("screen", true) }
            return true
        }

        fun stopScreen() {
            val old = screen ?: return
            screen = null
            cameraSender?.setTrack(cameraTrack, false)
            old.stopCapture()
            old.dispose()
            screenTrack?.dispose()
            screenSource?.dispose()
            screenHelper?.dispose()
            showCamera(cameraOn && !paused)
            changed()
        }

        fun showCamera(on: Boolean) {
            if (screen != null) return // the camera comes back afterwards
            val camera = camera ?: return
            cameraTrack?.setEnabled(on)
            if (on && !filming) camera.startCapture(filmed.height * 16 / 9, filmed.height, filmed.fps)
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
                    send("camera") { put("on", filming || sharesScreen).put("screen", sharesScreen) }
                },
                SessionDescription(SessionDescription.Type.OFFER, sdp),
            )
        }

        fun receiveAnswer(sdp: String) {
            connection.setRemoteDescription(
                Described {
                    takeEarly()
                    send("camera") { put("on", filming || sharesScreen).put("screen", sharesScreen) }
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
            measured = chosen
            this.warm = warm
            fit()
        }

        /** Sends what the connection, both phones and the partner's screen are good for, whichever is least. */
        fun fit() {
            val (height, fps, most) = measured ?: return
            var size = Size(height, fps).within(wanted ?: sizeFor(if (view == View.FULL) View.FULL else View.SOFT))
            if (goEasy) size = size.within(Size(720, 30))
            if (warm) size = size.within(Size(540, 20)) // and the phone can cool down
            val enough = when {
                size.height <= 180 -> 200
                size.height <= 540 -> 1_600
                size.height <= 720 && size.fps <= 30 -> 3_000
                else -> most
            }
            val chosen = listOf(size.height, size.fps, minOf(most, enough))
            if (chosen != quality) use(chosen)
        }

        private fun filmFor(height: Int, fps: Int) {
            // Of everything in a call, the camera needs the most power, and every picture counts.
            val needed = Size(if (height > 720) 1080 else 720, if (fps > 30) 60 else if (goEasy) maxOf(fps, 15) else 30)
            if (needed.height == filmed.height && needed.fps == filmed.fps) return
            filmed = needed
            if (filming) camera?.changeCaptureFormat(needed.height * 16 / 9, needed.height, needed.fps)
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
            filmFor(height, fps)
            cameraSource?.adaptOutputFormat(height * 16 / 9, height, fps)
            quality = chosen
        }

        private fun connectionChanged(new: PeerConnectionState) {
            when (new) {
                PeerConnectionState.CONNECTED -> {
                    lostAt = 0
                    state = CallState.ON
                    sayWanted()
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
            stopScreen()
            closed = true
            sound.unregisterAudioRecordingCallback(listeners)
            main.removeCallbacks(check)
            main.removeCallbacks(hear)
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
            Native.closeTalk(talk)
            if (talking) onTalk(false)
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
        private const val HEAR_MS = 150L
        private const val CHECK_MS = 2_000L
        private const val DICTATES = "dictates"
        private const val LENT_MS = 10_000L
        private const val LAST_WORDS_MS = 3_000L

        /** What keyboards and speech recognizers listen with. A call itself uses another one. */
        private val DICTATION = setOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.DEFAULT, MediaRecorder.AudioSource.UNPROCESSED,
        )
        private const val GIVE_UP_MS = 45_000L
        private const val CAMERA_AGAIN_MS = 3_000L
        private const val RING_MS = 45_000L
        private const val AWAY_MS = 6_000L
        private const val SCREEN_LONG_SIDE = 1280
        private val NOTHING = SessionDescription(SessionDescription.Type.ROLLBACK, "")
        private val HEADPHONES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        )
    }
}
