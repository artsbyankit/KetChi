package app.ketchi

import android.Manifest
import android.annotation.SuppressLint
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.ActivityManager
import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Animatable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.Base64
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.CaptioningManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.children
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TimeBar
import app.ketchi.databinding.ActivityMainBinding
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.Date
import java.text.NumberFormat
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {
    private lateinit var ui: ActivityMainBinding
    private lateinit var player: Player
    private lateinit var planCard: PlanCard
    private lateinit var pages: Pages
    private val library by lazy { Library(this) }
    private val moments by lazy { Moments(this) }
    private val link by lazy { PhoneLink.of(this) }
    private var linkState: LinkState = LinkState.Alone
    private var pairingPage: Page? = null
    private var pairingShown: LinkState? = null
    private var codeShownAt = 0L
    private var checksForPartner: Boolean? = null

    /** The partner's pinned words that are in the chat already. */
    private var pinnedInChat: String? = null
    private lateinit var gestures: PlayerGestures
    private val sound by lazy { getSystemService(AudioManager::class.java) }

    /** Only debug builds may use a plain http:// relay, for testing on your own Wi-Fi. */
    private val relayPattern = Regex(if (BuildConfig.DEBUG) "https?://\\S+" else "https://\\S+")
    private val prefs by lazy { getSharedPreferences("ketchi", Context.MODE_PRIVATE) }

    private var movie: Uri? = null

    /** What the partner needs to know about [movie]. Null until it has been read. */
    private var movieInfo: MovieInfo? = null
    private var readingMovie = false

    /** The movie comes from the partner's phone instead. */
    private var streaming = false
    private var partnerMovie: PartnerMovie? = null
    private var askedToShare = false

    /** The chapters of the movie we stream to the partner, who may come back and need them again. */
    private var sharedChapters: String? = null

    /** The partner left KetChi for a moment. */
    private var partnerIsAway = false

    /** When a streamed movie last ran out, and whether we paused the party because of it. */
    private var ranOutAt = 0L
    private var pausedToLoad = false
    private var subtitles: SubtitleFile? = null
    private var party: Party? = null
    private var call: Call? = null
    private val callButton by lazy { ui.playerView.findViewById<ImageButton>(R.id.call) }
    private var pictureSizeName: Toast? = null
    private var closedMovie = false
    private var callIsKept = false
    private val chaptersButton by lazy { ui.playerView.findViewById<View>(R.id.chapters) }
    private val endsAt by lazy { ui.playerView.findViewById<TextView>(R.id.endsAt) }
    private val chapterName by lazy { ui.playerView.findViewById<TextView>(R.id.chapterName) }
    private var chapters = emptyList<Chapter>()

    /** The message this viewer just took down, until the partner's phone knows it too. */
    private var takenDown: String? = null
    private var takenDownAt = 0L
    private var presence: Presence? = null
    private val hangUp by lazy { ui.playerView.findViewById<ImageButton>(R.id.hangUp) }
    private val turnCamera by lazy { ui.playerView.findViewById<ImageButton>(R.id.turnCamera) }
    private val shareScreen by lazy { ui.playerView.findViewById<ImageButton>(R.id.shareScreen) }
    private val cameraSwitch by lazy { ui.playerView.findViewById<ImageButton>(R.id.camera) }
    private val microphoneSwitch by lazy { ui.playerView.findViewById<ImageButton>(R.id.microphone) }
    private var callSheet: Sheet? = null

    /** The party has been told that this phone has the movie open. */
    private var opened = false
    private var subtitlesOffered = false
    private var watched: Uri? = null
    private var shownSubtitles: SubtitleFile? = null
    private var waiting = false
    private var darkMode = false
    private lateinit var smallWindow: SmallWindow
    private var small = false

    /** Android asks something; that isn't leaving KetChi. */
    private var asking = false
    private var partnerIsHere = false

    private val post by lazy { Post.of(this) }
    private val chat get() = post.chat
    private val reader = object : Post.Reader {
        override fun onLetter(letter: Letter) = when (letter.kind) {
            Letter.SAY -> {
                if (PhoneLink.knowsTv(this@MainActivity)) ownTv.showChat(letter.id, letter.text, ours = false)
                hear(ChatLine(letter.id, letter.text, ours = false, System.currentTimeMillis()))
            }
            Letter.LOVE -> loved(letter.about, letter.text == "on")
            Letter.NEXT, Letter.NEXT_DONE -> heardOfMovie(letter)
            SecretNotes.FOUND -> secretFound(letter.about)
            Letter.VOICE -> hear(ChatLine(letter.id, "", ours = false, System.currentTimeMillis(), voice = VoiceShape.of(letter.about)))
            else -> Unit // from a newer KetChi
        }

        override fun onDelivered() = ui.chatPanel.showDelivered(true)
    }
    private var toldTypingAt = 0L
    private var counted = false
    private var partnerHereAt = 0L
    private var backAt = 0L

    /** The movie is small beside the words someone is writing. */
    private var strip = false

    /** The code we last found in a copied message. */
    private var triedCode: String? = null
    private var pickOurs = false
    private var nextPage: Page? = null

    /** Another language below the first one. */
    private var second: SecondSubtitles? = null
    private var pickSecond = false
    private var qrSheet: Sheet? = null

    /** Both are in the movie and move together. Until then we may well watch alone. */
    private var inStep = false

    /** Whether the partner has to come to where we are, rather than we to them. */
    private var ledAlone = false
    private var hopsBack = false
    private val still = StillThere()
    private var asleepNote = false
    private var swallow = false
    private var preview: Preview? = null
    private var blinks = 3
    private var toldIncomplete: Uri? = null
    private val ownTv by lazy { OwnTv.of(this) }
    private val tvPages by lazy { TvPages(this, pages, ::codeIn) }
    private val friendsPages by lazy { FriendsPages(this, pages, ::codeIn, ::openElsewhere, ::visit) }

    /** The friends in our movie. */
    private var group: Group? = null

    /** The friend whose movie we watch, or want to. */
    private var visits: Friend? = null

    /** The partner has friends in the movie, until this moment unless they say so again. */
    private var companyUntil = 0L

    /** What everybody in the movie wrote. It is never mixed with what the two of us wrote, and gone afterwards. */
    private val groupLines = mutableListOf<ChatLine>()
    private var toldFriendsAt = 0L
    private var toldPartnerAt = 0L
    private var celebratedAt = -4_000L
    private var clouds: ObjectAnimator? = null
    private val recorder by lazy { VoiceRecorder(this) }
    private var loadingFor = 0

    private val pickMovie = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            keepAccess(uri)
            chooseMovie(uri)
        }
    }

    private val openAccessSettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        accessAnswered()
    }

    /** What to do once the microphone may be used. */
    private var afterPermission = {}
    private val askForCallAccess = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asking = false
        if (canUseMicrophone()) return@registerForActivityResult afterPermission()
        toast(R.string.call_needs_microphone)
        if (call?.state == CallState.RINGING) call?.end() // or the partner would wait for nothing
    }

    private val askForScreen = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { answer ->
        asking = false
        answer.data?.takeIf { answer.resultCode == RESULT_OK }?.let(::startScreen)
    }

    private val askForNotices = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private val pickSubtitles = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        asking = false
        if (uri != null) if (pickSecond) useSecond(uri) else useSubtitles(uri)
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            keepAccess(uri)
            prefs.edit().remove("subtitles").apply()
            subtitles = null
            findSubtitlesBesideMovie()
            if (subtitles == null) toast(R.string.no_subtitles_found)
        }
    }

    private val goBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = when {
            ui.drawing.isDrawing -> draw(false)
            ui.chatPanel.isOpen -> closeChat()
            party != null -> leaveOnSecondBack()
            else -> pages.back()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        darkMode = isDark(resources.configuration)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        Hearts.watch(ui.root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = !darkMode
        onBackPressedDispatcher.addCallback(this, goBack)

        smallWindow = SmallWindow(this, ::pressInSmallWindow)
        usePlayer(androidPlayer())
        gestures = PlayerGestures(this, ui.level, ui.callTile, ui.hands) { party != null && partnerIsHere && call != null }
        ui.playerView.setOnTouchListener { view, event ->
            if (!ui.chatPanel.isOpen) return@setOnTouchListener gestures.onTouch(view, event)
            // The first tap on the movie puts the keyboard away, the next one the messages.
            if (event.actionMasked == MotionEvent.ACTION_UP) if (ui.chatPanel.isWriting) ui.chatPanel.hideKeyboard() else closeChat()
            true
        }
        ui.playerView.setShowNextButton(false)
        ui.playerView.setShowPreviousButton(false)

        showMovieRow(null)
        savedFile("movie")?.let(::showMovie)
        setStreaming(prefs.getBoolean("streaming", false))
        val chosen = savedFile("subtitles")?.let { SubtitleFile(it, fileName(it) ?: it.lastPathSegment.orEmpty()) }
        if (chosen != null && chosen.isSupported) subtitles = chosen else findSubtitlesBesideMovie()

        ui.chooseMovie.setOnClickListener { askForMovie() }
        if (savedInstanceState == null) clearLeftovers()
        ui.settings.setOnClickListener { showSettings() }
        ui.playerView.findViewById<View>(R.id.leave).setOnClickListener { closeMovie() }
        showPictureSize()
        keepSubtitlesInSight()
        dressSubtitles()
        ui.playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                // Make room for the timeline.
                val up = if (visibility == View.VISIBLE) -72 * resources.displayMetrics.density else 0f
                ui.subtitles.animate().translationY(up).setDuration(200)
            },
        )
        ui.playerView.findViewById<View>(R.id.pictureSize).setOnClickListener { nextPictureSize() }
        ui.playerView.findViewById<View>(R.id.say).setOnClickListener { openChat() }
        ui.playerView.findViewById<View>(R.id.chooseSubtitles).setOnClickListener { chooseSubtitles() }
        ui.said.setOnClickListener { openChat(write = true) }
        ui.status.setOnClickListener { if (ui.status.text.toString() == getString(R.string.waiting_partner)) callOver() }
        ui.chat.setOnClickListener { openChat() }
        ui.next.setOnClickListener { showNext() }
        ui.update.setOnClickListener { openUpdate() }
        showNextRow()
        lookForUpdate()
        ui.chatPanel.onSend = ::say
        ui.chatPanel.onPin = ::pin
        ui.chatPanel.onReact = ::react
        ui.chatPanel.onLeave = ::closeChat
        ui.chatPanel.onPen = { draw(true) }
        ui.chatPanel.onSecret = ::hideSecret
        ui.drawingDone.setOnClickListener { draw(false) }
        ui.watchAnother.setOnClickListener {
            leaveParty()
            askForMovie()
        }
        ui.watchAgain.setOnClickListener { ui.playerView.player?.play() }
        prepareTimeBar()
        ui.subtitles.clock = { player.currentPosition }
        ui.subtitles.lightsUp = prefs.getBoolean("subtitles.light", false)
        ui.hands.picture = { ui.drawing.picture() }
        ui.hands.onHand = { x, y, on ->
            if (on) ui.playerView.hideController()
            call?.hand(x, y, on)
        }
        ui.drawing.onDraw = { points, ends -> call?.draw(points, ends) }
        ui.drawing.picture = {
            val movie = ui.playerView.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
            val inside = ui.playerView
            RectF(movie.x, movie.y + inside.y, movie.x + movie.width, movie.y + inside.y + movie.height)
        }
        ui.chatPanel.voiceFile = chat::voiceFile
        ui.chatPanel.onHold = ::record
        ui.chatPanel.onRelease = ::sendRecording
        recorder.onSound = { millis, loud -> ui.chatPanel.showRecording(millis, loud) }
        recorder.onFull = ::sendRecording
        VoicePlayer.onSpeaking = ::quieten
        ui.chatPanel.onLove = love@{
            if (it in groupLines) return@love // the others don't get these
            chat.love(it.id, it.loved)
            post.send(Letter.LOVE, if (it.loved) "on" else "off", about = it.id)
        }
        ui.chatPanel.onStrip = ::makeRoomForWords
        ui.chatPanel.onTyping = {
            call?.wrote()
            if (SystemClock.elapsedRealtime() - toldTypingAt > TYPING_MS / 2) {
                toldTypingAt = SystemClock.elapsedRealtime()
                call?.sayTyping()
            }
        }
        Motion.giveLife(ui.lobby)
        // Its buttons only: the movie itself has to stay still.
        for (id in intArrayOf(androidx.media3.ui.R.id.exo_center_controls, androidx.media3.ui.R.id.exo_basic_controls)) {
            Motion.giveLife(ui.playerView.findViewById(id))
        }
        Motion.giveLife(ui.playerView.findViewById<View>(R.id.say).parent as View)
        ui.playerView.addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) view.post(::sizeButtons)
        }
        if (!ui.sky.isWindy) clouds = Motion.drift(ui.sky)
        if (savedInstanceState == null) welcome()
        ui.logo.opensRepo()

        ViewCompat.setOnApplyWindowInsetsListener(ui.watch) { _, insets ->
            // Pulled in by a swipe, they go away again by themselves.
            ui.watch.removeCallbacks(hideBarsSoon)
            if (party != null && insets.isVisible(WindowInsetsCompat.Type.statusBars())) ui.watch.postDelayed(hideBarsSoon, 3_000)
            insets
        }
        ui.home.padForSystemBars()
        ui.top.padForSystemBars()
        pages = Pages(this, ui.pages, ui.home) {
            restClouds()
            goBack.isEnabled = party != null || !pages.isEmpty || ui.chatPanel.isOpen
        }
        planCard = PlanCard(this, ui, pages)
        ui.callTile.onDoubleTap = ::keepMoment
        ui.callTile.onFullTap = ::showFaceControls
        ui.callTile.onSoftTap = ::talk
        ui.callTile.onMovieMoved = { aside -> ui.subtitles.animate().translationX(aside).setDuration(380) }
        ui.callTile.movie = ui.playerView.findViewById(androidx.media3.ui.R.id.exo_content_frame)
        prepareCallButtons()
        // The loader draws this button's sign.
        ui.playerView.findViewById<ImageButton>(androidx.media3.ui.R.id.exo_play_pause).imageAlpha = 0
        ui.loader.controls = ui.playerView.findViewById(androidx.media3.ui.R.id.exo_center_controls)
        linkState = link.state()
        showNextStep()
        // Opened again from the list of recent apps, Android repeats the old request.
        val repeated = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !repeated) {
            acceptInvitation(intent)
            acceptMovie(intent)
        }
        ui.pinned.setOnClickListener {
            party?.unpin()
            takenDown = ui.pinned.text.toString()
            takenDownAt = SystemClock.elapsedRealtime()
            ui.pinned.visibility = View.GONE
        }
        chaptersButton.setOnClickListener { showChapters() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    routeSound()
                    call?.routeVoice()
                    followLink()
                    tvPages.follow()
                    friendsPages.follow()
                    tellFriends()
                    if (++blinks % 5 == 0 && party == null && pages.isEmpty) (ui.logo.drawable as Animatable).start()
                    ownTv.phoneIsWatching = party != null
                    // During the movie too, so a partner on the first screen sees that we're there.
                    // Their TV and their phone are two places to meet. While we watch, we stay where we are.
                    if (party == null && blinks % 3 == 0) {
                        val waits = withContext(Dispatchers.IO) { PartnersTv.waits(this@MainActivity) }
                        if (party == null) atTheirTv = waits
                    }
                    askAboutTheirTv()
                    followAhead()
                    planCard.friend = visits?.name
                    if (!readingMovie) {
                        planCard.refresh(relay(), code(), clientId(), if (visits != null) null else movieInfo.takeUnless { streaming } ?: tvMovie(), watching = party != null || tvMovie() != null, isTv = atTheirTv || visits != null)
                    }
                    if (party == null && !readingMovie) {
                        findPartnersMovie()
                        showNextStep()
                    }
                    delay(1000)
                }
            }
        }

        lifecycleScope.launch {
            while (true) {
                followParty()
                followSmallWindow()
                call?.writing = ui.chatPanel.isWriting
                ui.callTile.wordsBeside = ui.chatPanel.isOpen && !strip
                val seen = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                call?.view = when {
                    !seen || ui.callTile.visibility != View.VISIBLE -> Call.View.HIDDEN
                    ui.callTile.full -> Call.View.FULL
                    else -> Call.View.SOFT
                }
                if (party != null && visits == null) lookForSecrets()
                if (party != null) ui.subtitles.second = second?.at(player.currentPosition).orEmpty()
                if (party != null && (player is VlcPlayer || lighterParts > 0)) ui.subtitles.say(linesForVlc()?.at(player.currentPosition).orEmpty())
                if (ui.chatPanel.isOpen) ui.chatPanel.showWaiting(post.isWaiting)
                delay(if (party != null) 100 else if (seen) 250 else 2_000)
            }
        }
    }

    private fun showMovie(uri: Uri) {
        movie = uri
        val name = fileName(uri)
        movieInfo = null
        readingMovie = false
        if (name == null) return
        showMovieRow(titleOf(name))
        readingMovie = true
        lifecycleScope.launch {
            val (info, part) = withContext(Dispatchers.IO) { readMovieInfo(this@MainActivity, uri, name) to partThere(this@MainActivity, uri) }
            if (movie != uri) return@launch
            movieInfo = info
            readingMovie = false
            if (part < WHOLE && toldIncomplete != uri) {
                toldIncomplete = uri
                val words = getString(R.string.incomplete_text, name, (part * 100).toInt())
                Sheet(this@MainActivity, getString(R.string.incomplete), words).primary(R.string.incomplete_ok) {}.show()
            }
        }
    }

    /** They only move while someone can see them. */
    private fun restClouds() {
        val seen = party == null && pages.isEmpty && !Strength.goEasy(this) && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (seen) clouds?.resume() else clouds?.pause()
    }

    /** The partner waits on their own TV, so we meet there instead of at their phone. */
    private var atTheirTv = false
    private var askingAboutTv: String? = null

    /** One yes is enough for good, or until we forget the partner. */
    private fun askAboutTheirTv() {
        val tv = Introduction.guest(this) ?: return
        if (party != null || !pages.isEmpty || askingAboutTv == tv || linkState !is LinkState.Paired) return
        askingAboutTv = tv
        Sheet(this, R.string.their_tv, R.string.their_tv_text)
            .primary(R.string.their_tv_yes) { Introduction.reply(this, tv, yes = true, ::newCode) }
            .secondary(R.string.their_tv_no) { Introduction.reply(this, tv, yes = false, ::newCode) }
            .show()
    }

    // ---- A movie before movie night ----

    private var askingAhead: String? = null

    private fun followAhead() {
        AheadService.startIfWanted(this)
        val seen = party == null && pages.isEmpty
        if (!seen) return
        when (Ahead.takeNews(this)) {
            Ahead.News.REFUSED -> toast(R.string.ahead_refused)
            Ahead.News.STOPPED -> toast(R.string.ahead_stopped)
            Ahead.News.ARRIVED_THERE -> toast(R.string.ahead_there)
            Ahead.News.ARRIVED_HERE -> toast(R.string.ahead_here)
            Ahead.News.NO_ROOM -> toast(R.string.ahead_no_room)
            Ahead.News.CANT_MAKE_SMALL -> toast(R.string.ahead_no_small)
            null -> {}
        }
        val offer = Ahead.offered(this) ?: return
        if (askingAhead == offer.id || linkState !is LinkState.Paired) return
        askingAhead = offer.id
        val text = getString(R.string.ahead_offer_text, titleOf(offer.name), sizeName(offer.size), sizeName(library.freeSpace()))
        Sheet(this, getString(R.string.ahead_offer), text)
            .primary(R.string.ahead_yes) {
                Ahead.answer(this, yes = true)
                AheadWork.goAnywhere(this, false)
                AheadService.startIfWanted(this)
                toast(R.string.ahead_leave)
            }
            .secondary(R.string.ahead_no) { Ahead.answer(this, yes = false) }
            .show()
    }

    /** Full size or small, or what is on its way. */
    private fun showAhead() {
        if (Ahead.sending(this) != null || Ahead.taking(this) != null) {
            return Sheet(this, AheadWork.name(this).orEmpty(), AheadWork.words(this))
                .item(getString(R.string.ahead_now), getString(R.string.ahead_now_text)) { AheadWork.goAnywhere(this, true) }
                .item(R.string.ahead_stop) {
                    Ahead.stop(this)
                    stopService(Intent(this, AheadService::class.java))
                }
                .show()
        }
        val uri = movie?.takeUnless { streaming }
        val info = movieInfo
        if (uri == null || info == null) return toast(R.string.ahead_choose)
        val size = try {
            contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0
        } catch (_: IOException) {
            0
        } catch (_: SecurityException) {
            0
        }
        if (size <= 0) return toast(R.string.ahead_choose)
        val small = smallSize(info.duration ?: 0)
        fun send(name: String, size: Long, small: Boolean) {
            Ahead.offer(this, uri.toString(), name, size, small)
            AheadWork.goAnywhere(this, false)
            AheadService.startIfWanted(this)
            toast(R.string.ahead_offered)
        }
        val sheet = Sheet(this, getString(R.string.ahead_title), getString(R.string.ahead_text, titleOf(info.name)))
            .item(getString(R.string.ahead_full), sizeName(size)) { send(info.name, size, small = false) }
        if (small in 1 until size * 4 / 5) {
            sheet.item(getString(R.string.ahead_small), getString(R.string.ahead_small_text, sizeName(small))) {
                if (library.freeSpace() < small + 1_000_000_000) return@item toast(R.string.ahead_no_room)
                send(titleOf(info.name) + " (small).mp4", small, small = true)
            }
        }
        sheet.show()
    }

    private fun meetingPlace(): LinkState.Paired? {
        visits?.let { return Friends.place(this, it.slot) }
        return (if (atTheirTv) PartnersTv.place(this) else null) ?: linkState as? LinkState.Paired
    }

    /** What our TV plays, as that is what the partner needs to have too. */
    private fun tvMovie() = if (PhoneLink.knowsTv(this) && party == null) ownTv.state?.takeIf { it.duration > 0 && !it.direct }?.info else null

    /** The first screen comes alive once, when KetChi opens. */
    private fun welcome() = ui.logo.post {
        Motion.pop(ui.logo, from = 0.6f)
        Motion.flowIn(ui.heading.parent as ViewGroup, delay = 120)
    }

    /** Says where the two of them are, and offers the one thing to do next. */
    private fun showNextStep() {
        visits?.let { return showVisit(it) }
        showCarryOn()
        val chosen = streaming || movieInfo != null || readingMovie
        val together = planCard.together
        val theirs = planCard.describePartnerMovie()
        val step = when {
            // The movie doesn't need the partner then.
            movieInfo != null && !streaming && friendsPages.guests().isNotEmpty() && !planCard.partnerOnline ->
                Step(R.string.friends_start, getString(R.string.friends_start_text), R.string.do_start, R.string.do_call_over)
            chosen && waitsForPartner() ->
                Step(R.string.step_away, getString(R.string.step_partner_offline), R.string.do_call_over)
            together == Together.OFFLINE && !waitsForPartner() -> Step(R.string.step_offline, getString(R.string.step_offline_text))
            together == Together.FULL -> Step(R.string.step_full, getString(R.string.step_full_text), R.string.do_new)
            !chosen && theirs.isNotEmpty() ->
                Step(R.string.step_movie, getString(R.string.step_movie_theirs, theirs), R.string.do_choose)
            !chosen -> Step(
                R.string.step_movie, getString(R.string.step_movie_text),
                R.string.do_choose, R.string.do_invite.takeIf { linkState !is LinkState.Paired },
            )
            linkState is LinkState.Paired && (together == Together.ALONE || together == null) ->
                Step(R.string.step_away, getString(R.string.step_partner_offline), R.string.do_start, R.string.do_call_over)
            together == Together.ALONE || together == null ->
                Step(R.string.step_invite, getString(R.string.step_invite_text), R.string.do_invite)
            planCard.partnerWaits && together != Together.DIFFERENT ->
                Step(R.string.step_come, getString(R.string.step_come_text), R.string.do_join)
            streaming && !planCard.partnerOnline ->
                Step(R.string.step_away, getString(R.string.step_partner_offline), R.string.do_start, R.string.do_call_over)
            streaming -> Step(R.string.step_ready, getString(R.string.step_stream_text), R.string.do_start)
            together == Together.WITHOUT_MOVIE ->
                Step(
                    R.string.step_waiting,
                    getString(if (planCard.partnerIsWeb) R.string.step_waiting_web else R.string.step_waiting_text), R.string.do_start,
                )
            together == Together.DIFFERENT -> Step(
                R.string.step_different, getString(R.string.step_different_text, theirs),
                R.string.do_choose_other, R.string.do_start_anyway,
            )
            !planCard.partnerOnline && planCard.startsSoon() == null ->
                Step(R.string.step_set, getString(R.string.step_set_text), R.string.do_start, R.string.do_call_over)
            else -> {
                val soon = planCard.startsSoon()
                val text = if (soon == null) getString(R.string.step_ready_text) else getString(R.string.step_ready_soon, soon)
                Step(R.string.step_ready, text, R.string.do_start)
            }
        }
        Motion.say(ui.heading, getString(step.heading))
        Motion.say(ui.explanation, step.text)
        showAction(ui.primary, step.primary)
        // Whoever has a movie chosen can always take another one.
        showAction(ui.secondary, step.secondary ?: R.string.do_choose_other.takeIf { chosen && step.primary != null })
    }

    // ---- At a friend's ----

    private fun visit(friend: Friend) {
        visits = friend
        hopsBack = false
        showNextStep()
    }

    private fun showVisit(friend: Friend) {
        ui.carryOn.visibility = View.GONE
        ui.carryOnLine.visibility = View.GONE
        ui.carryOnClose.visibility = View.GONE
        val ready = Friends.place(this, friend.slot) != null && planCard.friend == friend.name && planCard.partnerWaits && planCard.partnerMovie != null
        Motion.say(ui.heading, getString(if (ready) R.string.friend_ready else R.string.friend_wait, friend.name))
        Motion.say(ui.explanation, if (ready) getString(R.string.friend_ready_text, planCard.describePartnerMovie()) else getString(R.string.friend_wait_text))
        showAction(ui.primary, R.string.do_join.takeIf { ready })
        showAction(ui.secondary, R.string.friend_back)
    }

    private fun endVisit() {
        visits = null
        planCard.friend = null
        showNextStep()
    }

    /** They see on their first screen that they can hop in. */
    private fun tellFriends() {
        val now = SystemClock.elapsedRealtime()
        val guests = friendsPages.guests()
        if (guests.isEmpty() || now - toldFriendsAt < TELL_FRIENDS_MS) return
        toldFriendsAt = now
        Group.tell(this, clientId(), guests, movieInfo.takeUnless { streaming }, watching = group != null)
    }

    /** Not only the two of us. What we write then goes to everybody. */
    private fun isCrowd() = group?.hasCompany == true || isGuest()

    /** Several people watch, and somebody else has the movie. Then nobody waits for this phone. */
    private fun isGuest() = visits != null || SystemClock.elapsedRealtime() < companyUntil

    private fun gather(uri: Uri) {
        val guests = friendsPages.guests()
        if (streaming || visits != null || guests.isEmpty()) return
        val new = Group(this, clientId(), guests)
        group = new
        toldFriendsAt = 0
        toldPartnerAt = 0
        try {
            contentResolver.openFileDescriptor(uri, "r")?.let(new::offerMovie)
        } catch (_: IOException) {
            // Then it doesn't open here either.
        } catch (_: SecurityException) {
        }
        new.onOrder = { playing, position ->
            player.playWhenReady = playing
            player.seekTo(position)
            shareState() // the partner follows, as if it had been us
        }
        new.onHere = { friend, here -> Toast.makeText(this, getString(if (here) R.string.friend_joined else R.string.friend_left, friend.name), Toast.LENGTH_LONG).show() }
        new.onReaction = {
            call?.react(it)
            showReaction(it)
        }
        new.onChat = { from, id, words ->
            call?.sendChat(id, words, from)
            hearAll(from, id, words)
        }
    }

    private fun followGroup() {
        val group = group ?: return
        group.follow(player.playWhenReady, player.currentPosition, player.playbackState == Player.STATE_BUFFERING, if (opened) player.duration else 0)
        val now = SystemClock.elapsedRealtime()
        if (group.hasCompany && partnerIsHere && now - toldPartnerAt > COMPANY_LASTS_MS / 3) {
            toldPartnerAt = now
            call?.sayCompany()
        }
    }

    private fun sayToAll(words: String) {
        val line = ChatLine(UUID.randomUUID().toString().take(8), words, ours = true, System.currentTimeMillis())
        groupLines += line
        group?.say(line.id, words)
        call?.sendChat(line.id, words)
        if (ui.chatPanel.isOpen) ui.chatPanel.add(line) else ui.said.show(words, ours = true)
    }

    private fun hearAll(from: String, id: String, words: String) {
        val named = if (from.isEmpty()) words else getString(R.string.group_line, from, words)
        val line = ChatLine(id, named, ours = false, System.currentTimeMillis())
        groupLines += line
        hear(line)
    }

    private class Step(val heading: Int, val text: String, val primary: Int? = null, val secondary: Int? = null)

    private fun showAction(button: Button, action: Int?) {
        Motion.show(button, action != null)
        if (action == null) return
        Motion.say(button, getString(action))
        button.setOnClickListener {
            when (action) {
                R.string.do_choose, R.string.do_choose_other -> askForMovie()
                R.string.do_invite -> showPairing()
                R.string.do_new -> startOver()
                R.string.do_call_over -> callOver()
                R.string.friend_back -> endVisit()
                else -> joinParty()
            }
        }
    }

    private val unfinished by lazy { Unfinished(prefs) }

    /** Somebody had to leave, and now they go on where they were, even days later. */
    private fun showCarryOn() {
        val last = if (party != null) null else unfinished.all().firstOrNull { canOpen(it) }
        ui.carryOn.visibility = if (last == null) View.GONE else View.VISIBLE
        ui.carryOnLine.visibility = ui.carryOn.visibility
        ui.carryOnClose.visibility = ui.carryOn.visibility
        if (last == null) return
        val minutes = maxOf(1, (last.duration - last.position + 30_000) / 60_000)
        val left = if (minutes < 60) getString(R.string.minutes, minutes) else getString(R.string.hours_minutes, minutes / 60, minutes % 60)
        ui.carryOn.showRow(getString(R.string.carry_on), getString(R.string.carry_on_left, titleOf(last.name), left))
        ui.carryOn.setOnClickListener { carryOn(last) }
        ui.carryOnClose.setOnClickListener { putAway(last) }
    }

    /** A streamed one needs the partner, who has it. */
    private fun canOpen(last: UnfinishedMovie) =
        if (last.uri.scheme != PARTNER_SCHEME) isStill(last.uri, last.name)
        else planCard.partnerMovie?.name == last.name || KeptMovie.whole(this, last.name) != null

    /** They don't want to go on with it. The movie itself stays on this phone. */
    private fun putAway(last: UnfinishedMovie) {
        unfinished.forgetAll()
        if (movie == last.uri) {
            prefs.edit().remove("movie").remove("movie.name").remove("subtitles").apply()
            movie = null
            movieInfo = null
            readingMovie = false
            subtitles = null
            showMovieRow(null)
        } else if (streaming && last.uri.scheme == PARTNER_SCHEME) setStreaming(false)
        showNextStep()
    }

    private fun carryOn(last: UnfinishedMovie) {
        val uri = if (last.uri.scheme == PARTNER_SCHEME) KeptMovie.whole(this, last.name) else last.uri
        if (uri == null) {
            setStreaming(true)
        } else {
            prefs.edit().putLong("position:$uri", last.position).apply()
            if (streaming || movie != uri) chooseMovie(uri)
        }
        hopsBack = true // first, as the partner may already be there
        joinParty()
        if (party == null) hopsBack = false
    }

    /** What only helped while a movie was open: the partner's subtitles, copies for VLC, a voice message being recorded. */
    private fun clearLeftovers() {
        val folder = cacheDir
        lifecycleScope.launch(Dispatchers.IO) {
            if (party == null) folder.listFiles()?.filter { it.isFile }?.forEach(File::delete)
        }
    }

    private fun showMovieRow(name: String?) =
        ui.chooseMovie.showRow(getString(R.string.row_movie), name ?: getString(R.string.row_movie_none))

    private fun showSettings(replace: Boolean = false) {
        val page = Page(pages, getString(R.string.settings))
        fun row(title: Int, detail: String?, icon: Int, chosen: () -> Unit) = page.item(getString(title), detail, stay = true, icon, chosen)

        page.section(R.string.set_us)
        val partner = when ((linkState as? LinkState.Paired)?.reach) {
            null -> R.string.set_partner_text
            Reach.OFFLINE -> R.string.pair_offline
            Reach.HELPER -> R.string.set_partner_helper
            Reach.DIRECT -> R.string.pair_direct
        }
        row(R.string.set_partner, getString(partner), R.drawable.set_partner) { showPairing() }
        row(R.string.friends_title, getString(R.string.friends_row), R.drawable.set_partner) { friendsPages.show() }
        row(R.string.chat, getString(R.string.chat_detail), R.drawable.set_chat) { openChat() }
        row(R.string.moments, getString(R.string.moments_detail), R.drawable.set_moments) { showMoments() }
        if (linkState is LinkState.Paired && !WaitingCheck.mayTell(this)) {
            row(R.string.notice_title, getString(R.string.notice_off), R.drawable.set_bell) {
                openElsewhere(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            }
        }

        page.section(R.string.set_movies)
        if (movie != null && !streaming) {
            val found = subtitles?.name ?: getString(R.string.set_subtitles_auto)
            row(R.string.set_subtitles, found, R.drawable.set_subtitles) { askForSubtitles() }
        }
        if (linkState is LinkState.Paired) {
            val busy = Ahead.sending(this) != null || Ahead.taking(this) != null
            row(R.string.ahead_title, if (busy) AheadWork.words(this) else getString(R.string.ahead_row), R.drawable.set_download) { showAhead() }
        }
        val look = getString(subtitleLook().title)
        row(R.string.set_look, "$look, ${getString(subtitleSize().title).lowercase()}", R.drawable.set_look) { showLooks() }
        val sound = if (speakerInCalls()) R.string.set_sound_speaker else R.string.set_sound_headphones
        row(R.string.set_sound, getString(sound), R.drawable.set_sound) {
            prefs.edit().putBoolean("speakerInCalls", !speakerInCalls()).apply()
            showSettings(replace = true)
        }

        page.section(R.string.set_phone)
        row(R.string.room, getString(R.string.room_free, sizeName(library.freeSpace())), R.drawable.set_room) { showRoom() }
        val access = if (library.canSearch()) R.string.set_access_on else R.string.set_access_off
        row(R.string.set_access, getString(access), R.drawable.set_find) { askForAccess() }
        row(R.string.tv_title, getString(if (PhoneLink.knowsTv(this)) R.string.tv_row_known else R.string.tv_row), R.drawable.set_tv) { tvPages.show() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val looks = listOf(R.string.look_auto, R.string.look_light, R.string.look_dark)
            val chosen = prefs.getInt("look", 0)
            row(R.string.look_title, getString(looks[chosen]), R.drawable.set_dark) {
                val sheet = Sheet(this, R.string.look_title)
                looks.forEachIndexed { index, look -> sheet.item(look) { chooseDarkness(index) } }
                sheet.show()
            }
        }
        val easy = Strength.goEasy(this)
        row(R.string.set_easy, getString(if (easy) R.string.set_easy_on else R.string.set_easy_off), R.drawable.set_easy) {
            Strength.choose(this, !easy)
            restClouds()
            showSettings(replace = true)
        }
        row(R.string.chat_delete, null, R.drawable.set_delete) { askToDeleteChat() }
        val server = prefs.getString("relay", null)
        if (server != null && linkState !is LinkState.Paired) {
            row(R.string.set_server, server, R.drawable.set_partner) { askForServer { showSettings(replace = true) } }
        }
        row(R.string.set_about, getString(R.string.about_version) + " " + BuildConfig.VERSION_NAME, R.drawable.set_about) { showAbout() }
        page.show(replace)
    }

    private fun subtitleLook() = SubtitleLook.entries.getOrElse(prefs.getInt("subtitleLook", 0)) { SubtitleLook.SOFT }

    /** Until the viewer chooses, large when the phone's own captions are set to large. */
    private fun subtitleSize(): SubtitleSize {
        val captions = getSystemService(CaptioningManager::class.java)
        val usual = if (captions.isEnabled && captions.fontScale > 1.2f) SubtitleSize.LARGE else SubtitleSize.MEDIUM
        return SubtitleSize.entries.getOrElse(prefs.getInt("subtitleSize", usual.ordinal)) { usual }
    }

    private fun dressSubtitles() = ui.subtitles.dress(subtitleLook(), subtitleSize())

    /** Before the movie this is a page. During the movie it's a sheet, so the movie stays in sight. */
    private fun showLooks(replace: Boolean = false) {
        if (party != null) {
            val sheet = Sheet(this, R.string.set_look)
            addLooks(sheet, stay = false) {}
            sheet.show()
        } else {
            val page = Page(pages, getString(R.string.set_look))
            addLooks(page, stay = true) { showLooks(replace = true) }
            page.show(replace)
        }
    }

    private fun addLooks(list: Contents<*>, stay: Boolean, changed: () -> Unit) {
        val size = subtitleSize()
        val choose = { key: String, value: Int ->
            prefs.edit().putInt(key, value).apply()
            dressSubtitles()
            changed()
        }
        for (look in SubtitleLook.entries) {
            val detail = if (look == subtitleLook()) R.string.look_chosen else look.detail
            val show = list.pictureItem(getString(look.title), getString(detail), stay) { choose("subtitleLook", look.ordinal) }
            show(SubtitlesView.example(this, look, size))
        }
        list.item(getString(R.string.look_size), getString(size.title), stay) {
            choose("subtitleSize", (size.ordinal + 1) % SubtitleSize.entries.size)
        }
    }

    /** Shows a button on the first screen when there is a newer KetChi. */
    private fun lookForUpdate(now: Boolean = false) {
        lifecycleScope.launch {
            val newer = withContext(Dispatchers.IO) { Updates.newer(this@MainActivity, now) }
            Motion.show(ui.update, newer != null)
            if (newer != null) ui.update.text = getString(R.string.update_ready, newer)
            if (now && newer == null) toast(R.string.update_none)
            // By itself only once for each version. The button above stays.
            val news = newer != null && party == null && pages.isEmpty && prefs.getString("askedUpdate", null) != newer
            if (newer != null && (now || news)) {
                prefs.edit().putString("askedUpdate", newer).apply()
                openUpdate()
            }
        }
    }

    /** Installs over this one, so the messages and the connection stay. */
    private fun openUpdate() {
        val newer = ui.update.text
        Sheet(this, newer.toString(), getString(R.string.update_text))
            .primary(R.string.update_yes) {
                if (Updates.mayInstall(this)) return@primary fetchUpdate()
                // Android asks for this once. Back here, it goes on.
                Sheet(this, R.string.update_allow, R.string.update_allow_text)
                    .primary(R.string.update_allow_yes) {
                        updatesAfterwards = true
                        openElsewhere(Updates.allowPage(this))
                    }
                    .secondary(R.string.share_no)
                    .show()
            }
            .secondary(R.string.share_no)
            .show()
    }

    private var updatesAfterwards = false

    private fun fetchUpdate() {
        var wanted = true
        val words = TextView(this).apply {
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.text))
            text = getString(R.string.update_part, 0)
        }
        val sheet = Sheet(this, getString(R.string.update_coming), getString(R.string.update_then)).custom(words).secondary(R.string.update_stop)
        sheet.onClosed { wanted = false }
        sheet.show()
        lifecycleScope.launch {
            val problem = withContext(Dispatchers.IO) {
                var shown = 0
                Updates.install(applicationContext) { part ->
                    val percent = (part * 100).toInt()
                    if (percent != shown) runOnUiThread { words.text = getString(R.string.update_part, percent) }
                    shown = percent
                    wanted
                }
            }
            sheet.close()
            when (problem) {
                Updates.Problem.NO_INTERNET -> toast(R.string.online_offline)
                Updates.Problem.NO_ROOM -> toast(R.string.update_no_room)
                Updates.Problem.NOT_OURS -> toast(R.string.update_not_ours)
                null -> {} // Android asks now
            }
        }
    }

    private fun showAbout() {
        Page(pages, getString(R.string.app_name), getString(R.string.about_text))
            .item(getString(R.string.about_version), BuildConfig.VERSION_NAME, stay = true) {}
            .item(getString(R.string.update_look), getString(R.string.update_look_text), stay = true) { lookForUpdate(now = true) }
            .item(getString(R.string.about_licences), getString(R.string.about_licences_text), stay = true) {}
            .show()
    }

    private fun showInvitation(replace: Boolean = false) {
        val code = code()
        Page(pages, getString(R.string.step_invite), getString(R.string.invite_page_text))
            .large("${code.take(4)} ${code.drop(4)}")
            .item(R.string.invite_got_code, stay = true) { askForCode() }
            .item(R.string.invite_new, stay = true) {
                Sheet(this, R.string.invite_new, R.string.invite_new_text)
                    .primary(R.string.do_new) { startOver() }
                    .secondary(R.string.share_no)
                    .show()
            }
            .primary(R.string.do_invite, stay = true) { invite() }
            .show(replace)
    }

    /** This phone reaches the relay on the partner's phone, and that one isn't there right now. */
    private fun waitsForPartner() = (linkState as? LinkState.Paired)?.reach == Reach.OFFLINE && planCard.together == Together.OFFLINE

    /** Call this about once a second while KetChi is on the screen. */
    private fun followLink() {
        val before = linkState
        linkState = link.state()
        val paired = linkState is LinkState.Paired
        if (paired != checksForPartner) {
            checksForPartner = paired
            WaitingCheck.keepGoing(this, paired)
        }
        val joyOver = SystemClock.elapsedRealtime() - celebratedAt > 4_000
        if (paired && party == null && pages.isEmpty && joyOver) offerNotices()
        ui.chat.visibility = if (paired) View.VISIBLE else View.GONE
        Motion.show(ui.next, paired)
        if (pairingPage?.isInFront != true) {
            pairingPage = null
            when {
                linkState is LinkState.Asked && party == null -> showPairing() // someone typed our code meanwhile
                linkState is LinkState.Inviting -> if (SystemClock.elapsedRealtime() - codeShownAt > PairingService.LASTS_MS) link.cancel()
                linkState.isPairing && linkState !is LinkState.Asked -> link.cancel() // they went back
            }
        } else if (linkState is LinkState.Paired && before.isPairing) {
            pairingPage = null
            Introduction.forget(this) // it was with whoever was here before
            pages.closeAll()
            toast(R.string.pair_done)
            celebrate()
        } else if (linkState != pairingShown) {
            showPairing(replace = true)
        }
    }

    /** The two phones meet with a code. Each step has its own page, which replaces the last one. */
    private fun showPairing(replace: Boolean = false) {
        linkState = link.state()
        val state = linkState
        pairingShown = state
        qrSheet?.close() // they scanned it, or it has another code now
        qrSheet = null
        if (state is LinkState.Inviting) {
            codeShownAt = SystemClock.elapsedRealtime()
            triedCode = state.code // our own, in a message we copied
        }
        val page = when (state) {
            LinkState.Alone -> Page(pages, getString(R.string.pair_title), getString(R.string.pair_text))
                .item(getString(R.string.pair_show), getString(R.string.pair_show_text), stay = true) { link.invite() }
                .item(getString(R.string.pair_type), getString(R.string.pair_type_text), stay = true) { askForPairingCode() }
            is LinkState.Inviting -> Page(pages, getString(R.string.pair_code_title), getString(R.string.pair_code_text))
                .large("${state.code.take(4)} ${state.code.drop(4)}")
                .primary(R.string.pair_copy, stay = true) { copyCode(state.code) }
                .item(getString(R.string.pair_send), stay = true) { sendCode(state.code) }
                .item(getString(R.string.pair_qr), stay = true) {
                    qrSheet = Sheet(this, R.string.pair_qr, R.string.pair_qr_text).qrCode("ketchi://pair/${state.code}").also(Sheet::show)
                }
                .item(getString(R.string.pair_type), getString(R.string.pair_type_text), stay = true) { askForPairingCode() }
                .item(getString(R.string.pair_new), stay = true) { link.newCode() }
            is LinkState.Asked -> Page(pages, getString(R.string.pair_asked_title), getString(R.string.pair_asked_text))
                .large(state.pictures)
                .primary(R.string.pair_yes, stay = true) { link.answer(true) }
                .secondary(R.string.pair_no, stay = true) { link.answer(false) }
            LinkState.Looking -> Page(pages, getString(R.string.pair_looking), getString(R.string.pair_looking_text))
            is LinkState.AwaitingYes -> Page(pages, getString(R.string.pair_waiting), getString(R.string.pair_waiting_text))
                .large(state.pictures)
            is LinkState.Failed -> Page(
                pages, getString(R.string.pair_failed),
                getString(
                    when (state.reason) {
                        "notFound" -> R.string.pair_not_found
                        "refused" -> R.string.pair_refused
                        else -> R.string.pair_lost
                    },
                ),
            ).primary(R.string.pair_again, stay = true) { link.cancel() }
            is LinkState.Paired -> Page(
                pages, getString(R.string.pair_done),
                getString(
                    when (state.reach) {
                        Reach.OFFLINE -> R.string.pair_offline
                        Reach.HELPER -> R.string.pair_helper
                        Reach.DIRECT -> R.string.pair_direct
                    },
                ),
            ).item(getString(R.string.pair_forget), getString(R.string.pair_forget_text), stay = true) { askToForget() }
        }
        pairingPage = page
        page.show(replace)
    }

    /** It works without the partner too, as their phone may be gone for good. */
    private fun askToForget() {
        Sheet(this, R.string.pair_forget, R.string.pair_forget_sure)
            .holdPrimary(R.string.pair_forget_keep, Contents.HOLD_TO_FORGET_MS) { forgetPartner() }
            .item(R.string.pair_forget_all) {
                Sheet(this, R.string.pair_forget_all, R.string.pair_forget_all_sure)
                    .holdPrimary(R.string.delete_yes) {
                        chat.deleteAll()
                        forgetPartner()
                    }
                    .secondary(R.string.delete_no)
                    .show()
            }
            .secondary(R.string.share_no)
            .show()
    }

    private fun forgetPartner() {
        link.forgetPartner()
        post.forget()
        post.secrets.forget()
        Ahead.forget(this)
        Introduction.forget(this)
        atTheirTv = false
        toast(R.string.pair_forgotten)
    }

    private fun askForPairingCode() {
        val copied = getSystemService(ClipboardManager::class.java).primaryClip
            ?.takeIf { it.itemCount > 0 && it.description.hasMimeType("text/*") }
            ?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        val found = codeIn(copied)
        if (found != null && found != triedCode) {
            triedCode = found
            return link.join(found)
        }
        val type = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        Sheet(this, R.string.pair_type, R.string.pair_type_where)
            .field("", R.string.code_hint, type, R.string.code_yes, code = true) { typed ->
                val code = codeIn(typed)
                if (code != null) link.join(code) else toast(R.string.bad_code)
                code != null
            }.show()
    }

    /** Reaches them at once, also when KetChi is closed on their phone: in whatever app the two of them chat. */
    private fun callOver() {
        val text = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, getString(R.string.call_over_text))
        openElsewhere(Intent.createChooser(text, null))
    }

    /** Once, after the two of them connected. */
    private fun offerNotices() {
        if (WaitingCheck.mayTell(this) || prefs.getBoolean("noticesOffered", false)) return
        prefs.edit().putBoolean("noticesOffered", true).apply()
        Sheet(this, R.string.notice_title, R.string.notice_text)
            .primary(R.string.notice_yes) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) askForNotices.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            .secondary(R.string.share_no)
            .show()
    }

    /** Finds the code, alone or in the message around it. */
    private fun codeIn(words: String): String? {
        val inMessage = Regex("KetChi code: *([A-Z0-9]{4}) ?([A-Z0-9]{4})").findAll(words).lastOrNull()
        if (inMessage != null) return inMessage.groupValues[1] + inMessage.groupValues[2]
        return words.filterNot(Char::isWhitespace).uppercase().takeIf { it.matches(codePattern) }
    }

    /** A fountain of hearts, twice. */
    private fun celebrate() {
        celebratedAt = SystemClock.elapsedRealtime()
        ui.joy.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        ui.joy.fanOut(Reaction.LOVE)
        ui.joy.postDelayed({ ui.joy.fanOut(Reaction.LOVE) }, 700)
    }

    private fun copyCode(code: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.pair_code_title), code))
        pairingPage?.answer(R.string.pair_copied)
        ui.joy.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }

    private fun sendCode(code: String) {
        val text = getString(R.string.pair_send_text, "${code.take(4)} ${code.drop(4)}")
        openElsewhere(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
    }

    private fun invite() {
        val relay = relay() ?: return askForServer(::invite)
        val text = getString(R.string.invite_text, "$relay/join/${code()}")
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        startActivity(Intent.createChooser(send, null))
    }

    private fun startOver() {
        val showing = !pages.isEmpty
        prefs.edit().putString("code", newCode()).apply()
        showInvitation(replace = showing)
    }

    private fun askForCode() {
        val type = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        Sheet(this, R.string.code_title, R.string.code_text)
            .field("", R.string.code_hint, type, R.string.code_yes, code = true) { typed ->
                val code = typed.filterNot(Char::isWhitespace).uppercase()
                val good = code.matches(codePattern)
                if (good) prefs.edit().putString("code", code).apply() else toast(R.string.bad_code)
                if (good) pages.closeAll()
                good
            }.show()
    }

    /** Only needed once, by whoever sends the first invitation. */
    private fun askForServer(then: () -> Unit) {
        Sheet(this, R.string.server_title, R.string.server_text)
            .field(relay().orEmpty(), R.string.server_hint, InputType.TYPE_TEXT_VARIATION_URI, R.string.server_yes) {
                val address = it.trimEnd('/')
                val good = address.matches(relayPattern)
                if (good) {
                    prefs.edit().putString("relay", address).apply()
                    then()
                } else {
                    toast(R.string.bad_server)
                }
                good
            }.show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        acceptInvitation(intent)
        acceptMovie(intent)
    }

    /** Another app, such as BandwidthGoblin, hands over a movie. Its subtitles may come along. */
    private fun acceptMovie(intent: Intent) {
        val uri = intent.data?.takeIf { intent.action == Intent.ACTION_VIEW && it.scheme == "content" } ?: return
        val name = fileName(uri) ?: return
        if (party != null) return toast(R.string.movie_busy)
        pages.closeAll()
        chooseMovie(uri)
        val others = intent.clipData?.let { all -> List(all.itemCount) { all.getItemAt(it).uri } }.orEmpty()
        val found = others.filterNotNull().filter { it != uri && it.scheme == "content" }
            .map { SubtitleFile(it, fileName(it).orEmpty()) }.find(SubtitleFile::isSupported)
        if (found != null) {
            subtitles = found
            saveFile("subtitles", found.uri)
        }
        Toast.makeText(this, getString(R.string.movie_received, name), Toast.LENGTH_LONG).show()
    }

    /** Someone tapped an invitation link. Any website could have sent it, so ask. */
    private fun acceptInvitation(intent: Intent) {
        val tvCode = intent.data?.takeIf { it.scheme == "ketchi" && it.host == "tv" }?.lastPathSegment
        if (tvCode != null) {
            if (party == null && tvCode.matches(codePattern)) tvPages.join(tvCode)
            return
        }
        val pairingCode = intent.data?.takeIf { it.scheme == "ketchi" && it.host == "pair" }?.lastPathSegment
        if (pairingCode != null) {
            if (party != null || !pairingCode.matches(codePattern) || this.link.state() is LinkState.Paired) return
            Sheet(this, R.string.linked_title, R.string.linked_text)
                .primary(R.string.linked_yes) {
                    showPairing()
                    this.link.join(pairingCode)
                }
                .secondary(R.string.share_no)
                .show()
            return
        }
        val link = intent.data?.takeIf { it.scheme == "ketchi" && it.host == "join" } ?: return
        val code = link.lastPathSegment.orEmpty()
        val relay = link.getQueryParameter("relay").orEmpty().trimEnd('/')
        if (party != null || !code.matches(codePattern) || !relay.matches(relayPattern)) return
        if (code == code() && relay == relay()) return
        Sheet(this, R.string.invited_title, R.string.invited_text)
            .primary(R.string.invited_yes) { prefs.edit().putString("code", code).putString("relay", relay).apply() }
            .secondary(R.string.share_no)
            .show()
    }

    private fun canUseMicrophone() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** The camera is asked for too, but a call also works without it. */
    private fun withMicrophone(action: () -> Unit) {
        afterPermission = action
        val wanted = arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        if (wanted.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) return action()
        asking = true
        followSmallWindow()
        askForCallAccess.launch(wanted)
    }

    private fun offerCall() {
        val call = call ?: return
        if (call.state != CallState.NONE) return
        if (!partnerIsHere) return toast(R.string.call_needs_partner)
        Sheet(this, R.string.call_start_title, R.string.call_start_text)
            .item(getString(R.string.camera_front), getString(R.string.camera_front_text)) { useCamera(false, call::start) }
            .item(getString(R.string.camera_rear), getString(R.string.camera_rear_text)) { useCamera(true, call::start) }
            .secondary(R.string.share_no)
            .show()
    }

    private fun useCamera(rear: Boolean, then: () -> Unit) {
        call?.rearCamera = rear
        withMicrophone(then)
    }

    /** Larger where there is room for all of them in one row. */
    private fun sizeButtons() {
        val dp = resources.displayMetrics.density
        val roomy = ui.playerView.width > 600 * dp
        val side = ((if (roomy) 56 else 48) * dp).toInt()
        val padding = ((if (roomy) 13 else 12) * dp).toInt()
        val top = ui.playerView.findViewById<View>(R.id.say).parent as ViewGroup
        val bottom = chaptersButton.parent as ViewGroup
        for (button in top.children + bottom.children + ui.playerView.findViewById<View>(R.id.leave)) {
            if (button !is ImageButton) continue
            // The row at the bottom keeps its height, below the line of the movie.
            val inBottom = button.parent === bottom
            button.layoutParams = button.layoutParams.apply {
                width = side
                height = if (inBottom) (48 * dp).toInt() else side
            }
            button.scaleType = ImageView.ScaleType.FIT_CENTER
            val across = if (inBottom) minOf(padding, (9 * dp).toInt()).takeIf { roomy } ?: padding else padding
            button.setPadding(padding, across, padding, across)
        }
    }

    /** A small picture follows the finger, and the movie jumps when it lets go. */
    private fun prepareTimeBar() {
        val bar = ui.playerView.findViewById<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress)
        ui.previewPicture.clipToOutline = true // round like its edge
        bar.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) = follow(position)
            override fun onScrubMove(timeBar: TimeBar, position: Long) = follow(position)
            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                ui.preview.visibility = View.GONE
                makeRoom(false)
            }

            private fun follow(position: Long) {
                val movie = watched ?: return
                val length = player.duration.takeIf { it > 0 } ?: return
                if (preview == null && !streaming) preview = Preview(this@MainActivity, movie, ui.previewPicture::setImageBitmap)
                ui.previewPicture.visibility = if (streaming) View.GONE else View.VISIBLE
                ui.previewTime.text = placeOf(position)
                if (ui.preview.visibility != View.VISIBLE) makeRoom(true)
                ui.preview.visibility = View.VISIBLE
                ui.preview.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
                val half = ui.preview.measuredWidth / 2f
                val edge = 28 * resources.displayMetrics.density
                val at = edge + (ui.watch.width - 2 * edge) * position / length
                ui.preview.translationX = (at - half).coerceIn(0f, maxOf(0f, ui.watch.width - 2 * half))
                preview?.show(position)
            }
        })
    }

    /** Nothing lies over or under the small picture while the finger looks for a place. */
    private fun makeRoom(room: Boolean) {
        val inTheWay = listOf(
            ui.playerView.findViewById(androidx.media3.ui.R.id.exo_center_controls), ui.playerView.subtitleView, ui.loader, ui.subtitles, ui.said,
        )
        for (view in inTheWay) view?.animate()?.alpha(if (room) 0f else 1f)?.setDuration(if (room) 90 else 180)
    }

    private var endsAtShown = ""

    /** When the movie will be over if nobody pauses, in the phone's own way with 12 or 24 hours. */
    private fun showEndsAt() {
        val left = player.duration - player.currentPosition
        val words = if (player.duration <= 0 || player.playbackState == Player.STATE_ENDED) "" else {
            getString(R.string.ends_at, DateFormat.getTimeFormat(this).format(Date(System.currentTimeMillis() + left)))
        }
        if (words == endsAtShown) return
        endsAtShown = words
        endsAt.text = words
    }

    private fun prepareCallButtons() {
        callButton.setOnClickListener { offerCall() }
        hangUp.setOnClickListener { call?.end() }
        turnCamera.setOnClickListener { call?.turnCamera() }
        shareScreen.setOnClickListener { switchScreen() }
        ui.facesScreen.setOnClickListener { faceControl(::switchScreen) }
        cameraSwitch.setOnClickListener { call?.switchCamera() }
        microphoneSwitch.setOnClickListener { call?.switchMicrophone() }
        ui.facesHangUp.setOnClickListener { call?.end() }
        ui.facesTurn.setOnClickListener { faceControl { call?.turnCamera() } }
        ui.facesCamera.setOnClickListener { faceControl { call?.switchCamera() } }
        ui.facesMicrophone.setOnClickListener { faceControl { call?.switchMicrophone() } }
        ui.facesSay.setOnClickListener { openChat() }
        ui.facesLeave.setOnClickListener { leaveParty() }
        ui.facesMovie.setOnClickListener { returnToMovie() }
    }

    private fun switchScreen() {
        val call = call ?: return
        if (call.sharesScreen) return call.stopScreen()
        if (call.state != CallState.ON) return toast(R.string.call_needs_partner)
        asking = true
        followSmallWindow()
        askForScreen.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }

    /** Android wants the notice about it to be there first. */
    private fun startScreen(allowed: Intent) {
        CallService.start(this, screen = true)
        lifecycleScope.launch {
            var tries = 0
            while (!CallService.coversScreen && tries++ < 30) delay(100)
            if (inCall()) call?.shareScreen(allowed)
        }
    }

    private fun ImageButton.showSwitch(on: Boolean, onIcon: Int, offIcon: Int, turnOff: Int, turnOn: Int) {
        setImageResource(if (on) onIcon else offIcon)
        contentDescription = getString(if (on) turnOff else turnOn)
    }

    /** Something about the call has changed. */
    private fun showCall() {
        val call = call ?: return
        val state = call.state
        if (state == CallState.RINGING && callSheet == null) askToAnswer(call)
        if (state != CallState.RINGING) {
            val sheet = callSheet
            callSheet = null
            sheet?.close()
        }
        ui.callTile.visibility = if (small || strip || state == CallState.NONE || state == CallState.RINGING) View.GONE else View.VISIBLE
        ui.callTile.settle(false)
        val calling = state != CallState.NONE && state != CallState.RINGING
        keepCallGoing(calling)
        callButton.visibility = if (calling || visits != null) View.GONE else View.VISIBLE
        for (button in listOf(hangUp, cameraSwitch, microphoneSwitch)) {
            button.visibility = if (calling) View.VISIBLE else View.GONE
        }
        turnCamera.visibility = if (calling && call.canTurnCamera) View.VISIBLE else View.GONE
        shareScreen.visibility = if (state == CallState.ON) View.VISIBLE else View.GONE
        for (button in listOf(shareScreen, ui.facesScreen)) {
            button.setImageResource(if (call.sharesScreen) R.drawable.screen_on else R.drawable.screen)
            button.contentDescription = getString(if (call.sharesScreen) R.string.screen_stop else R.string.screen_share)
        }
        // Too small to read beside a movie, so it gets the whole screen.
        val shareBegan = call.partnerShares && !ui.callTile.theyShare
        ui.callTile.theyShare = call.partnerShares
        if (shareBegan && !small) {
            ui.playerView.player?.pause()
            showFaces(true)
        }
        microphoneSwitch.showSwitch(
            call.microphoneOn, R.drawable.microphone, R.drawable.microphone_off,
            R.string.call_microphone_off, R.string.call_microphone_on,
        )
        cameraSwitch.showSwitch(
            call.cameraOn, R.drawable.call, R.drawable.call_off, R.string.call_hide_me, R.string.call_show_me,
        )
        ui.facesMicrophone.showSwitch(
            call.microphoneOn, R.drawable.microphone, R.drawable.microphone_off,
            R.string.call_microphone_off, R.string.call_microphone_on,
        )
        ui.facesCamera.showSwitch(
            call.cameraOn, R.drawable.call, R.drawable.call_off, R.string.call_hide_me, R.string.call_show_me,
        )
        ui.facesTurn.visibility = if (call.canTurnCamera) View.VISIBLE else View.GONE
        ui.callTile.weAreSeen = call.cameraOn
        if (!calling && ui.callTile.full) {
            // They said goodbye. Without a movie to go back to, that's the end.
            val over = closedMovie || player.playbackState == Player.STATE_ENDED
            showFaces(false)
            if (over) ui.root.post { if (!inCall()) leaveParty() } // unless they called again at once
        }
        val seen = state == CallState.ON && call.seesPartner
        if (seen) presence?.start() else presence?.stop()
        ui.partnerVideo.alpha = if (seen) 1f else 0f
        ui.ownVideo.alpha = if (call.cameraOn) 1f else 0f
        ui.callStatus.visibility = if (seen) View.GONE else View.VISIBLE
        ui.callStatus.setText(
            when (state) {
                CallState.CALLING -> R.string.call_calling
                CallState.RECONNECTING -> R.string.call_reconnecting
                CallState.ON -> R.string.call_camera_off
                else -> R.string.call_connecting
            },
        )
    }

    private fun keepCallGoing(calling: Boolean) {
        if (calling == callIsKept) return
        // It can only begin while KetChi is on the screen. If that's not now, onStart tries again.
        if (calling && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        callIsKept = calling
        if (calling) CallService.start(this) else CallService.stop(this)
    }

    private fun inCall() = call?.state.let { it != null && it != CallState.NONE && it != CallState.RINGING }

    /** Closing the movie during a call leaves the two of you with each other first. */
    /** A swipe from the edge is easily made by accident, and would end the movie for both. */
    private fun leaveOnSecondBack() {
        val now = SystemClock.elapsedRealtime()
        if (now - backAt < 2_500) return closeMovie()
        backAt = now
        Toast.makeText(this, R.string.back_again, Toast.LENGTH_SHORT).show()
    }

    private fun closeMovie() {
        if (!inCall() || ui.callTile.full) return leaveParty()
        ui.playerView.player?.pause()
        closedMovie = true
        call?.showFaces()
        showFaces(true)
    }

    /** A tap on the partner: the movie waits, and the two of you see each other large. */
    private fun talk() {
        if (call?.state != CallState.ON) return
        ui.playerView.player?.pause()
        call?.showFaces()
        showFaces(true)
    }

    private fun returnToMovie() {
        val shared = ui.playerView.player ?: return
        showFaces(false)
        if (shared.playbackState == Player.STATE_ENDED) shared.seekTo(0)
        shared.play()
    }

    /** The call takes the whole screen, whichever way the phone is held. */
    private fun showFaces(full: Boolean) {
        if (full == ui.callTile.full || full && !inCall()) return
        ui.callTile.full = full
        if (!full) closedMovie = false
        val ended = player.playbackState == Player.STATE_ENDED
        ui.facesMovie.setText(if (ended) R.string.faces_again else R.string.faces_back)
        // With auto-rotate off, the picture stays as it is instead of turning with the phone.
        val turns = Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        requestedOrientation = if (full && turns) {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        if (full) {
            ui.playerView.hideController()
            showFaceControls()
        } else {
            ui.faces.removeCallbacks(hideFaceControls)
            ui.faces.visibility = View.GONE
        }
    }

    private fun faceControl(action: () -> Unit) {
        action()
        showFaceControls()
    }

    private fun showFaceControls() {
        ui.faces.removeCallbacks(hideFaceControls)
        ui.faces.animate().cancel()
        ui.faces.visibility = View.VISIBLE
        ui.faces.animate().alpha(1f).setDuration(180).withEndAction(null)
        ui.faces.postDelayed(hideFaceControls, 4_000)
    }

    private val hideFaceControls = Runnable {
        ui.faces.animate().alpha(0f).setDuration(400).withEndAction { ui.faces.visibility = View.GONE }
    }

    private fun keepMoment() {
        call?.takeMoment { people ->
            showHeart()
            lifecycleScope.launch {
                val saved = withContext(Dispatchers.IO) { moments.save(people) }
                if (!saved) toast(R.string.moment_not_saved)
            }
        }
    }

    /** All that either of them sees of a photo, so the movie goes on undisturbed. */
    private fun showHeart() {
        ui.heart.animate().cancel()
        ui.heart.visibility = View.VISIBLE
        ui.heart.alpha = 0f
        ui.heart.translationY = 0f
        ui.heart.animate().alpha(1f).setDuration(250).withEndAction(null)
        ui.heart.removeCallbacks(hideHeart)
        ui.heart.postDelayed(hideHeart, 950)
    }

    private val hideHeart = Runnable {
        val up = -24 * resources.displayMetrics.density
        ui.heart.animate().alpha(0f).translationY(up).setDuration(700).withEndAction { ui.heart.visibility = View.GONE }
    }

    /** A little diary of the movies they finished together. It stays on this phone. */
    private fun rememberMovie() {
        val file = (if (streaming) planCard.partnerMovie?.name else watched?.let(::fileName)) ?: return
        val name = file.substringBeforeLast('.').replace('.', ' ').replace('_', ' ').trim()
        val now = System.currentTimeMillis()
        val seen = moviesTogether()
        if (seen.any { it.first == name && now - it.second < DateUtils.DAY_IN_MILLIS }) return
        val all = JSONArray()
        for ((title, at) in listOf(name to now) + seen) all.put(JSONObject().put("name", title).put("at", at))
        prefs.edit().putString("together", all.toString()).apply()
    }

    private fun moviesTogether(): List<Pair<String, Long>> {
        val all = JSONArray(prefs.getString("together", "[]"))
        return List(all.length()) { all.getJSONObject(it).run { getString("name") to getLong("at") } }
    }

    private fun showMoments() {
        lifecycleScope.launch {
            val all = withContext(Dispatchers.IO) { moments.all() }
            val text = if (all.isEmpty()) R.string.moments_none else R.string.moments_text
            val page = Page(pages, getString(R.string.moments), getString(text))
            val shown = all.map { moment ->
                val day = DateUtils.formatDateTime(this@MainActivity, moment.takenAt, DateUtils.FORMAT_SHOW_DATE)
                val time = DateUtils.formatDateTime(this@MainActivity, moment.takenAt, DateUtils.FORMAT_SHOW_TIME)
                moment to page.pictureItem(day, time, stay = true) { showMoment(moment, "$day, $time") }
            }
            for ((name, at) in moviesTogether()) {
                val day = DateUtils.formatDateTime(this@MainActivity, at, DateUtils.FORMAT_SHOW_DATE)
                page.item(name, getString(R.string.together_on, day), stay = true) {}
            }
            page.show()
            for ((moment, show) in shown) show(withContext(Dispatchers.IO) { moments.picture(moment) })
        }
    }

    private fun showMoment(moment: Moment, taken: String) {
        Sheet(this, getString(R.string.moment), taken)
            .item(R.string.moment_open) {
                val open = Intent(Intent.ACTION_VIEW).setDataAndType(moment.uri, "image/jpeg")
                openElsewhere(open.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
            .primary(R.string.moment_share) {
                val send = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, moment.uri)
                openElsewhere(Intent.createChooser(send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
            }
            .show()
    }

    private fun openElsewhere(intent: Intent) = try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        toast(R.string.moment_no_app)
    }

    private fun askToAnswer(ringing: Call) {
        var answered = false
        var sheet: Sheet? = null
        sheet = Sheet(this, R.string.call_incoming, R.string.call_incoming_text)
            .item(getString(R.string.answer_front), getString(R.string.camera_front_text)) {
                answered = true
                useCamera(false, ringing::answer)
            }
            .item(getString(R.string.answer_rear), getString(R.string.camera_rear_text)) {
                answered = true
                useCamera(true, ringing::answer)
            }
            .secondary(R.string.share_no)
            .onClosed {
                // A second ring has its own sheet, which this one mustn't answer for.
                if (callSheet === sheet) {
                    callSheet = null
                    // Runs after the button's own action, if there was one.
                    ui.root.post { if (!answered && callSheet == null && ringing.state == CallState.RINGING) ringing.end() }
                }
            }
        callSheet = sheet
        sheet.show()
    }

    /** The messages beside the movie, which goes on. */
    private fun openChat(write: Boolean = false) {
        lifecycleScope.launch {
            val lines = withContext(Dispatchers.IO) { chat.latest(MOST_CHAT) }.asReversed()
            if (small || isDestroyed) return@launch
            ui.said.clear()
            showUnread(false)
            ui.playerView.hideController()
            val toAll = party != null && isCrowd()
            ui.chatPanel.open(if (toAll) groupLines.toList() else lines, overMovie = party != null, toAll)
            goBack.isEnabled = true
            ui.chatPanel.canSpeak = !inCall() && !toAll
            if (write) ui.chatPanel.write()
        }
    }

    private fun makeRoomForWords(taken: Rect) {
        if (party == null) return
        strip = !taken.isEmpty
        for (view in listOf(ui.playerView, ui.subtitles)) {
            val place = view.layoutParams as FrameLayout.LayoutParams
            if (place.rightMargin == taken.right && place.bottomMargin == taken.bottom) continue
            place.setMargins(0, 0, taken.right, taken.bottom)
            view.layoutParams = place
        }
        showCall()
    }

    /** The partner gave one of the messages a heart, or took it back. */
    private fun loved(id: String, on: Boolean) {
        ui.chatPanel.love(id, on)
        if (on && party != null && !ui.chatPanel.isOpen) showReaction(Reaction.LOVE)
    }

    /** Fingers draw on the movie, for both to see, until "Done". */
    private fun draw(on: Boolean) {
        if (on) closeChat()
        ui.playerView.hideController()
        ui.drawing.isDrawing = on
        Motion.show(ui.drawingDone, on)
    }

    private fun record() {
        if (!canUseMicrophone()) {
            afterPermission = { toast(R.string.voice_hold) }
            asking = true
            followSmallWindow()
            return askForCallAccess.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        }
        VoicePlayer.stop()
        if (!recorder.start()) return toast(R.string.voice_busy)
        quieten(true)
        ui.chatPanel.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun sendRecording() {
        if (!recorder.isRecording) return
        val recorded = recorder.stop()
        quieten(false)
        ui.chatPanel.showRecording(null)
        val (file, shape) = recorded ?: return toast(R.string.voice_hold)
        val sound = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
        val id = post.send(Letter.VOICE, sound, about = shape.toString())
        file.copyTo(chat.voiceFile(id), overwrite = true)
        val line = ChatLine(id, "", ours = true, System.currentTimeMillis(), voice = shape)
        chat.add(line)
        ui.chatPanel.add(line)
    }

    // ---- Secret notes ----

    /** Where the movie was a moment ago, to notice when it passes a note. */
    private var secretsFrom = 0L
    private val secretsDue = ArrayDeque<SecretNote>()

    /** The partner's notes open when their scene comes. Those that were skipped wait for the end. */
    private fun lookForSecrets() {
        val now = player.currentPosition
        val over = opened && player.playbackState == Player.STATE_ENDED
        val print = if (streaming) planCard.partnerMovie?.fingerprint else movieInfo?.fingerprint
        val passed = when {
            over -> post.secrets.between(-1, Long.MAX_VALUE, player.duration, print)
            player.isPlaying && now - secretsFrom in 1..PASSES_MS -> post.secrets.between(secretsFrom, now, player.duration, print)
            else -> emptyList()
        }
        secretsFrom = now
        for (note in passed) if (secretsDue.none { it.id == note.id }) secretsDue += note
        if (secretsDue.isEmpty() || small || ui.secret.visibility == View.VISIBLE) return
        val note = secretsDue.removeFirst()
        post.secrets.found(post, note)
        ui.secret.show(note, chat.voiceFile(note.id))
        ui.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun secretFound(id: String) {
        val line = post.secrets.wasFound(id) ?: return
        if (ui.chatPanel.isOpen) ui.chatPanel.add(line)
        toast(R.string.secret_found)
    }

    /** Words or a voice for a later scene. */
    @SuppressLint("ClickableViewAccessibility") // writing works for everybody
    private fun hideSecret() {
        val duration = player.duration
        if (party == null || !opened || duration < 60_000) return
        val print = (if (streaming) planCard.partnerMovie?.fingerprint else movieInfo?.fingerprint).orEmpty()
        val here = player.currentPosition
        // Not for right now: that is what messages are for.
        var place = minOf(here + 10 * 60_000, (here + duration) / 2)
        closeChat()

        val dp = resources.displayMetrics.density
        val time = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(getColor(R.color.text))
            text = getString(R.string.secret_at, placeOf(place))
        }
        val bar = SeekBar(this).apply {
            max = (duration / 1_000).toInt()
            progress = (place / 1_000).toInt()
            contentDescription = getString(R.string.secret_place)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, now: Int, byHand: Boolean) {
                    place = now * 1_000L
                    time.text = getString(R.string.secret_at, placeOf(place))
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        val sheet = Sheet(this, R.string.secret_title, R.string.secret_text)
        fun hide(words: String, voice: VoiceShape? = null, sound: ByteArray? = null) {
            post.secrets.hide(post, place.coerceIn(1_000, duration - 1_000), duration, print, words, voice, sound)
            Toast.makeText(this, getString(R.string.secret_hidden, placeOf(place)), Toast.LENGTH_LONG).show()
        }
        sheet.custom(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (6 * dp).toInt(), 0, (10 * dp).toInt())
            addView(time)
            addView(bar)
        })
        sheet.field("", R.string.secret_hint, InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT, R.string.secret_hide) { words ->
            if (words.isNotEmpty()) hide(words)
            words.isNotEmpty()
        }
        // A call has the microphone already.
        if (!inCall()) {
            val speak = layoutInflater.inflate(R.layout.field_button, null) as Button
            val voice = VoiceRecorder(this)
            speak.setText(R.string.secret_speak)
            speak.setBackgroundResource(R.drawable.field)
            speak.setTextColor(getColor(R.color.text))
            speak.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (52 * dp).toInt()).apply {
                topMargin = (8 * dp).toInt()
                bottomMargin = (4 * dp).toInt()
            }
            fun finish() {
                if (!voice.isRecording) return
                val recorded = voice.stop()
                quieten(false)
                speak.setText(R.string.secret_speak)
                val (file, shape) = recorded ?: return toast(R.string.voice_hold)
                hide("", shape, file.readBytes())
                sheet.close()
            }
            voice.onSound = { millis, _ -> speak.text = getString(R.string.voice_recording, millis / 1_000) }
            voice.onFull = ::finish
            speak.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> when {
                        !canUseMicrophone() -> {
                            afterPermission = { toast(R.string.voice_hold) }
                            asking = true
                            followSmallWindow()
                            askForCallAccess.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                        }
                        voice.start() -> {
                            VoicePlayer.stop()
                            quieten(true)
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        }
                        else -> toast(R.string.voice_busy)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> finish()
                }
                true
            }
            sheet.custom(speak).onClosed { finish() }
        }
        sheet.atSide().show()
    }

    /** The movie makes room for a voice. */
    private fun quieten(quiet: Boolean) {
        voiceMessage = quiet
        makeRoom()
    }

    private var voiceMessage = false
    private var talking = false
    private var loudness = ValueAnimator()

    /** Down quickly, or the first words are lost, and back up gently. */
    private fun makeRoom() {
        val goal = if (voiceMessage) 0.15f else if (talking) 0.3f else 1f
        loudness.cancel()
        loudness = ValueAnimator.ofFloat(player.volume, goal).apply {
            duration = if (goal < player.volume) 150 else 700
            addUpdateListener { player.volume = it.animatedValue as Float }
            start()
        }
    }

    /** Dots, until their words come or they stop. */
    private fun showTyping(on: Boolean) {
        ui.root.removeCallbacks(stopTyping)
        if (on) ui.root.postDelayed(stopTyping, TYPING_MS)
        ui.chatPanel.showTyping(on && ui.chatPanel.isOpen)
        ui.said.showTyping(on && !ui.chatPanel.isOpen && !small)
    }

    private val stopTyping = Runnable { showTyping(false) }

    /** A dot on the button, until the messages are opened. */
    private fun showUnread(unread: Boolean) {
        val sign = if (unread) R.drawable.say_unread else R.drawable.say
        ui.playerView.findViewById<ImageButton>(R.id.say).setImageResource(sign)
        ui.chat.setImageResource(sign)
    }

    private fun closeChat() {
        ui.chatPanel.close()
        if (party != null) hideBars() else goBack.isEnabled = !pages.isEmpty
    }

    private val hideBarsSoon = Runnable { if (party != null) hideBars() }

    private fun hideBars() = WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())

    /** New words from the partner. */
    private fun hear(line: ChatLine) {
        val words = if (line.voice == null) line.words else getString(R.string.voice_arrived)
        showTyping(false)
        if (ui.chatPanel.isOpen) return ui.chatPanel.add(line)
        showUnread(true)
        // The small window has no room for words, and the first screen has none over it.
        if (small || party == null) Toast.makeText(this, "💬 " + Hearts.plain(words), Toast.LENGTH_LONG).show() else ui.said.show(words, ours = false)
    }

    /** What the two of them want to watch, on both phones. */
    private fun showNext(replace: Boolean = false) {
        val movies = post.next.all().asReversed()
        val page = Page(pages, getString(R.string.next), getString(if (movies.isEmpty()) R.string.next_none else R.string.next_text))
        nextPage = page
        page.field("", R.string.next_hint, InputType.TYPE_TEXT_FLAG_CAP_WORDS, R.string.next_add, stay = true) { title ->
            if (title.isNotEmpty()) {
                val id = post.send(Letter.NEXT, title.take(120))
                post.next.add(NextMovie(id, title.take(120), ours = true))
                showNextRow()
                showNext(replace = true)
            }
            title.isNotEmpty()
        }
        for (movie in movies) {
            page.item(movie.title, getString(if (movie.ours) R.string.next_yours else R.string.next_theirs), stay = true) {
                Sheet(this, movie.title, null)
                    .primary(R.string.next_watched) { takeOffList(movie, watched = true) }
                    .item(getString(R.string.next_remove)) { takeOffList(movie, watched = false) }
                    .secondary(R.string.next_keep)
                    .show()
            }
        }
        page.show(replace)
    }

    private fun takeOffList(movie: NextMovie, watched: Boolean) {
        post.next.remove(movie.id)
        post.send(Letter.NEXT_DONE, movie.title, about = movie.id)
        if (watched) celebrate()
        showNextRow()
        showNext(replace = true)
    }

    private fun heardOfMovie(letter: Letter) {
        if (letter.kind == Letter.NEXT) {
            Toast.makeText(this, getString(R.string.next_arrived, letter.text), Toast.LENGTH_LONG).show()
        }
        showNextRow()
        if (nextPage?.isInFront == true) showNext(replace = true)
    }

    private fun showNextRow() {
        val movies = post.next.all()
        val detail = when (movies.size) {
            0 -> getString(R.string.next_row_none)
            1 -> movies.last().title
            else -> getString(R.string.next_row_more, movies.last().title, movies.size - 1)
        }
        ui.next.showRow(getString(R.string.next), detail)
    }

    private fun askToDeleteChat() = Sheet(this, R.string.chat_delete, R.string.chat_delete_text)
        .holdPrimary(R.string.delete_yes) {
            chat.deleteAll()
            toast(R.string.chat_deleted)
        }
        .secondary(R.string.delete_no)
        .show()

    private fun react(reaction: Reaction) {
        call?.react(reaction)
        group?.react(reaction)
        showReaction(reaction)
    }

    /** Around the partner's picture. Without a call, from the bottom out to both sides. */
    private fun showReaction(reaction: Reaction) {
        val tile = ui.callTile
        val dp = resources.displayMetrics.density
        val (width, height) = ui.watch.width.toFloat() to ui.watch.height.toFloat()
        val area = when {
            tile.visibility != View.VISIBLE || call?.seesPartner != true -> return ui.reactions.fanOut(reaction)
            tile.full -> RectF(width / 2 - 120 * dp, height * 0.3f, width / 2 + 120 * dp, height * 0.75f)
            else -> RectF(tile.x, tile.y, tile.x + tile.width, tile.y + tile.height)
        }
        ui.reactions.play(reaction, area)
    }

    private fun pin(words: String) {
        if (words.isEmpty()) return
        takenDown = null
        party?.pin(words)
        val line = ChatLine("", words, ours = true, System.currentTimeMillis())
        chat.add(line)
        if (ui.chatPanel.isOpen) ui.chatPanel.add(line)
    }

    private fun showPinned() {
        val pinned = party?.pinned()
        val theirs = pinned?.takeIf { (_, ours) -> !ours }?.first
        if (theirs != null && theirs != pinnedInChat) {
            val line = ChatLine("", theirs, ours = false, System.currentTimeMillis())
            chat.add(line)
            if (ui.chatPanel.isOpen) ui.chatPanel.add(line)
        }
        pinnedInChat = theirs
        val words = pinned?.let { (words, ours) -> if (ours) getString(R.string.said_sent, words) else words }
        // After a while it must be a new one with the same words.
        val old = SystemClock.elapsedRealtime() - takenDownAt > 5_000
        if (words != takenDown || old && partnerIsHere) takenDown = null
        val show = words != null && takenDown == null
        if (show && ui.pinned.text.toString() != words) ui.pinned.text = words
        ui.pinned.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun useChapters(found: List<Chapter>) {
        chapters = found
        chaptersButton.visibility = if (found.isEmpty()) View.GONE else View.VISIBLE
        chapterName.text = ""
        val starts = found.map(Chapter::start).filter { it > 0 }.toLongArray()
        ui.playerView.setExtraAdGroupMarkers(starts, BooleanArray(starts.size)) // small marks on the timeline
    }

    private fun chapterAt(position: Long) = chapters.indexOfLast { it.start <= position }

    private fun nameOf(index: Int) =
        chapters[index].name.ifEmpty { getString(R.string.chapter_number, index + 1) }

    /** Jumping to a chapter moves both of them, like any other jump. */
    private fun showChapters() {
        val sheet = Sheet(this, R.string.chapters)
        val now = chapterAt(player.currentPosition)
        chapters.forEachIndexed { index, chapter ->
            val end = chapters.getOrNull(index + 1)?.start ?: player.duration
            val start = DateUtils.formatElapsedTime(chapter.start / 1000)
            val length = DateUtils.formatElapsedTime((end - chapter.start).coerceAtLeast(0) / 1000)
            val detail = if (index == now) R.string.chapter_now else R.string.chapter_detail
            sheet.item(nameOf(index), getString(detail, start, length)) {
                ui.playerView.player?.seekTo(chapter.start)
            }
        }
        sheet.show()
    }

    private fun say(words: String) {
        if (words.isEmpty()) return
        if (party != null && isCrowd()) return sayToAll(words)
        val line = ChatLine(post.send(Letter.SAY, words), words, ours = true, System.currentTimeMillis())
        chat.add(line)
        if (atTheirTv) call?.sendChat(line.id, words)
        if (PhoneLink.knowsTv(this)) ownTv.showChat(line.id, words, ours = true)
        if (ui.chatPanel.isOpen) {
            ui.chatPanel.add(line)
        } else {
            ui.said.show(words, ours = true)
        }
    }

    /** Shows the movies on this phone, after asking once if KetChi may look for them. */
    private fun askForMovie() {
        if (library.canSearch() || prefs.getBoolean("choosesFiles", false)) return showMovies()
        val text = getString(R.string.access_text) + " " + getString(R.string.access_text_settings)
        Sheet(this, getString(R.string.access_title), text)
            .primary(R.string.access_yes) { askForAccess() }
            .secondary(R.string.access_no) {
                prefs.edit().putBoolean("choosesFiles", true).apply()
                showMovies()
            }
            .show()
    }

    private fun askForAccess() {
        try {
            openAccessSettings.launch(Library.accessSettings(this))
        } catch (_: ActivityNotFoundException) {
            prefs.edit().putBoolean("choosesFiles", true).apply()
            showMovies()
        }
    }

    /** Asked from the settings, or on the way to choosing a movie. */
    private fun accessAnswered() {
        if (library.canSearch()) findSubtitlesBesideMovie()
        if (pages.isEmpty) showMovies() else showSettings(replace = true)
    }

    /** Movies only: clips from chats and the camera would bury them, so those have their own page. */
    private fun sizeName(bytes: Long): String = Formatter.formatShortFileSize(this, bytes)

    /** The biggest videos and other things that can go, for phones that are always full. */
    private fun showRoom(replace: Boolean = false) {
        lifecycleScope.launch {
            val (videos, old) = withContext(Dispatchers.IO) {
                val videos = if (library.canSearch()) library.movies().sortedByDescending { it.size } else emptyList()
                videos.filter(library::exists).take(MOST_MOVIES) to library.oldDownloads()
            }
            if (party != null || isDestroyed) return@launch
            val text = if (library.canSearch()) R.string.room_text else R.string.room_access
            val page = Page(pages, getString(R.string.room_title), getString(text, sizeName(library.freeSpace())))
            if (!library.canSearch()) page.primary(R.string.access_yes) { askForAccess() }
            if (old.isNotEmpty()) {
                val size = sizeName(old.sumOf { it.length() })
                page.item(getString(R.string.room_old), getString(R.string.room_old_text, size), stay = true) {
                    askToDelete(getString(R.string.room_old), size) { library.delete(old) }
                }
            }
            val shown = videos.map { found ->
                val length = if (found.duration > 0) ", " + DateUtils.formatElapsedTime(found.duration / 1000) else ""
                found to page.pictureItem(found.name, sizeName(found.size) + length, stay = true) {
                    askToDelete(found.name, sizeName(found.size)) { isStill(found.uri, found.name) && library.delete(found.uri) }
                }
            }
            page.item(getString(R.string.room_phone), getString(R.string.room_phone_text), stay = true) {
                openElsewhere(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
            }
            showPictures(page, shown, replace)
        }
    }

    private fun askToDelete(name: String, size: String, delete: () -> Boolean) {
        Sheet(this, getString(R.string.room_delete), getString(R.string.room_delete_text, name, size))
            .holdPrimary(R.string.delete_yes) {
                if (delete()) {
                    Toast.makeText(this, getString(R.string.deleted, size), Toast.LENGTH_LONG).show()
                } else {
                    toast(R.string.not_deleted)
                }
                showRoom(replace = true)
            }
            .secondary(R.string.delete_no)
            .show()
    }

    private fun showMovies(short: Boolean = false) {
        lifecycleScope.launch {
            val videos = if (library.canSearch()) withContext(Dispatchers.IO) { library.movies() } else emptyList()
            val (movies, clips) = videos.partition { (it.duration >= MOVIE_MS || it.duration == 0L) != short }
            if (party != null || isDestroyed) return@launch
            val none = movies.isEmpty() && library.canSearch()
            val page = Page(pages, getString(
                when {
                    short -> R.string.movies_short
                    none -> R.string.movies_none
                    else -> R.string.movies_title
                },
            ), library.freeSpace().takeIf { it < NEARLY_FULL && !short }?.let { getString(R.string.room_low, sizeName(it)) })
            val shown = movies.take(MOST_MOVIES).map { found ->
                val size = Formatter.formatShortFileSize(this@MainActivity, found.size)
                val length = if (found.duration > 0) DateUtils.formatElapsedTime(found.duration / 1000) + ", " else ""
                found to page.pictureItem(found.name, length + size) {
                    if (short) pages.closeAll()
                    chooseMovie(found.uri)
                }
            }
            if (short) return@launch showPictures(page, shown)
            if (clips.isNotEmpty()) {
                page.item(getString(R.string.movies_short), getString(R.string.movies_short_text), stay = true, icon = R.drawable.set_moments) { showMovies(short = true) }
            }
            packageManager.getLaunchIntentForPackage(GOBLIN)?.let { goblin ->
                page.item(getString(R.string.movie_download), getString(R.string.movie_download_text), stay = true, icon = R.drawable.set_download) {
                    openElsewhere(goblin)
                }
            }
            if (!planCard.partnerIsWeb) page.item(getString(R.string.movie_from_partner), getString(R.string.movie_from_partner_text), icon = R.drawable.set_partner) {
                setStreaming(true)
                showNextStep()
            }
            page.item(getString(R.string.movie_from_phone), getString(R.string.movie_from_phone_text), icon = R.drawable.set_find) {
                pickMovie.launch(arrayOf("video/*", "application/octet-stream"))
            }
            page.item(getString(R.string.room), getString(R.string.room_free, sizeName(library.freeSpace())), stay = true, icon = R.drawable.set_room) { showRoom() }
            showPictures(page, shown)
        }
    }

    private suspend fun showPictures(page: Page, shown: List<Pair<FoundMovie, (Bitmap?) -> Unit>>, replace: Boolean = false) {
        page.show(replace)
        for ((found, show) in shown) show(withContext(Dispatchers.IO) { library.picture(found) })
    }

    private fun chooseMovie(uri: Uri) {
        saveFile("movie", uri)
        prefs.edit().remove("subtitles").apply()
        setStreaming(false)
        subtitles = null
        showMovie(uri)
        findSubtitlesBesideMovie()
        showNextStep()
    }

    /** Once the partner has a movie, or our download of it is done, choose it without being asked. */
    private suspend fun findPartnersMovie() {
        val theirs = planCard.partnerMovie?.takeIf { visits == null } ?: return
        if (streaming || movie != null && fileName(movie!!) != null || !library.canSearch()) return
        val found = withContext(Dispatchers.IO) { library.find(theirs) } ?: return
        if (party != null) return
        chooseMovie(found.uri)
        Toast.makeText(this, getString(R.string.found_movie, found.name), Toast.LENGTH_LONG).show()
    }

    private fun offerToDelete(finished: Uri) {
        val name = fileName(finished) ?: return
        val size = try {
            contentResolver.openFileDescriptor(finished, "r")?.use { it.statSize }
        } catch (_: Exception) {
            null
        } ?: return
        val space = Formatter.formatShortFileSize(this, size)
        Sheet(this, getString(R.string.delete_title), getString(R.string.delete_text, name, space))
            .holdPrimary(R.string.delete_yes) {
                if (!library.delete(finished)) return@holdPrimary toast(R.string.not_deleted)
                Toast.makeText(this, getString(R.string.deleted, space), Toast.LENGTH_LONG).show()
                prefs.edit().remove("movie").remove("subtitles").remove("position:$finished").apply()
                unfinished.forget(finished)
                movie = null
                movieInfo = null
                readingMovie = false
                subtitles = null
                showMovieRow(null)
                showNextStep()
            }
            .secondary(R.string.delete_no)
            .show()
    }

    private fun setStreaming(stream: Boolean) {
        streaming = stream
        prefs.edit().putBoolean("streaming", stream).apply()
        if (stream) showMovieRow(getString(R.string.row_movie_stream))
    }

    /** Only on this phone: the two screens may have different shapes. */
    private fun showPictureSize() {
        val (mode, name) = PICTURE_SIZES[pictureSize()]
        ui.playerView.resizeMode = mode
        ui.playerView.findViewById<View>(R.id.pictureSize).stateDescription = getString(name)
        placeSubtitles()
    }

    /** Black bars that are part of the film itself. */
    private var bars: Bars? = null

    private fun lookForBars(movie: Uri) {
        bars = null
        lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) { blackBars(this@MainActivity, movie) }
            if (party == null || watched != movie) return@launch
            bars = found
            placeSubtitles()
        }
    }

    /** Crop also cuts off the bars in the film itself. Below the picture, the subtitles get the black part if they fit there. */
    private fun placeSubtitles() {
        val picture = ui.playerView.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
        val crop = ui.playerView.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT
        val bars = bars
        val larger = if (crop && bars != null) 1 / (1 - bars.top - bars.bottom) else 1f
        // It grows around the point that keeps the film in the middle. A call may move the picture aside, so that stays free.
        picture.pivotX = picture.width / 2f
        picture.pivotY = picture.height * if (bars != null) bars.top / (bars.top + bars.bottom) else 0.5f
        picture.scaleX = larger
        picture.scaleY = larger
        val inside = if (crop) 0f else (bars?.bottom ?: 0f) * picture.height
        ui.subtitles.bar = maxOf(0f, ui.playerView.height - picture.bottom + inside)
    }

    /** Fill cuts off the picture's edges, and the subtitles are drawn on the picture. */
    private fun keepSubtitlesInSight() {
        val picture = ui.playerView.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
        picture.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val across = maxOf(0, (right - left - ui.playerView.width) / 2)
            val down = maxOf(0, (bottom - top - ui.playerView.height) / 2)
            picture.post {
                ui.playerView.subtitleView?.setPadding(across, down, across, down)
                placeSubtitles()
            }
        }
    }

    /** Kept as the mode itself, so a new size in the list never changes what somebody chose. Up to 0.1.9 it was the place in the list. */
    private fun pictureSize(): Int {
        val mode = prefs.getInt("pictureMode", -1)
        val place = PICTURE_SIZES.indexOfFirst { it.first == mode }
        return if (place >= 0) place else prefs.getInt("pictureSize", 0).coerceIn(PICTURE_SIZES.indices)
    }

    private fun nextPictureSize() {
        val next = (pictureSize() + 1) % PICTURE_SIZES.size
        prefs.edit().putInt("pictureMode", PICTURE_SIZES[next].first).apply()
        showPictureSize()
        pictureSizeName?.cancel()
        pictureSizeName = Toast.makeText(this, PICTURE_SIZES[next].second, Toast.LENGTH_SHORT).apply { show() }
    }

    private fun speakerInCalls() = prefs.getBoolean("speakerInCalls", true)

    private fun phoneSpeaker() = sound.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .find { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

    /** During a call the call keeps the headphones, and the movie plays from the phone itself. */
    private fun routeSound() {
        val inCall = sound.mode == AudioManager.MODE_IN_CALL || sound.mode == AudioManager.MODE_IN_COMMUNICATION
        val device = if (inCall && speakerInCalls()) phoneSpeaker() else null
        (player as? ExoPlayer)?.setPreferredAudioDevice(device)
    }

    // Audio focus is deliberately not requested: couples are often on a voice call while
    // watching, and the call would otherwise silence or pause the movie.
    private fun androidPlayer(): Player = ExoPlayer.Builder(this)
        .setRenderersFactory(DefaultRenderersFactory(this).setEnableDecoderFallback(true))
        .setMediaSourceFactory(DefaultMediaSourceFactory(Mended(MovieFiles(this) { partnerMovie }) { gaps }))
        .setLoadControl(loadControl())
        .setHandleAudioBecomingNoisy(true)
        .build()
        .apply {
            // Subtitles inside the file show by themselves too, in the phone's language or English.
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setPreferredTextLanguages(*listOfNotNull(prefs.getString("language.words", null), Locale.getDefault().language, "en").toTypedArray())
                .setSelectUndeterminedTextLanguage(true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, prefs.getString("language.words", null) == "off" && shownSubtitles == null)
                .setPreferredAudioLanguage(prefs.getString("language.sound", null))
                .build()
        }

    /** Fetch a streamed movie as fast as the connection allows, up to about a third of our memory. */
    private fun loadControl(): LoadControl {
        // The file is right here, so there's no need to fill the memory with minutes of it.
        if (!streaming) {
            return DefaultLoadControl.Builder()
                .setBufferDurationsMs(2_500, 15_000, 500, 1_500)
                .setTargetBufferBytes(32 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        }
        val memory = getSystemService(ActivityManager::class.java).largeMemoryClass * 1024 * 1024
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(STREAM_AHEAD_MS, STREAM_AHEAD_MS, 2_500, 5_000)
            .setTargetBufferBytes(memory / if (Strength.goEasy(this)) 5 else 3)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
    }

    private fun usePlayer(new: Player) {
        if (::player.isInitialized) {
            player.removeListener(playerListener)
            ui.playerView.player = null
            player.release()
        }
        loudness.cancel()
        new.volume = if (::player.isInitialized) player.volume else 1f
        player = new
        openingSince = 0
        everReady = false
        makeRoom()
        player.addListener(playerListener)
        ui.playerView.player = SharedPlayer(player, ::countFirst, ::shareState)
        ui.subtitles.show(emptyList())
        // After the player view's own listener, so ours has the last word.
        player.addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                ui.playerView.subtitleView?.setCues(ui.subtitles.show(cueGroup.cues))
            }
        })
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun chooseDarkness(look: Int) {
        prefs.edit().putInt("look", look).apply()
        // Android remembers it for KetChi, and applies it before the first picture the next time.
        getSystemService(UiModeManager::class.java).setApplicationNightMode(
            listOf(UiModeManager.MODE_NIGHT_AUTO, UiModeManager.MODE_NIGHT_NO, UiModeManager.MODE_NIGHT_YES)[look],
        )
        pages.closeAll()
    }

    /** Damaged places in the movie, once we had to look for them. */
    private var gaps = emptyList<MovieGap>()
    private var lookedForGaps = false
    private var stuckFor = 0
    private var placeBefore = 0L

    /** Perhaps only a part of the file is damaged. Then the movie goes on behind it, and nobody needs VLC. */
    private fun mend(): Boolean {
        val uri = watched
        if (lookedForGaps || streaming || uri == null || player is VlcPlayer) return false
        lookedForGaps = true
        mending = true
        val position = player.currentPosition
        lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) { findGaps(this@MainActivity, uri) }
            if (party == null || watched != uri) return@launch
            mending = false
            openingSince = 0
            if (found.isEmpty()) {
                if (!switchToVlc()) leaveParty()
                return@launch
            }
            gaps = found
            player.setMediaItem(playerItem(uri, shownSubtitles), position)
            player.prepare()
        }
        return true
    }

    /** A big movie is being read through. That takes a while. */
    private var mending = false

    /** Since when this player has been opening our own movie, and whether it ever got there. */
    private var openingSince = 0L
    private var everReady = false

    /** No player may load for ever. The second one gets a try, and then they hear that it doesn't work. */
    private fun checkOpening() {
        val uri = watched ?: return
        val now = SystemClock.elapsedRealtime()
        // Android may hold everything up while they are in another app.
        val counts = !streaming && !everReady && !mending && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (!counts || openingSince == 0L) {
            openingSince = now
            return
        }
        val here = uri.scheme == "file" || uri.authority == MediaStore.AUTHORITY
        if (now - openingSince < if (here) OPENS_WITHIN_MS else OPENS_FAR_WITHIN_MS) return
        openingSince = now
        if (switchToVlc()) return
        leaveParty()
        Sheet(this, getString(R.string.not_opening), getString(R.string.not_opening_text))
            .primary(R.string.not_opening_again) { joinParty() }
            .secondary(R.string.do_choose_other) { askForMovie() }
            .show()
    }

    /** Such as "2 min 10 s". */
    private fun lengthOf(time: Long): String {
        val seconds = maxOf(1, (time + 500) / 1_000)
        return if (seconds < 60) getString(R.string.seconds, seconds) else getString(R.string.minutes_seconds, seconds / 60, seconds % 60)
    }

    /** Where nothing can be read, both go on behind it. */
    private fun stepOverGap() {
        val before = placeBefore
        placeBefore = player.currentPosition
        val passed = gaps.firstOrNull { gap ->
            val to = gap.to ?: return@firstOrNull false
            before in gap.from - 1_500 until to && placeBefore in to - 500..to + 3_000 && placeBefore - before > 1_500
        }
        if (passed != null && player.playWhenReady) {
            // The player got across by itself, together with the sound.
            Toast.makeText(this, getString(R.string.gap_skipped, lengthOf(placeBefore - before)), Toast.LENGTH_LONG).show()
            party?.viewerActed(true, placeBefore)
            return
        }
        // Where nothing comes any more, the player would go on counting without a picture.
        val end = gaps.firstOrNull { it.to == null && it.from >= 0 }
        if (end != null && player.playWhenReady && placeBefore > end.from + 1_000) {
            player.pause()
            party?.viewerActed(false, placeBefore)
            Toast.makeText(this, R.string.gap_end, Toast.LENGTH_LONG).show()
            return
        }
        stuckFor = if (gaps.isNotEmpty() && player.playbackState == Player.STATE_BUFFERING) stuckFor + 1 else 0
        if (stuckFor < 15) return // a second and a half
        stuckFor = 0
        val gap = gaps.around(player.currentPosition) ?: return
        val to = gap.to ?: return Toast.makeText(this, R.string.gap_end, Toast.LENGTH_LONG).show().also { player.pause() }
        if (!player.isCurrentMediaItemSeekable) return // a jump would lead back to the start
        val skipped = getString(R.string.gap_skipped, lengthOf(to - player.currentPosition))
        Toast.makeText(this, skipped, Toast.LENGTH_LONG).show()
        player.seekTo(to)
        party?.viewerActed(player.playWhenReady, to)
    }

    /** Android can't play this file properly. VLC knows many more formats and forgives damage. */
    private fun switchToVlc(): Boolean {
        val uri = watched
        if (party == null || uri == null || player is VlcPlayer) return false
        val position = player.currentPosition
        val playing = player.playWhenReady
        usePlayer(VlcPlayer(this, subtitleLook(), subtitleSize()) { uri -> if (uri.scheme == PARTNER_SCHEME) partnerMovie?.address() else null })
        player.playWhenReady = playing
        player.setMediaItem(playerItem(uri, shownSubtitles), position)
        player.prepare()
        return true
    }

    private fun findSubtitlesBesideMovie() {
        val uri = movie ?: return
        val name = fileName(uri) ?: return
        if (!library.canSearch()) {
            findSubtitles(this, uri, name)?.let { subtitles = it }
            return
        }
        lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) { library.subtitlesFor(uri, name) }
            if (found == null || movie != uri || subtitles != null) return@launch
            subtitles = found
            // The viewer was quicker than the search.
            val joined = party
            if (joined != null && !streaming && shownSubtitles == null) {
                shareSubtitles(joined, found)
                showSubtitles(found)
            }
        }
    }

    /** Subtitles the viewer chose. They show at once, on both phones. */
    private fun useSubtitles(uri: Uri, name: String = fileName(uri).orEmpty(), isOnline: Boolean = false) {
        lifecycleScope.launch {
            val file = try {
                withContext(Dispatchers.IO) { copySubtitles(this@MainActivity, uri, name) }
            } catch (_: IOException) {
                return@launch toast(R.string.subtitles_no_room)
            } ?: return@launch toast(R.string.bad_subtitles)
            prefs.edit().putString("subtitles", file.uri.toString()).putString("subtitles.name", file.name)
                .putString("subtitles.online", if (isOnline) file.uri.toString() else null).apply()
            subtitles = file
            val party = party ?: return@launch Toast.makeText(
                this@MainActivity, getString(R.string.subtitles_ready, file.name), Toast.LENGTH_LONG,
            ).show()
            subtitlesOffered = true
            showSubtitles(file)
            Toast.makeText(this@MainActivity, getString(R.string.subtitles_showing, nameOf(file)), Toast.LENGTH_LONG).show()
            shareSubtitles(party, file)
        }
    }

    private val Tracks.Group.isOurs get() = getTrackFormat(0).id.orEmpty().endsWith(OUR_SUBTITLES)

    /** The file's name, or that it came from the partner. */
    private fun nameOf(file: SubtitleFile?): String {
        val fromPartner = file?.uri?.path.orEmpty().startsWith(cacheDir.path)
        return if (file == null || fromPartner) getString(R.string.subtitles_partner) else file.name.substringAfterLast('/')
    }

    private val secondFile get() = File(filesDir, "second-subtitles")

    /** The one chosen for this movie, if any. */
    /** VLC would draw a file's subtitles onto the picture, where Fill and Crop cut them off. So we show them, as always. */
    private fun linesForVlc(): SecondSubtitles? {
        val file = shownSubtitles
        if (file !== readForVlc) {
            readForVlc = file
            vlcLines = try {
                file?.uri?.path?.let { SecondSubtitles.read(File(it).readText()) }
            } catch (_: IOException) {
                null
            }
        }
        return vlcLines
    }

    private var readForVlc: SubtitleFile? = null
    private var vlcLines: SecondSubtitles? = null

    private fun readSecond(): SecondSubtitles? {
        if (prefs.getString("second.movie", null) != watched?.toString() || !secondFile.isFile) return null
        return SecondSubtitles.read(secondFile.readText())
    }

    private fun useSecond(uri: Uri) {
        val name = fileName(uri).orEmpty()
        lifecycleScope.launch {
            val words = withContext(Dispatchers.IO) { readSubtitles(this@MainActivity, uri) }
            val read = words?.let(SecondSubtitles::read) ?: return@launch toast(R.string.bad_subtitles)
            try {
                withContext(Dispatchers.IO) { secondFile.writeText(words) }
            } catch (_: IOException) {
                toast(R.string.subtitles_no_room) // they still show until the movie is closed
            }
            prefs.edit().putString("second.movie", watched?.toString()).putString("second.name", name).apply()
            second = read
            Toast.makeText(this@MainActivity, getString(R.string.second_showing, name), Toast.LENGTH_LONG).show()
        }
    }

    private fun chooseSecond() {
        if (second == null) return pickSubtitleFile(second = true)
        Sheet(this, getString(R.string.second), prefs.getString("second.name", null))
            .item(R.string.second_other) { pickSubtitleFile(second = true) }
            .item(R.string.second_off) {
                second = null
                prefs.edit().remove("second.movie").apply()
            }
            .show()
    }

    private fun pickSubtitleFile(second: Boolean = false) {
        pickSecond = second
        asking = true // or the movie would shrink into the small window
        followSmallWindow()
        pickSubtitles.launch(arrayOf("*/*"))
    }

    /** During the movie: which subtitles, or none, or a file. */
    private fun chooseSubtitles() {
        val texts = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isTrackSupported(0) }
        val names = texts.mapIndexed { index, text ->
            val format = text.getTrackFormat(0)
            val language = format.language?.takeIf { it != "und" }?.let { Locale.forLanguageTag(it).displayLanguage }
            if (text.isOurs) nameOf(shownSubtitles) else format.label ?: language ?: getString(R.string.subtitles_ours, index + 1)
        }
        val now = names.getOrNull(texts.indexOfFirst { it.isSelected }) ?: shownSubtitles?.takeIf { texts.isEmpty() }?.let(::nameOf)
        val sheet = Sheet(
            this, getString(R.string.subtitles_title),
            if (now == null) getString(R.string.subtitles_off) else getString(R.string.subtitles_showing, now),
        ).atSide()
        val order = texts.indices.sortedWith(compareBy({ if (texts[it].isOurs) 0 else rank(texts[it].getTrackFormat(0)) }, { names[it] }))
        for (index in order) {
            val text = texts[index]
            val from = getString(if (text.isOurs) R.string.subtitles_file else R.string.subtitles_inside)
            sheet.item(names[index], if (text.isSelected) getString(R.string.subtitles_shown) + ", " + from.lowercase() else from) {
                showTexts(text)
                if (!text.isOurs) keepLanguage("words", text.getTrackFormat(0).language)
                Toast.makeText(this, getString(R.string.subtitles_showing, names[index]), Toast.LENGTH_SHORT).show()
            }
        }
        if (texts.isEmpty() && shownSubtitles != null) { // VLC doesn't list any
            sheet.item(R.string.subtitles_none) {
                shownSubtitles = null
                player.setMediaItem(playerItem(watched ?: return@item, null), player.currentPosition)
                player.prepare()
            }
        }
        if (texts.isNotEmpty()) {
            sheet.item(R.string.subtitles_none) {
                subtitlesOffered = true
                keepLanguage("words", "off")
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            }
        }
        if (OnlineSubtitlesSearch.isPossible) sheet.item(getString(R.string.online_title), getString(R.string.online_text)) { searchOnline() }
        sheet.item(R.string.subtitles_from_file) { pickSubtitleFile() }
        val secondName = prefs.getString("second.name", null).takeIf { second != null }
        sheet.item(getString(R.string.second), secondName ?: getString(R.string.second_text)) { chooseSecond() }
        sheet.item(getString(R.string.words_light), getString(if (ui.subtitles.lightsUp) R.string.words_light_on else R.string.words_light_off)) {
            ui.subtitles.lightsUp = !ui.subtitles.lightsUp
            prefs.edit().putBoolean("subtitles.light", ui.subtitles.lightsUp).apply()
        }
        sheet.item(R.string.set_look) { showLooks() }
        val sounds = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isTrackSupported(0, true) }
        if (sounds.size > 1) {
            sheet.section(R.string.languages_sound)
            for (sound in sounds.sortedBy { rank(it.getTrackFormat(0)) }) {
                val format = sound.getTrackFormat(0)
                val language = format.language?.let { Locale.forLanguageTag(it).displayLanguage }?.takeIf(String::isNotBlank)
                val name = listOfNotNull(language, format.label?.takeIf { it != language }).joinToString(" · ").ifEmpty { getString(R.string.languages_sound) }
                sheet.item(name, if (sound.isSelected) getString(R.string.subtitles_shown) else null) {
                    keepLanguage("sound", format.language)
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setOverrideForType(TrackSelectionOverride(sound.mediaTrackGroup, 0)).build()
                }
            }
        }
        sheet.show()
    }

    /** The phone's own language first, then English, then the rest. */
    private fun rank(format: Format) = when (format.language?.let { Locale.forLanguageTag(it).language }) {
        Locale.getDefault().language -> 0
        "en" -> 1
        else -> 2
    }

    /** The next movie begins with the same choice, if it has that language. */
    private fun keepLanguage(kind: String, language: String?) {
        if (language != null) prefs.edit().putString("language.$kind", language).apply()
    }

    /** Left alone, the player prefers subtitles inside the movie that are in the phone's language. */
    private fun showOurSubtitles(tracks: Tracks) {
        if (!pickOurs) return
        val ours = tracks.groups.find { it.type == C.TRACK_TYPE_TEXT && it.isOurs } ?: return
        pickOurs = false
        ui.root.post {
            showTexts(ours)
            player.seekTo(player.currentPosition) // or the line that began before would be missing
        }
    }

    private fun showTexts(text: Tracks.Group) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(text.mediaTrackGroup, 0))
            .build()
    }

    /** Only when asked: OpenSubtitles.com sees which movie it is. */
    private fun searchOnline(language: String = prefs.getString("subtitles.language", null) ?: OnlineSubtitlesSearch.languages().first()) {
        val name = (if (streaming) planCard.partnerMovie?.name else (watched ?: movie)?.let(::fileName)) ?: return
        val file = (watched ?: movie).takeUnless { streaming }
        val inMovie = party != null
        val spoken = OnlineSubtitlesSearch.nameOf(language)
        val looking = Sheet(this, getString(R.string.online_title), getString(R.string.online_looking, titleOf(name), spoken))
        if (inMovie) looking.atSide()
        var gone = false
        looking.onClosed { gone = true }
        looking.show()
        lifecycleScope.launch {
            val answer = withContext(Dispatchers.IO) { OnlineSubtitlesSearch.search(this@MainActivity, file, name, language) }
            if (gone || isDestroyed || inMovie != (party != null)) return@launch
            looking.close()
            val found = (answer as? OnlineAnswer.Found)?.it
            val words = when {
                found == null -> getString(if (answer is OnlineAnswer.NoInternet) R.string.online_offline else R.string.online_trouble)
                found.isEmpty() -> getString(R.string.online_none, titleOf(name), spoken)
                else -> spoken
            }
            val sheet = Sheet(this@MainActivity, getString(R.string.online_title), words)
            if (inMovie) sheet.atSide()
            if (found != null) prefs.edit().putString("subtitles.language", language).apply() else sheet.primary(R.string.online_again) { searchOnline(language) }
            for (one in found.orEmpty()) {
                val about = listOfNotNull(
                    getString(R.string.online_fits).takeIf { one.fits }, getString(R.string.online_sounds).takeIf { one.sounds },
                    resources.getQuantityString(R.plurals.online_downloads, one.downloads, NumberFormat.getInstance().format(one.downloads)),
                )
                sheet.item(one.name, about.joinToString(" · ")) { fetchOnline(one, name) }
            }
            sheet.item(getString(R.string.online_language), null) { chooseOnlineLanguage() }
            // They ask for these words wherever people search.
            sheet.item(getString(R.string.online_from), null) { openElsewhere(Intent(Intent.ACTION_VIEW, Uri.parse(OnlineSubtitlesSearch.HOME))) }
            sheet.show()
        }
    }

    private fun chooseOnlineLanguage() {
        val sheet = Sheet(this, R.string.online_language)
        if (party != null) sheet.atSide()
        val ours = OnlineSubtitlesSearch.languages()
        for (code in ours + (OnlineSubtitlesSearch.allLanguages() - ours.toSet())) {
            sheet.item(OnlineSubtitlesSearch.nameOf(code)) { searchOnline(code) }
        }
        sheet.show()
    }

    private fun fetchOnline(which: OnlineSubtitles, movieName: String) {
        toast(R.string.online_coming)
        val before = watched ?: movie
        lifecycleScope.launch {
            when (val answer = withContext(Dispatchers.IO) { OnlineSubtitlesSearch.fetch(this@MainActivity, which) }) {
                // Another movie by now.
                is OnlineAnswer.Found -> if ((watched ?: movie) == before) {
                    useSubtitles(Uri.fromFile(answer.it), "${titleOf(movieName)}.${which.language}.srt", isOnline = true)
                }
                is OnlineAnswer.Enough -> Toast.makeText(
                    this@MainActivity,
                    if (answer.again.isEmpty()) getString(R.string.online_enough) else getString(R.string.online_enough_until, answer.again),
                    Toast.LENGTH_LONG,
                ).show()
                OnlineAnswer.NoInternet -> toast(R.string.online_offline)
                OnlineAnswer.Trouble -> toast(R.string.online_trouble)
            }
        }
    }

    private fun askForSubtitles() {
        val sheet = Sheet(this, getString(R.string.subtitles_title), subtitles?.name)
        if (OnlineSubtitlesSearch.isPossible) sheet.item(getString(R.string.online_title), getString(R.string.online_text)) { searchOnline() }
        if (!library.canSearch()) {
            sheet.item(R.string.subtitles_from_folder) { pickFolder.launch(movie?.let { folderOf(this, it) }) }
        }
        // Phones label subtitle files in many different ways, so offer every file and check the name.
        sheet.item(R.string.subtitles_from_file) { pickSubtitleFile() }
        sheet.item(R.string.subtitles_none) {
            prefs.edit().remove("subtitles").apply()
            subtitles = null
        }
        sheet.show()
    }

    private fun fileName(uri: Uri): String? = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) {
        null // the file was moved or deleted; the player will report it
    }

    /** Ask to keep reading this file after the app restarts. */
    private fun keepAccess(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Some file apps don't allow this. The file still works until the app closes.
        }
    }

    private fun savedFile(key: String): Uri? {
        val uri = Uri.parse(prefs.getString(key, null) ?: return null)
        if (uri.scheme == "file") return uri.takeIf { File(it.path.orEmpty()).isFile } // our own copy
        val found = uri.authority == MediaStore.AUTHORITY && library.canSearch()
        if (!found && contentResolver.persistedUriPermissions.none { it.uri == uri }) {
            // What KetChi kept itself needs no permission.
            if (key != "movie" || prefs.getString("movie.name", null)?.let { KeptMovie.whole(this, it) } != uri) return null
        }
        if (isStill(uri, prefs.getString("$key.name", null))) return uri
        prefs.edit().remove(key).remove("$key.name").remove("position:$uri").apply()
        return null
    }

    private fun saveFile(key: String, uri: Uri) =
        prefs.edit().putString(key, uri.toString()).putString("$key.name", fileName(uri)).apply()

    /** Once a file is deleted, Android can give its address to another one, which may be private. */
    private fun isStill(uri: Uri, name: String?) = name != null && fileName(uri) == name && !isInTrash(uri)

    /** Asked for by its address, Android also gives a movie that somebody has deleted, for 30 more days. */
    private fun isInTrash(uri: Uri): Boolean {
        if (uri.authority != MediaStore.AUTHORITY) return false
        return try {
            contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.IS_TRASHED), null, null, null)
                ?.use { it.moveToFirst() && it.getInt(0) == 1 } ?: false
        } catch (_: RuntimeException) {
            false
        }
    }

    /** Made up on first use. Accepting an invitation replaces it with the partner's. */
    private fun code(): String = meetingPlace()?.room ?: prefs.getString("code", null)?.takeIf(codePattern::matches)
        ?: newCode().also { prefs.edit().putString("code", it).apply() }

    /** The partner's phone or this one. A server is only used by those who set one up before pairing. */
    private fun relay() = meetingPlace()?.address
        ?: prefs.getString("relay", null)?.takeIf(relayPattern::matches)

    private fun clientId(): String = prefs.getString("clientId", null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString("clientId", it).apply() }

    private fun newCode(): String {
        val letters = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // no I, O, 0 or 1: easily confused
        val random = SecureRandom()
        return String(CharArray(8) { letters[random.nextInt(letters.length)] })
    }

    private fun joinParty() {
        // It has arrived completely by now, so nobody has to wait for the partner's phone.
        if (visits != null) {
            if (meetingPlace() == null) return endVisit()
            streaming = true // only for now, so it isn't kept as our choice
        }
        if (streaming && visits == null) planCard.partnerMovie?.let { KeptMovie.whole(this, it.name) }?.let(::chooseMovie)
        val address = relay() ?: return showPairing()
        val code = code()
        val uri = (if (streaming) Uri.parse("$PARTNER_SCHEME://partner/$code") else movie)
            ?: return askForMovie()
        if (!streaming && !isStill(uri, prefs.getString("movie.name", null))) {
            savedFile("movie") // forgets it
            movie = null
            movieInfo = null
            showMovieRow(null)
            showNextStep()
            return askForMovie()
        }

        if (PhoneLink.knowsTv(this)) ownTv.phoneIsWatching = true // it leaves their room before we come
        val joined = Party(address, code, clientId())
        party = joined
        pages.closeAll()
        call = Call(this, joined, ui.partnerVideo, ui.ownVideo, ::showCall, ::showHeart)
        call?.onFaces = { showFaces(true) }
        call?.onTalk = { on ->
            talking = on
            makeRoom()
        }
        call?.onReaction = {
            group?.react(it)
            showReaction(it)
        }
        companyUntil = 0
        groupLines.clear()
        call?.onCompany = { companyUntil = SystemClock.elapsedRealtime() + COMPANY_LASTS_MS }
        partnerHereAt = 0
        call?.onTyping = { showTyping(true) }
        call?.onDictating = ::toast
        call?.onAsleep = { at ->
            showNote(getString(R.string.partner_slept, placeOf(at)))
            // It can come before the pause does, so the movie may still be playing for a moment.
            ui.root.postDelayed({ if (ui.still.visibility == View.VISIBLE) asleepNote = true }, 3_000)
        }
        inStep = false
        ledAlone = false
        still.sign(SystemClock.elapsedRealtime())
        call?.onDrawing = ui.drawing::follow
        call?.onHand = ui.hands::follow
        // Spoken at their TV.
        call?.onChat = chat@{ id, words, from ->
            if (isCrowd()) {
                group?.say(id, words.take(2_000), getString(R.string.group_bunny))
                return@chat hearAll(from, id, words.take(2_000))
            }
            val line = ChatLine(id, words.take(2_000), ours = false, System.currentTimeMillis())
            chat.add(line)
            hear(line)
        }
        askedLighterAt = 0
        lighterParts = 0
        differsSince = 0
        call?.onAskLighter = ::makeLighter
        call?.onLighter = ::takeLighter
        call?.onNoLighter = { toast(R.string.slow_cannot) }
        ranOut = 0
        call?.onCount = { on -> if (on) countDown(ours = false) else ui.count.stop() }
        counted = false
        call?.onProblem = ::toast
        call?.onAway = { partnerIsAway = it }
        partnerIsAway = false
        partnerIsHere = false
        sharedChapters = null
        call?.onChapters = { if (streaming) useChapters(parseChapters(it)) }
        takenDown = null
        useChapters(emptyList())
        if (!streaming) {
            lifecycleScope.launch {
                val found = withContext(Dispatchers.IO) { readChapters(this@MainActivity, uri) }
                if (party === joined) useChapters(parseChapters(found))
            }
        }
        presence = Presence(ui.partnerVideo, { call?.listen(it) }, ui.callTile::showLively, ui.callTile::showFace)
        opened = false
        subtitlesOffered = false
        watched = uri
        second = readSecond()
        askedToShare = false
        gaps = emptyList()
        lookedForGaps = false
        mending = false
        ranOutAt = 0
        pausedToLoad = false
        shownSubtitles = subtitles.takeUnless { streaming }
        shownSubtitles?.let { shareSubtitles(joined, it) }
        pickOurs = shownSubtitles != null
        usePlayer(androidPlayer())
        routeSound()
        player.playWhenReady = false // the party decides when to start
        if (streaming) joined.askForMovie() else openMovie(uri)
        gather(uri)
        callButton.visibility = if (visits != null) View.GONE else View.VISIBLE
        showWatching(true)
        followParty()
    }

    private fun openMovie(uri: Uri) {
        // A streamed movie may be another one than last time. The partner knows the place anyway.
        val position = if (uri.scheme != PARTNER_SCHEME) prefs.getLong("position:$uri", 0) else {
            unfinished.all().find { it.uri.scheme == PARTNER_SCHEME && it.name == planCard.partnerMovie?.name }?.position ?: 0
        }
        player.setMediaItem(playerItem(uri, shownSubtitles), position)
        player.prepare()
        if (uri.scheme != PARTNER_SCHEME) lookForBars(uri) else bars = null
    }

    /** Starts as soon as the partner lets us stream. */
    private fun openPartnerMovie(party: Party) {
        val size = party.offeredSize() ?: return
        // The whole movie also comes to this phone while they watch, if there's room.
        // Not a friend's, though: that is theirs to give away.
        val kept = planCard.partnerMovie?.takeIf { visits == null }?.let { KeptMovie.open(this, it, size) }
        partnerMovie = PartnerMovie(party, size, kept) { runOnUiThread { toast(R.string.movie_kept) } }
        openMovie(watched ?: return)
    }

    /** Their phone doesn't have our movie and asked for it. They are the partner, so nobody has to say yes first. */
    private fun shareMovie(asking: Party) {
        askedToShare = true
        val file = try {
            contentResolver.openFileDescriptor(movie ?: return, "r") ?: return
        } catch (_: IOException) {
            return
        } catch (_: SecurityException) {
            return
        }
        val size = file.statSize
        if (size <= 0) return file.close()
        asking.offerMovie(file.detachFd(), size)
        toast(R.string.sharing)
        lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) { movie?.let { readChapters(this@MainActivity, it) } }
            if (party !== asking) return@launch
            sharedChapters = found
            if (found != null) call?.sendChapters(found)
        }
    }

    /**
     * A streamed movie can run out on a slow connection. Pause for both until there's enough again;
     * otherwise this phone would keep jumping ahead to catch up and miss scenes.
     */
    // ---- A smaller copy, when the internet is too slow for the original ----

    private var askedLighterAt = 0L
    private var lighterParts = 0
    private var lighterCopy: LighterCopy? = null

    /** How often the movie had to stop because the rest hadn't come yet. */
    private var ranOut = 0

    /**
     * The quality never drops by itself. Only when the movie has stopped again and again, and really comes more slowly than it
     * plays, they may choose the smaller picture. Asked once a movie.
     */
    private fun offerLighter() {
        val movie = partnerMovie ?: return
        if (ranOut < STOPS_BEFORE_ASKING || !pausedToLoad || askedLighterAt > 0 || lighterParts > 0) return
        val length = planCard.partnerMovie?.duration?.takeIf { it > 60_000 } ?: return
        val size = party?.offeredSize() ?: return
        val needs = size * 8_000 / length
        val speed = movie.speed ?: return
        if (needs < LIGHTER_FROM || speed > needs) return
        askedLighterAt = SystemClock.elapsedRealtime()
        Sheet(this, getString(R.string.slow_title), getString(R.string.slow_text))
            .primary(R.string.slow_keep) {}
            .secondary(R.string.slow_smaller) { call?.askForLighter() } // an older KetChi doesn't answer, and then nothing changes
            .show()
    }

    /** Ours is the phone with the movie. */
    private fun makeLighter() {
        val uri = movie?.takeUnless { streaming } ?: return
        val party = party ?: return
        val length = player.duration
        if (lighterCopy != null || length <= 0) return
        val copy = LighterCopy(applicationContext, uri, length) {
            runOnUiThread {
                // This phone can't make one of this movie. They get the original again.
                dropLighter()
                if (this.party !== party) return@runOnUiThread
                shareMovie(party)
                call?.sayLighter(0)
            }
        }
        lighterCopy = copy
        party.offerLighter(copy.folder.path, copy.count)
        call?.sayLighter(copy.count)
        toast(R.string.lighter_making)
    }

    private fun dropLighter() {
        lighterCopy?.close()
        lighterCopy = null
    }

    /** Theirs is. The same place goes on with the other picture. */
    private fun takeLighter(parts: Int) {
        val party = party ?: return
        val uri = watched ?: return
        val length = planCard.partnerMovie?.duration ?: player.duration
        if (!streaming || parts == lighterParts || length <= 0) return
        lifecycleScope.launch {
            // The word may be here before the offer itself.
            for (tries in 0 until 50) {
                val size = party.offeredSize() ?: 0
                if ((size == parts * LIGHTER_SLOT) == (parts > 0)) break
                delay(100)
            }
            val size = party.offeredSize() ?: return@launch
            if (this@MainActivity.party !== party) return@launch
            val (place, playing) = player.currentPosition to player.playWhenReady
            lighterParts = parts
            partnerMovie?.close()
            partnerMovie = PartnerMovie(party, size)
            usePlayer(androidPlayer())
            val exo = player as ExoPlayer
            if (parts > 0) exo.setMediaSource(partsOf(uri, length, parts, MovieFiles(this@MainActivity) { partnerMovie }), place)
            else exo.setMediaItem(playerItem(uri, shownSubtitles), place)
            exo.playWhenReady = playing
            exo.prepare()
            if (parts > 0) toast(R.string.lighter_here)
        }
    }

    private fun waitForStream(party: Party) {
        val now = SystemClock.elapsedRealtime()
        if (pausedToLoad) {
            // VLC doesn't say how much it has, only that it can go on.
            val enough = player is VlcPlayer ||
                player.bufferedPosition - player.currentPosition > RESUME_WITH_MS ||
                player.bufferedPosition >= player.duration
            if (player.playbackState == Player.STATE_READY && enough) {
                pausedToLoad = false
                party.hold(playing = true)
            }
        } else if (opened && player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) {
            if (ranOutAt == 0L) ranOutAt = now
            if (now - ranOutAt > RAN_OUT_MS) {
                ranOutAt = 0
                ranOut++
                pausedToLoad = true
                party.hold(playing = false)
            }
        } else {
            ranOutAt = 0
        }
    }

    private fun playerItem(movie: Uri, subtitles: SubtitleFile?): MediaItem =
        MediaItem.Builder()
            .setUri(movie)
            .setSubtitleConfigurations(listOfNotNull(subtitles?.forPlayer()))
            .build()

    private fun shareSubtitles(joined: Party, file: SubtitleFile) {
        // Those from OpenSubtitles.com are only for whoever asked for them. The partner can look for their own.
        if (file.uri.toString() == prefs.getString("subtitles.online", null)) return
        lifecycleScope.launch {
            val content = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openInputStream(file.uri)?.use { it.readBytes() }
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
            }
            if (content != null && party === joined) {
                joined.shareSubtitles(file.extension, content)
                group?.shareSubtitles(file.extension, content)
            }
        }
    }

    /** The partner's subtitles arrived. This phone has none of its own, so show them. */
    private fun showPartnerSubtitles(path: String) {
        showSubtitles(SubtitleFile(Uri.fromFile(File(path)), path))
        toast(R.string.partner_subtitles)
    }

    private fun showSubtitles(file: SubtitleFile) {
        shownSubtitles = file
        pickOurs = true
        player.setMediaItem(playerItem(watched ?: return, file), player.currentPosition)
        player.prepare()
    }

    /** Bring this phone's player in line with the party. */
    private fun followParty() {
        val party = party ?: return
        checkOpening()
        if (this.party !== party) return // it never opened, and we left
        party.followLoosely(isGuest())
        stepOverGap() // before the partner's place could pull us back
        val tick = joinOrLead(party, party.tick(player.currentPosition, player.playbackState == Player.STATE_BUFFERING))
        if (tick.status == Status.ROOM_FULL) {
            leaveParty()
            return toast(R.string.step_full)
        }
        // Nobody hears a movie from an app they have left, so the partner has to wait too.
        val away = !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (away && !inStep) {
            player.playWhenReady = false
        } else if (tick.playing == true && away) {
            if (isGuest()) player.playWhenReady = false else party.hold(playing = false)
        } else if (tick.playing != null && tick.playing != player.playWhenReady) {
            player.playWhenReady = tick.playing
        }
        if (tick.seek != null) player.seekTo(tick.seek)
        if (tick.speed != player.playbackParameters.speed) player.setPlaybackSpeed(tick.speed)
        if (this.party !== party) return // the player found something wrong, and we left
        followGroup()
        showEndsAt()
        if (streaming && partnerMovie == null) openPartnerMovie(party)
        if (pausedToLoad && isGuest()) {
            pausedToLoad = false // others have come meanwhile, and they don't wait
            party.hold(playing = true)
        }
        if (streaming && !isGuest()) waitForStream(party)
        if (streaming && !isGuest()) offerLighter()
        if (!streaming) {
            val asks = party.partnerAsks()
            if (!asks) askedToShare = false
            if (asks && !askedToShare) shareMovie(party)
        }
        val notOffered = streaming && partnerMovie == null && tick.status !in ALONE
        party.takeMessage()?.let { // from a KetChi before 0.1.5
            val line = ChatLine("", it, ours = false, System.currentTimeMillis())
            chat.add(line)
            hear(line)
        }
        showPinned()
        if (chapters.isNotEmpty()) {
            val index = chapterAt(player.currentPosition)
            val name = if (index < 0) "" else nameOf(index)
            if (chapterName.text.toString() != name) chapterName.text = name
        }
        val here = tick.status !in ALONE
        if (here && !partnerIsHere) {
            sharedChapters?.let { call?.sendChapters(it) }
        }
        if (!here) partnerIsAway = false
        partnerIsHere = here
        if (!here) partnerHereAt = 0 else if (partnerHereAt == 0L) partnerHereAt = SystemClock.elapsedRealtime()
        // An older KetChi shows only the newest message, so give each a moment.
        if (here && visits == null && SystemClock.elapsedRealtime() - partnerHereAt > OLD_PARTNER_MS) {
            post.takeForOldPartner()?.let(party::say)
            partnerHereAt += 2_000
        }
        call?.follow(partnerIsHere)
        showStatus(tick.status)
        if (partnerIsAway && tick.status == Status.TOGETHER) showMessage(R.string.partner_away)
        if (notOffered) showMessage(R.string.waiting_for_offer) else if (pausedToLoad) showMessage(R.string.loading_more)
        showWaiting(notOffered)
        stayAwake()
        showEnd()
        val loading = waiting || pausedToLoad || mending || player.playbackState == Player.STATE_BUFFERING
        ui.loader.show(
            when {
                loading && ++loadingFor > 1 -> LoaderView.Shape.LOADING // too short to notice otherwise
                Util.shouldShowPlayButton(ui.playerView.player) -> LoaderView.Shape.PLAY
                else -> LoaderView.Shape.PAUSE
            },
        )
        if (!loading) loadingFor = 0
        if (!streaming || opened) party.takeSubtitles(cacheDir.path)?.let(::showPartnerSubtitles)
    }

    /**
     * Whoever is alone just watches. When the partner comes, they land where the movie is by then, and nothing stops for
     * it. When the partner goes, the movie goes on too.
     */
    private fun joinOrLead(party: Party, tick: Tick): Tick {
        val both = tick.status == Status.TOGETHER
        if (visits != null) ledAlone = false // whoever visits comes to where the others are
        if (both && !inStep) {
            if (hopsBack && tick.playing == null) return tick // where the partner is comes a moment later
            inStep = true
            // Whoever hops back in brings along a partner who has only just opened the movie.
            val justBegun = tick.playing != true && (tick.seek ?: player.currentPosition) < BEGINNING_MS
            if (hopsBack && justBegun && player.currentPosition > BEGINNING_MS) ledAlone = true
            hopsBack = false
            if (ledAlone && opened) {
                ledAlone = false
                party.viewerActed(player.playWhenReady, player.currentPosition)
                return Tick(null, null, 1f, tick.status)
            }
        }
        if (both || streaming) return tick
        if (inStep) {
            inStep = false
            ledAlone = player.playWhenReady
            val online = getSystemService(ConnectivityManager::class.java).activeNetwork != null
            if (player.isPlaying && !online) toast(R.string.offline_alone)
            if (player.isPlaying && online && tick.status == Status.WAITING_FOR_PARTNER) toast(R.string.partner_gone)
        }
        return Tick(null, null, 1f, tick.status)
    }

    // ---- Are you still watching? ----

    /** A touch that answers the question does nothing else. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            swallow = still.sign(SystemClock.elapsedRealtime())
            if (swallow) hideNote()
        }
        return swallow || super.dispatchTouchEvent(event)
    }

    private fun stayAwake() {
        // In a call the partner would notice, and in the small window the viewer is doing something else.
        // Whoever watches with others can doze off without stopping them.
        val playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED && !inCall() && !small && !isGuest()
        if (asleepNote && player.playWhenReady) hideNote()
        val wasAsking = still.isAsking
        val step = still.check(SystemClock.elapsedRealtime(), playing, maxOf(0, player.duration - player.currentPosition))
        if (wasAsking && !still.isAsking) hideNote() // the partner paused, for example
        when (step) {
            StillThere.Step.NOTHING -> {}
            StillThere.Step.ASK -> showNote(getString(R.string.still_watching))
            StillThere.Step.PAUSE -> {
                ui.playerView.player?.pause() // for both
                call?.sayAsleep(player.currentPosition)
                showNote(getString(R.string.slept, placeOf(player.currentPosition)))
                asleepNote = true
            }
        }
    }

    private fun showNote(words: String) {
        ui.still.text = words
        Motion.show(ui.still, true)
    }

    private fun hideNote() {
        asleepNote = false
        Motion.show(ui.still, false)
    }

    private fun placeOf(position: Long) = DateUtils.formatElapsedTime(position / 1_000)

    // ---- The end ----

    /** During a call the partner's picture has this place. */
    private fun showEnd() {
        val over = player.playbackState == Player.STATE_ENDED && !inCall() && !small
        if (over == (ui.goodbye.visibility == View.VISIBLE)) return
        if (!over) return Motion.show(ui.goodbye, false)
        val name = watched?.let { if (streaming) planCard.partnerMovie?.name else fileName(it) }.orEmpty().let(::titleOf)
        ui.goodbyeText.text = getString(if (inStep) R.string.end_together else R.string.end_alone, name)
        ui.playerView.hideController()
        Motion.show(ui.goodbye, true)
        celebrate()
    }

    /** While waiting, the loader takes the place of the controls. */
    private fun showWaiting(wait: Boolean) {
        if (wait == waiting) return
        waiting = wait
        ui.playerView.controllerAutoShow = !wait
        if (wait) ui.playerView.hideController() else if (!player.playWhenReady) ui.playerView.showController()
    }

    /** At the very start, when both are there. Another tap on play stops it again. */
    private fun countFirst(): Boolean {
        if (ui.count.isCounting) {
            call?.count(false)
            ui.count.stop()
            return true
        }
        if (counted || !inStep || isGuest() || call == null || player.currentPosition > 1_500) return false
        call?.count(true)
        countDown(ours = true)
        return true
    }

    private fun countDown(ours: Boolean) {
        ui.playerView.hideController()
        ui.count.start {
            counted = true
            if (ours) ui.playerView.player?.play() // the partner's phone follows
        }
    }

    /** Tell the party what this viewer just did. */
    private fun shareState() {
        pausedToLoad = false
        if (!inStep) ledAlone = true
        party?.viewerActed(player.playWhenReady, player.currentPosition)
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED && party != null && opened) {
                if (partnerIsHere && visits == null) rememberMovie()
                showFaces(true)
            }
            if (playbackState == Player.STATE_READY) everReady = true
            if (playbackState != Player.STATE_READY || opened) return
            if (player.duration == C.TIME_UNSET) {
                // Without a length two phones can't keep in step. VLC may find it.
                ui.root.post {
                    if (party != null && !opened && player.duration == C.TIME_UNSET && !switchToVlc()) {
                        leaveParty()
                        toast(R.string.cannot_open)
                    }
                }
                return
            }
            party?.opened(player.duration, player.currentPosition)
            opened = true
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) showFaces(false) // one of them went on with the movie
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Headphones were unplugged: pause for both.
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) shareState()
        }

        override fun onTracksChanged(tracks: Tracks) {
            // The rest would play, but without its picture or its sound.
            // Android leaves out tracks it has never heard of, so no picture at all counts as well.
            val missing = !tracks.isEmpty && listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)
                .any { !tracks.isTypeSupported(it, true) }
            if (missing) {
                ui.root.post { switchToVlc() }
            } else {
                showOurSubtitles(tracks)
                showBuiltInSubtitles(tracks)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (party == null || mend() || switchToVlc()) return
            leaveParty()
            toast(R.string.cannot_open)
        }
    }

    /**
     * Subtitles inside the movie should show by themselves. Android's player skips the ones that
     * don't name their language, as in many downloads. Only once, so they can be turned off.
     */
    private fun showBuiltInSubtitles(tracks: Tracks) {
        if (subtitlesOffered || tracks.isEmpty) return
        subtitlesOffered = true
        val texts = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.isTrackSupported(0) }
        if (shownSubtitles != null || texts.any { it.isSelected }) return
        val ours = setOf(runCatching { Locale.getDefault().isO3Language }.getOrDefault("eng"), "eng")
        val best = texts.firstOrNull { text ->
            val language = text.getTrackFormat(0).language?.takeIf { it.matches(Regex("[a-zA-Z]{2,3}([-_].*)?")) }
            language == null || language == "und" ||
                runCatching { Locale.forLanguageTag(language).isO3Language in ours }.getOrDefault(false)
        } ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(best.mediaTrackGroup, 0))
            .build()
    }

    private var differsSince = 0L

    private fun showStatus(status: Status) {
        val message = when (status) {
            Status.CONNECTING -> R.string.connecting
            Status.WAITING_FOR_PARTNER -> R.string.waiting_partner
            Status.PARTNER_OPENING -> R.string.partner_choosing
            Status.DIFFERENT_LENGTHS -> R.string.different_files
            Status.TOGETHER, Status.ROOM_FULL -> null
        }
        // Whoever watches alone doesn't need to read all the time that they do.
        // That their movies differ is worth a word too, but once per movie. It's only known while both pause, so the time goes on then.
        // A movie that comes from the partner is the same one.
        val now = SystemClock.elapsedRealtime()
        val differs = status == Status.DIFFERENT_LENGTHS
        if (differs && differsSince == 0L) differsSince = now
        val said = differs && (streaming || now - differsSince > WARNS_MS)
        val quiet = status in ALONE && player.playWhenReady || said || ui.goodbye.visibility == View.VISIBLE
        ui.status.visibility = if (message == null || quiet) View.GONE else View.VISIBLE
        if (message != null) ui.status.setText(message)
        ui.status.setBackgroundResource(if (differs) R.drawable.warning else R.drawable.player_pill)
        ui.status.setTextColor(getColor(if (differs) R.color.on_pastel else R.color.white))
    }

    private fun showMessage(message: Int) {
        ui.status.visibility = View.VISIBLE
        ui.status.setText(message)
    }

    private fun savePosition() {
        if (party == null || !opened) return // the place from last time stays
        // A finished movie starts from the beginning next time.
        val position = if (player.playbackState == Player.STATE_ENDED) 0 else player.currentPosition
        prefs.edit().putLong("position:$watched", position).apply()
        val uri = watched?.takeIf { visits == null } ?: return
        val name = (if (streaming) planCard.partnerMovie?.name else fileName(uri)) ?: return
        if (opened && player.duration > 0) {
            val place = if (player.playbackState == Player.STATE_ENDED) player.duration else player.currentPosition
            unfinished.left(UnfinishedMovie(uri, name, place, player.duration))
        }
    }

    private fun leaveParty() {
        val leaving = party ?: return
        // A file that can't be played also ends, at once. Nobody has seen that movie.
        val finished = watched.takeIf { !streaming && opened && player.playbackState == Player.STATE_ENDED }
        savePosition()
        showFaces(false)
        call?.end()
        call = null
        presence?.close()
        presence = null
        party = null
        leaving.leave()
        if (group != null) {
            Group.tell(this, clientId(), friendsPages.guests(), movie = null, watching = false)
            friendsPages.closeDoor()
        }
        group?.leave()
        group = null
        companyUntil = 0
        groupLines.clear()
        if (visits != null) streaming = prefs.getBoolean("streaming", false)
        inStep = false
        hopsBack = false
        preview?.close()
        preview = null
        hideNote()
        ui.preview.visibility = View.GONE
        makeRoom(false)
        ui.goodbye.visibility = View.GONE
        dropLighter()
        lighterParts = 0
        partnerMovie?.close() // first, or VLC would wait for the rest of it
        partnerMovie = null
        player.stop()
        ui.said.clear()
        ui.root.removeCallbacks(stopTyping)
        ui.count.stop()
        ui.drawing.clear()
        ui.hands.clear()
        ui.secret.hide()
        secretsDue.clear()
        draw(false)
        ui.subtitles.second = ""
        ui.pinned.visibility = View.GONE
        ui.reactions.clear()
        gestures.reset()
        waiting = false
        ui.loader.reset()
        showWatching(false)
        followDarkModeSoon()
        showNextStep()
        clearLeftovers()
        if (finished != null && !isFinishing) offerToDelete(finished)
    }

    private fun showWatching(watching: Boolean) {
        ui.chatPanel.close()
        val (coming, going) = if (watching) ui.watch to ui.lobby else ui.lobby to ui.watch
        restClouds()
        if (coming.visibility != View.VISIBLE) {
            going.visibility = View.GONE
            coming.visibility = View.VISIBLE
            coming.alpha = 0f
            coming.animate().alpha(1f).setDuration(450).interpolator = Motion.GLIDE
        }
        goBack.isEnabled = watching || !pages.isEmpty || ui.chatPanel.isOpen
        requestedOrientation = if (watching) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        // One swipe is enough to go home or back. The other way, Android would swallow the first one.
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        if (watching) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            bars.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            bars.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    /** A pop-up may leave the phone's own bars over the movie. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || party == null) return
        WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
    }

    /** When the viewer goes to another app, the movie goes on in a small window. */
    private fun followSmallWindow() {
        val movie = ui.playerView.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
        val place = Rect()
        movie.getGlobalVisibleRect(place)
        val shape = player.videoSize
        val width = (shape.width * shape.pixelWidthHeightRatio).toInt()
        val ended = player.playbackState == Player.STATE_ENDED
        smallWindow.update(party != null && !ended && !asking && !ui.callTile.full, player.playWhenReady, width, shape.height, if (small) Rect() else place)
    }

    private fun pressInSmallWindow(button: SmallWindow.Button) {
        val shared = ui.playerView.player ?: return // so the partner's phone does the same
        when (button) {
            SmallWindow.Button.BACK -> shared.seekBack()
            SmallWindow.Button.PLAY -> shared.play()
            SmallWindow.Button.PAUSE -> shared.pause()
            SmallWindow.Button.FORWARD -> shared.seekForward()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!asking) smallWindow.openOnAndroid11()
    }

    /** The small window shows only the movie and its subtitles. */
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        small = isInPictureInPictureMode
        ui.playerView.hideController()
        ui.playerView.useController = !small
        ui.chatPanel.close()
        for (view in listOf(ui.hands, ui.drawing, ui.drawingDone, ui.pinned, ui.said, ui.reactions, ui.heart, ui.level, ui.faces)) {
            view.clipBounds = if (small) Rect() else null
        }
        showCall()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        followDarkModeSoon()
        if (ui.chatPanel.isOpen) ui.root.post { ui.chatPanel.fit() }
    }

    /** Starting again while the screen is still turning back can leave the clock dark on dark. */
    private fun followDarkModeSoon() {
        ui.root.removeCallbacks(followDarkMode)
        ui.root.postDelayed(followDarkMode, 600)
    }

    /** Changing colours means starting this screen again, so wait until the movie is over. */
    private val followDarkMode = Runnable {
        if (party == null && !isDestroyed && isDark(resources.configuration) != darkMode) recreate()
    }

    private fun isDark(configuration: Configuration) =
        configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    override fun onStart() {
        super.onStart()
        TvService.stop(this)
        if (PhoneLink.knowsTv(this)) ownTv.start()
        ownTv.onChange = tvPages::follow
        ownTv.onReaction = { if (party == null) ui.joy.fanOut(it) }
        ownTv.onChat = { words, sent ->
            val id = if (sent) UUID.randomUUID().toString().take(8) else post.send(Letter.SAY, words)
            val line = ChatLine(id, words, ours = true, System.currentTimeMillis())
            chat.add(line)
            if (ui.chatPanel.isOpen) ui.chatPanel.add(line)
        }
        ui.root.post(::restClouds)
        PairingService.stop(this)
        WaitingCheck.onScreen = true
        WaitingCheck.clear(this)
        if (updatesAfterwards) {
            updatesAfterwards = false
            if (Updates.mayInstall(this)) fetchUpdate()
        }
        link.wake()
        if (PhoneLink.knowsDirect(this)) PhoneLink.ofDirect(this).wake()
        PhoneLink.wakeFriends()
        post.reader = reader
        post.start()
        ui.root.post { if (party != null) keepCallGoing(inCall()) }
        call?.pauseCamera(false)
        call?.sendAway(false)
    }

    override fun onStop() {
        super.onStop()
        // With the screen off it still stands between the TV and the partner.
        if (!ownTv.hasMovie || !TvService.start(this)) ownTv.stop()
        clouds?.pause()
        sendRecording()
        // Another one of these screens may have taken over already.
        if (post.reader === reader) {
            WaitingCheck.onScreen = false
            VoicePlayer.stop()
            post.reader = null
            post.stop()
        }
        val friend = PairingService.friend
        if (link.state() is LinkState.Inviting || friend != null && PhoneLink.ofFriend(this, friend).state() is LinkState.Inviting) PairingService.start(this)
        call?.pauseCamera(true)
        call?.sendAway(true)
        savePosition()
        pausedToLoad = false // or it would go on without anyone watching
        // Leaving the app pauses the movie for both.
        if (party != null && player.playWhenReady) {
            player.pause()
            if (!isGuest()) shareState() // the others go on without us
        }
    }

    override fun onDestroy() {
        leaveParty()
        loudness.cancel()
        smallWindow.close()
        player.release()
        super.onDestroy()
    }

    private fun toast(message: Int) = Toast.makeText(this, Hearts.plain(getString(message)), Toast.LENGTH_LONG).show()

    private companion object {
        /** The movie is looked at ten times a second. More than this was a jump. */
        private const val PASSES_MS = 1_500L
        private const val WARNS_MS = 8_000L
        private const val OPENS_WITHIN_MS = 15_000L
        private const val OPENS_FAR_WITHIN_MS = 45_000L // such as Google Drive
        private const val TELL_FRIENDS_MS = 5_000L
        private const val COMPANY_LASTS_MS = 15_000L

        /** Smaller movies than this, in bits a second, are as small as a copy would be. */
        private const val LIGHTER_FROM = 1_100_000L
        private const val STOPS_BEFORE_ASKING = 3
        private const val LIGHTER_SLOT = 64L * 1024 * 1024
        private val PICTURE_SIZES = listOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT to R.string.picture_fit,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM to R.string.picture_fill,
            AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT to R.string.picture_crop,
            AspectRatioFrameLayout.RESIZE_MODE_FILL to R.string.picture_stretch,
        )
        private const val GOBLIN = "io.github.artsbyankit.bandwidthgoblin"
        private const val NEARLY_FULL = 2_000_000_000L
        private const val OLD_PARTNER_MS = 20_000L
        private const val BEGINNING_MS = 10_000L
        private const val TYPING_MS = 5_000L
        private const val MOVIE_MS = 20 * 60_000L
        val codePattern = Regex("[A-Z0-9]{8}")
        const val MOST_CHAT = 200
        const val STREAM_AHEAD_MS = 15 * 60 * 1000
        const val RAN_OUT_MS = 700
        const val SAID_MS = 5_000L
        const val MOST_MOVIES = 50
        const val RESUME_WITH_MS = 10_000
        val ALONE = setOf(Status.CONNECTING, Status.WAITING_FOR_PARTNER)
        val WAITING = setOf(Status.CONNECTING, Status.WAITING_FOR_PARTNER, Status.PARTNER_OPENING)
    }
}
