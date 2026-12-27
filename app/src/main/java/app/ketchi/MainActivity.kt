package app.ketchi

import android.Manifest
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Animatable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.View
import android.view.accessibility.CaptioningManager
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Util
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import android.widget.ImageButton
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.ketchi.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.UUID
import java.util.Locale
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
    private val chat by lazy { Chat(this) }
    private val link by lazy { PhoneLink.of(this) }
    private var linkState: LinkState = LinkState.Alone
    private var pairingPage: Page? = null
    private var pairingShown: LinkState? = null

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
    private var askedToShareAt = 0L
    private var shareSheet: Sheet? = null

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
    private val chapterName by lazy { ui.playerView.findViewById<TextView>(R.id.chapterName) }
    private var chapters = emptyList<Chapter>()

    /** The message this viewer just took down, until the partner's phone knows it too. */
    private var takenDown: String? = null
    private var takenDownAt = 0L
    private var presence: Presence? = null
    private val hangUp by lazy { ui.playerView.findViewById<ImageButton>(R.id.hangUp) }
    private val turnCamera by lazy { ui.playerView.findViewById<ImageButton>(R.id.turnCamera) }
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
    private var partnerIsHere = false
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
        if (canUseMicrophone()) return@registerForActivityResult afterPermission()
        toast(R.string.call_needs_microphone)
        if (call?.state == CallState.RINGING) call?.end() // or the partner would wait for nothing
    }

    private val pickSubtitles = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val file = uri?.let { SubtitleFile(it, fileName(it).orEmpty()) }
        if (file != null && file.isSupported) {
            keepAccess(file.uri)
            saveFile("subtitles", file.uri)
            subtitles = file
        } else if (file != null) {
            toast(R.string.bad_subtitles)
        }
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
        override fun handleOnBackPressed() = if (party != null) closeMovie() else pages.back()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        darkMode = isDark(resources.configuration)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = !darkMode
        onBackPressedDispatcher.addCallback(this, goBack)

        usePlayer(androidPlayer())
        gestures = PlayerGestures(this, ui.level, ui.callTile)
        ui.playerView.setOnTouchListener(gestures)
        ui.playerView.setShowNextButton(false)
        ui.playerView.setShowPreviousButton(false)

        showMovieRow(null)
        savedFile("movie")?.let(::showMovie)
        setStreaming(prefs.getBoolean("streaming", false))
        val chosen = savedFile("subtitles")?.let { SubtitleFile(it, fileName(it).orEmpty()) }
        if (chosen != null && chosen.isSupported) subtitles = chosen else findSubtitlesBesideMovie()

        ui.chooseMovie.setOnClickListener { askForMovie() }
        ui.settings.setOnClickListener { showSettings() }
        ui.playerView.findViewById<View>(R.id.leave).setOnClickListener { closeMovie() }
        showPictureSize()
        keepSubtitlesInSight()
        dressSubtitles()
        ui.playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                // Make room for the timeline.
                val up = if (visibility == View.VISIBLE) -64 * resources.displayMetrics.density else 0f
                ui.subtitles.animate().translationY(up).setDuration(200)
            },
        )
        ui.playerView.findViewById<View>(androidx.media3.ui.R.id.exo_subtitle).setOnLongClickListener {
            showLooks()
            true
        }
        ui.playerView.findViewById<View>(R.id.pictureSize).setOnClickListener { nextPictureSize() }
        ui.playerView.findViewById<View>(R.id.say).setOnClickListener { askWhatToSay() }
        (ui.logo.drawable as Animatable).start()
        ui.logo.opensRepo()

        ui.home.padForSystemBars()
        ui.top.padForSystemBars()
        pages = Pages(this, ui.pages) { goBack.isEnabled = party != null || !pages.isEmpty }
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
                    // During the movie too, so a partner on the first screen sees that we're there.
                    if (!readingMovie) {
                        planCard.refresh(relay(), code(), clientId(), movieInfo.takeUnless { streaming }, watching = party != null)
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
                delay(100)
            }
        }
    }

    private fun showMovie(uri: Uri) {
        movie = uri
        val name = fileName(uri)
        movieInfo = null
        readingMovie = false
        if (name == null) return
        showMovieRow(name)
        readingMovie = true
        lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) { readMovieInfo(this@MainActivity, uri, name) }
            if (movie != uri) return@launch
            movieInfo = info
            readingMovie = false
        }
    }

    /** Says where the two of them are, and offers the one thing to do next. */
    private fun showNextStep() {
        val chosen = streaming || movieInfo != null || readingMovie
        val together = planCard.together
        val theirs = planCard.describePartnerMovie()
        val step = when {
            chosen && waitsForPartner() ->
                Step(R.string.step_away, getString(R.string.step_partner_offline))
            together == Together.OFFLINE && !waitsForPartner() -> Step(R.string.step_offline, getString(R.string.step_offline_text))
            together == Together.FULL -> Step(R.string.step_full, getString(R.string.step_full_text), R.string.do_new)
            !chosen && theirs.isNotEmpty() ->
                Step(R.string.step_movie, getString(R.string.step_movie_theirs, theirs), R.string.do_choose)
            !chosen -> Step(R.string.step_movie, getString(R.string.step_movie_text), R.string.do_choose)
            linkState is LinkState.Paired && (together == Together.ALONE || together == null) ->
                Step(R.string.step_away, getString(R.string.step_partner_offline), R.string.do_start)
            together == Together.ALONE || together == null ->
                Step(R.string.step_invite, getString(R.string.step_invite_text), R.string.do_invite, R.string.do_start)
            streaming -> Step(R.string.step_ready, getString(R.string.step_stream_text), R.string.do_start)
            together == Together.WITHOUT_MOVIE ->
                Step(R.string.step_waiting, getString(R.string.step_waiting_text), R.string.do_start)
            together == Together.DIFFERENT -> Step(
                R.string.step_different, getString(R.string.step_different_text, theirs),
                R.string.do_choose_other, R.string.do_start_anyway,
            )
            else -> {
                val soon = planCard.startsSoon()
                val text = if (soon == null) getString(R.string.step_ready_text) else getString(R.string.step_ready_soon, soon)
                Step(R.string.step_ready, text, R.string.do_start)
            }
        }
        if (ui.heading.text.toString() != getString(step.heading)) ui.heading.setText(step.heading)
        if (ui.explanation.text.toString() != step.text) ui.explanation.text = step.text
        showAction(ui.primary, step.primary)
        showAction(ui.secondary, step.secondary)
    }

    private class Step(val heading: Int, val text: String, val primary: Int? = null, val secondary: Int? = null)

    private fun showAction(button: Button, action: Int?) {
        button.visibility = if (action == null) View.GONE else View.VISIBLE
        if (action == null) return
        button.setText(action)
        button.setOnClickListener {
            when (action) {
                R.string.do_choose, R.string.do_choose_other -> askForMovie()
                R.string.do_invite -> showPairing()
                R.string.do_new -> startOver()
                else -> joinParty()
            }
        }
    }

    private fun showMovieRow(name: String?) =
        ui.chooseMovie.showRow(getString(R.string.row_movie), name ?: getString(R.string.row_movie_none))

    private fun showSettings(replace: Boolean = false) {
        val page = Page(pages, getString(R.string.settings))
        if (movie != null && !streaming) {
            val found = subtitles?.name ?: getString(R.string.set_subtitles_auto)
            page.item(getString(R.string.set_subtitles), found, stay = true) { askForSubtitles() }
        }
        val sound = if (speakerInCalls()) R.string.set_sound_speaker else R.string.set_sound_headphones
        page.item(getString(R.string.set_sound), getString(sound), stay = true) {
            prefs.edit().putBoolean("speakerInCalls", !speakerInCalls()).apply()
            showSettings(replace = true)
        }
        val look = getString(subtitleLook().title)
        page.item(getString(R.string.set_look), "$look, ${getString(subtitleSize().title).lowercase()}", stay = true) {
            showLooks()
        }
        page.item(getString(R.string.moments), getString(R.string.moments_detail), stay = true) { showMoments() }
        page.item(getString(R.string.chat), getString(R.string.chat_detail), stay = true) { showChat() }
        val access = if (library.canSearch()) R.string.set_access_on else R.string.set_access_off
        page.item(getString(R.string.set_access), getString(access), stay = true) {
            askForAccess()
        }
        page.item(getString(R.string.set_partner), getString(R.string.set_partner_text), stay = true) { showPairing() }
        val server = prefs.getString("relay", null)
        if (server != null && linkState !is LinkState.Paired) {
            page.item(getString(R.string.set_server), server, stay = true) { askForServer { showSettings(replace = true) } }
        }
        page.item(R.string.set_about, stay = true) { showAbout() }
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

    private fun showAbout() {
        Page(pages, getString(R.string.app_name), getString(R.string.about_text))
            .item(getString(R.string.about_version), BuildConfig.VERSION_NAME, stay = true) {}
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
        if (pairingPage?.isInFront != true) {
            pairingPage = null
            if (linkState.isPairing) link.cancel() // they went back
        } else if (linkState is LinkState.Paired && before.isPairing) {
            pairingPage = null
            pages.closeAll()
            toast(R.string.pair_done)
        } else if (linkState != pairingShown) {
            showPairing(replace = true)
        }
    }

    /** The two phones meet with a code. Each step has its own page, which replaces the last one. */
    private fun showPairing(replace: Boolean = false) {
        linkState = link.state()
        val state = linkState
        pairingShown = state
        val page = when (state) {
            LinkState.Alone -> Page(pages, getString(R.string.pair_title), getString(R.string.pair_text))
                .item(getString(R.string.pair_show), getString(R.string.pair_show_text), stay = true) { link.invite() }
                .item(getString(R.string.pair_type), getString(R.string.pair_type_text), stay = true) { askForPairingCode() }
            is LinkState.Inviting -> Page(pages, getString(R.string.pair_code_title), getString(R.string.pair_code_text))
                .large("${state.code.take(4)} ${state.code.drop(4)}")
                .primary(R.string.pair_send, stay = true) { sendCode(state.code) }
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
            ).item(getString(R.string.pair_other), getString(R.string.pair_other_text), stay = true) {
                Sheet(this, R.string.pair_other, R.string.pair_other_sure)
                    .primary(R.string.pair_other) { link.forgetPartner() }
                    .secondary(R.string.share_no)
                    .show()
            }
        }
        pairingPage = page
        page.show(replace)
    }

    private fun askForPairingCode() {
        val type = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        Sheet(this, R.string.pair_type, R.string.pair_type_where)
            .field("", R.string.code_hint, type, R.string.code_yes) { typed ->
                val code = typed.filterNot(Char::isWhitespace).uppercase()
                val good = code.matches(codePattern)
                if (good) link.join(code) else toast(R.string.bad_code)
                good
            }.show()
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
            .field("", R.string.code_hint, type, R.string.code_yes) { typed ->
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
        if (wanted.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) action() else askForCallAccess.launch(wanted)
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

    private fun prepareCallButtons() {
        callButton.setOnClickListener { offerCall() }
        hangUp.setOnClickListener { call?.end() }
        turnCamera.setOnClickListener { call?.turnCamera() }
        cameraSwitch.setOnClickListener { call?.switchCamera() }
        microphoneSwitch.setOnClickListener { call?.switchMicrophone() }
        ui.facesHangUp.setOnClickListener { call?.end() }
        ui.facesTurn.setOnClickListener { faceControl { call?.turnCamera() } }
        ui.facesCamera.setOnClickListener { faceControl { call?.switchCamera() } }
        ui.facesMicrophone.setOnClickListener { faceControl { call?.switchMicrophone() } }
        ui.facesSay.setOnClickListener { faceControl { askWhatToSay() } }
        ui.facesLeave.setOnClickListener { leaveParty() }
        ui.facesMovie.setOnClickListener { returnToMovie() }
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
        ui.callTile.visibility = if (state == CallState.NONE || state == CallState.RINGING) View.GONE else View.VISIBLE
        ui.callTile.settle(false)
        val calling = state != CallState.NONE && state != CallState.RINGING
        keepCallGoing(calling)
        callButton.visibility = if (calling) View.GONE else View.VISIBLE
        for (button in listOf(hangUp, cameraSwitch, microphoneSwitch)) {
            button.visibility = if (calling) View.VISIBLE else View.GONE
        }
        turnCamera.visibility = if (calling && call.canTurnCamera) View.VISIBLE else View.GONE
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

    /** With [pin], the message stays on both screens instead of fading after a few seconds. */
    private fun askWhatToSay(pin: Boolean = false) {
        val title = if (pin) R.string.pin_title else R.string.say_title
        val sheet = Sheet(this, title)
        if (!pin) sheet.reactions(::react)
        if (!pin) sheet.item(getString(R.string.pin), getString(R.string.pin_text)) { askWhatToSay(pin = true) }
        if (!pin) sheet.item(getString(R.string.chat), getString(R.string.chat_detail)) { showChat() }
        val send = if (pin) ::pin else ::say
        resources.getStringArray(R.array.say).forEach { words -> sheet.item(words) { send(words) } }
        sheet.item(R.string.say_own) {
            Sheet(this, title)
                .field("", R.string.say_hint, InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, R.string.say_yes) {
                    send(it)
                    it.isNotEmpty()
                }.show()
        }
        sheet.show()
    }

    /** Everything they wrote, newest first. During the movie it's a sheet, so the movie stays in sight. */
    private fun showChat() {
        lifecycleScope.launch {
            val lines = withContext(Dispatchers.IO) { chat.latest(MOST_CHAT) }
            val text = if (lines.isEmpty()) R.string.chat_none else R.string.chat_text
            if (party != null) {
                val sheet = Sheet(this@MainActivity, R.string.chat, text)
                addChat(sheet, lines)
                sheet.show()
            } else {
                val page = Page(pages, getString(R.string.chat), getString(text))
                addChat(page, lines)
                if (lines.isNotEmpty()) {
                    page.holdPrimary(R.string.delete_yes) {
                        chat.deleteAll()
                        toast(R.string.chat_deleted)
                    }
                }
                page.show()
            }
        }
    }

    private fun addChat(list: Contents<*>, lines: List<ChatLine>) {
        val style = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
        for (line in lines) {
            val who = getString(if (line.ours) R.string.chat_you else R.string.chat_partner)
            list.item(line.words, "$who, ${DateUtils.formatDateTime(this, line.at, style)}", stay = true) {}
        }
    }

    private fun react(reaction: Reaction) {
        call?.react(reaction)
        showReaction(reaction)
    }

    /** Around the partner's picture. Without a call it's in a corner, away from the subtitles. */
    private fun showReaction(reaction: Reaction) {
        val tile = ui.callTile
        val dp = resources.displayMetrics.density
        val (width, height) = ui.watch.width.toFloat() to ui.watch.height.toFloat()
        val area = when {
            tile.full -> RectF(width / 2 - 120 * dp, height * 0.3f, width / 2 + 120 * dp, height * 0.75f)
            tile.visibility == View.VISIBLE -> RectF(tile.x, tile.y, tile.x + tile.width, tile.y + tile.height)
            else -> RectF(width - 220 * dp, height * 0.3f, width - 40 * dp, height * 0.75f)
        }
        ui.reactions.play(reaction, area)
    }

    private fun pin(words: String) {
        if (words.isEmpty()) return
        takenDown = null
        party?.pin(words)
        chat.add(words, ours = true)
    }

    private fun showPinned() {
        val pinned = party?.pinned()
        val theirs = pinned?.takeIf { (_, ours) -> !ours }?.first
        if (theirs != null && theirs != pinnedInChat) chat.add(theirs, ours = false)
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
        party?.say(words)
        chat.add(words, ours = true)
        showSaid(getString(R.string.said_sent, words))
    }

    /** Shows a message over the movie for a few seconds. */
    private fun showSaid(words: String) {
        ui.said.animate().cancel()
        ui.said.text = words
        ui.said.visibility = View.VISIBLE
        ui.said.alpha = 0f
        ui.said.animate().alpha(1f).setDuration(200).withEndAction(null)
        // Not as part of the animation, which phones can have turned off.
        ui.said.removeCallbacks(hideSaid)
        ui.said.postDelayed(hideSaid, SAID_MS)
    }

    private val hideSaid = Runnable {
        ui.said.animate().alpha(0f).setDuration(400).withEndAction { ui.said.visibility = View.GONE }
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
    private fun showMovies(short: Boolean = false) {
        lifecycleScope.launch {
            val videos = if (library.canSearch()) withContext(Dispatchers.IO) { library.movies() } else emptyList()
            val (movies, clips) = videos.partition { (it.duration >= MOVIE_MS) != short }
            if (party != null || isDestroyed) return@launch
            val none = movies.isEmpty() && library.canSearch()
            val page = Page(pages, getString(
                when {
                    short -> R.string.movies_short
                    none -> R.string.movies_none
                    else -> R.string.movies_title
                },
            ))
            val shown = movies.take(MOST_MOVIES).map { found ->
                val size = Formatter.formatShortFileSize(this@MainActivity, found.size)
                val length = DateUtils.formatElapsedTime(found.duration / 1000)
                found to page.pictureItem(found.name, "$length, $size") {
                    if (short) pages.closeAll()
                    chooseMovie(found.uri)
                }
            }
            if (short) return@launch showPictures(page, shown)
            if (clips.isNotEmpty()) {
                page.item(getString(R.string.movies_short), getString(R.string.movies_short_text), stay = true) { showMovies(short = true) }
            }
            packageManager.getLaunchIntentForPackage(GOBLIN)?.let { goblin ->
                page.item(getString(R.string.movie_download), getString(R.string.movie_download_text), stay = true) {
                    openElsewhere(goblin)
                }
            }
            page.item(getString(R.string.movie_from_partner), getString(R.string.movie_from_partner_text)) {
                setStreaming(true)
                showNextStep()
            }
            page.item(getString(R.string.movie_from_phone), getString(R.string.movie_from_phone_text)) {
                pickMovie.launch(arrayOf("video/*", "application/octet-stream"))
            }
            showPictures(page, shown)
        }
    }

    private suspend fun showPictures(page: Page, shown: List<Pair<FoundMovie, (Bitmap?) -> Unit>>) {
        page.show()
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
        val theirs = planCard.partnerMovie ?: return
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
        val (mode, name) = PICTURE_SIZES[prefs.getInt("pictureSize", 0)]
        ui.playerView.resizeMode = mode
        ui.playerView.findViewById<View>(R.id.pictureSize).stateDescription = getString(name)
    }

    /** Fill cuts off the picture's edges, and the subtitles are drawn on the picture. */
    private fun keepSubtitlesInSight() {
        val picture = ui.playerView.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
        picture.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val across = maxOf(0, (right - left - ui.playerView.width) / 2)
            val down = maxOf(0, (bottom - top - ui.playerView.height) / 2)
            picture.post { ui.playerView.subtitleView?.setPadding(across, down, across, down) }
        }
    }

    private fun nextPictureSize() {
        val next = (prefs.getInt("pictureSize", 0) + 1) % PICTURE_SIZES.size
        prefs.edit().putInt("pictureSize", next).apply()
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
        .setMediaSourceFactory(DefaultMediaSourceFactory(MovieFiles(this) { partnerMovie }))
        .setLoadControl(loadControl())
        .setHandleAudioBecomingNoisy(true)
        .build()
        .apply {
            // Subtitles inside the file show by themselves too, in the phone's language or English.
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setPreferredTextLanguages(Locale.getDefault().language, "en")
                .setSelectUndeterminedTextLanguage(true)
                .build()
        }

    /** Fetch a streamed movie as fast as the connection allows, up to about a third of our memory. */
    private fun loadControl(): LoadControl {
        if (!streaming) return DefaultLoadControl()
        val memory = getSystemService(ActivityManager::class.java).largeMemoryClass * 1024 * 1024
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(STREAM_AHEAD_MS, STREAM_AHEAD_MS, 2_500, 5_000)
            .setTargetBufferBytes(memory / 3)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
    }

    private fun usePlayer(new: Player) {
        if (::player.isInitialized) {
            player.removeListener(playerListener)
            ui.playerView.player = null
            player.release()
        }
        player = new
        player.addListener(playerListener)
        ui.playerView.player = SharedPlayer(player, ::shareState)
        ui.subtitles.show(emptyList())
        // After the player view's own listener, so ours has the last word.
        player.addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                ui.playerView.subtitleView?.setCues(ui.subtitles.show(cueGroup.cues))
            }
        })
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

    private fun askForSubtitles() {
        val sheet = Sheet(this, getString(R.string.subtitles_title), subtitles?.name)
        if (!library.canSearch()) {
            sheet.item(R.string.subtitles_from_folder) { pickFolder.launch(movie?.let { folderOf(this, it) }) }
        }
        // Phones label subtitle files in many different ways, so offer every file and check the name.
        sheet.item(R.string.subtitles_from_file) { pickSubtitles.launch(arrayOf("*/*")) }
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
        val found = uri.authority == MediaStore.AUTHORITY && library.canSearch()
        if (!found && contentResolver.persistedUriPermissions.none { it.uri == uri }) return null
        if (isStill(uri, prefs.getString("$key.name", null))) return uri
        prefs.edit().remove(key).remove("$key.name").remove("position:$uri").apply()
        return null
    }

    private fun saveFile(key: String, uri: Uri) =
        prefs.edit().putString(key, uri.toString()).putString("$key.name", fileName(uri)).apply()

    /** Once a file is deleted, Android can give its address to another one, which may be private. */
    private fun isStill(uri: Uri, name: String?) = name != null && fileName(uri) == name

    /** Made up on first use. Accepting an invitation replaces it with the partner's. */
    private fun code(): String = (linkState as? LinkState.Paired)?.room ?: prefs.getString("code", null)?.takeIf(codePattern::matches)
        ?: newCode().also { prefs.edit().putString("code", it).apply() }

    /** The partner's phone or this one. A server is only used by those who set one up before pairing. */
    private fun relay() = (linkState as? LinkState.Paired)?.address
        ?: prefs.getString("relay", null)?.takeIf(relayPattern::matches)

    private fun clientId(): String = prefs.getString("clientId", null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString("clientId", it).apply() }

    private fun newCode(): String {
        val letters = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // no I, O, 0 or 1: easily confused
        val random = SecureRandom()
        return String(CharArray(8) { letters[random.nextInt(letters.length)] })
    }

    private fun joinParty() {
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

        val joined = Party(address, code, clientId())
        party = joined
        pages.closeAll()
        call = Call(this, joined, ui.partnerVideo, ui.ownVideo, ::showCall, ::showHeart)
        call?.onFaces = { showFaces(true) }
        call?.onReaction = ::showReaction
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
        askedToShare = false
        ranOutAt = 0
        pausedToLoad = false
        shownSubtitles = subtitles.takeUnless { streaming }
        shownSubtitles?.let { shareSubtitles(joined, it) }
        usePlayer(androidPlayer())
        routeSound()
        player.playWhenReady = false // the party decides when to start
        if (streaming) joined.askForMovie() else openMovie(uri)
        showWatching(true)
        followParty()
    }

    private fun openMovie(uri: Uri) {
        // A streamed movie may be another one than last time. The partner knows the place anyway.
        val position = if (uri.scheme == PARTNER_SCHEME) 0 else prefs.getLong("position:$uri", 0)
        player.setMediaItem(playerItem(uri, shownSubtitles), position)
        player.prepare()
    }

    /** Starts as soon as the partner lets us stream. */
    private fun openPartnerMovie(party: Party) {
        val size = party.offeredSize() ?: return
        partnerMovie = PartnerMovie(party, size)
        openMovie(watched ?: return)
    }

    /** Their phone would use ours, and our internet, so ask first. */
    private fun askToShare(asking: Party) {
        askedToShare = true
        askedToShareAt = SystemClock.elapsedRealtime()
        val file = try {
            contentResolver.openFileDescriptor(movie ?: return, "r") ?: return
        } catch (_: IOException) {
            return
        } catch (_: SecurityException) {
            return
        }
        val size = file.statSize
        if (size <= 0) return file.close()
        val text = getString(R.string.share_text, Formatter.formatShortFileSize(this, size))
        var agreed = false
        shareSheet = Sheet(this, getString(R.string.share_title), text)
            .primary(R.string.share_yes) {
                agreed = true
                if (party === asking) asking.offerMovie(file.detachFd(), size) else file.close()
                lifecycleScope.launch {
                    val found = withContext(Dispatchers.IO) { movie?.let { readChapters(this@MainActivity, it) } }
                    if (party !== asking) return@launch
                    sharedChapters = found
                    if (found != null) call?.sendChapters(found)
                }
            }
            .secondary(R.string.share_no)
            .onClosed {
                shareSheet = null
                if (!agreed) ui.root.post { if (!agreed) file.close() }
            }
        shareSheet?.show()
    }

    /**
     * A streamed movie can run out on a slow connection. Pause for both until there's enough again;
     * otherwise this phone would keep jumping ahead to catch up and miss scenes.
     */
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
            if (content != null && party === joined) joined.shareSubtitles(file.extension, content)
        }
    }

    /** The partner's subtitles arrived. This phone has none of its own, so show them. */
    private fun showPartnerSubtitles(path: String) {
        showSubtitles(SubtitleFile(Uri.fromFile(File(path)), path))
        toast(R.string.partner_subtitles)
    }

    private fun showSubtitles(file: SubtitleFile) {
        shownSubtitles = file
        player.setMediaItem(playerItem(watched ?: return, file), player.currentPosition)
        player.prepare()
    }

    /** Bring this phone's player in line with the party. */
    private fun followParty() {
        val party = party ?: return
        val tick = party.tick(player.currentPosition, player.playbackState == Player.STATE_BUFFERING)
        if (tick.status == Status.ROOM_FULL) {
            leaveParty()
            return toast(R.string.step_full)
        }
        // Nobody hears a movie from an app they have left, so the partner has to wait too.
        val away = !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (tick.playing == true && away) {
            party.hold(playing = false)
        } else if (tick.playing != null && tick.playing != player.playWhenReady) {
            player.playWhenReady = tick.playing
        }
        if (tick.seek != null) player.seekTo(tick.seek)
        if (tick.speed != player.playbackParameters.speed) player.setPlaybackSpeed(tick.speed)
        if (this.party !== party) return // the player found something wrong, and we left
        if (streaming && partnerMovie == null) openPartnerMovie(party)
        if (streaming) waitForStream(party)
        if (!streaming) {
            val asks = party.partnerAsks()
            // Someone is waiting, so after a "not now" ask again a little later.
            if (!asks || SystemClock.elapsedRealtime() - askedToShareAt > ASK_AGAIN_MS && shareSheet == null) askedToShare = false
            if (asks && !askedToShare) askToShare(party)
        }
        val notOffered = streaming && partnerMovie == null && tick.status !in ALONE
        party.takeMessage()?.let {
            showSaid(it)
            chat.add(it, ours = false)
        }
        showPinned()
        if (chapters.isNotEmpty()) {
            val index = chapterAt(player.currentPosition)
            val name = if (index < 0) "" else nameOf(index)
            if (chapterName.text.toString() != name) chapterName.text = name
        }
        val here = tick.status !in ALONE
        if (here && !partnerIsHere) sharedChapters?.let { call?.sendChapters(it) }
        if (!here) partnerIsAway = false
        partnerIsHere = here
        call?.follow(partnerIsHere)
        showStatus(tick.status)
        if (partnerIsAway && tick.status == Status.TOGETHER) showMessage(R.string.partner_away)
        if (notOffered) showMessage(R.string.waiting_for_offer) else if (pausedToLoad) showMessage(R.string.loading_more)
        showWaiting(tick.status in WAITING || notOffered)
        val loading = waiting || pausedToLoad || player.playbackState == Player.STATE_BUFFERING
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

    /** While waiting, the loader takes the place of the controls. */
    private fun showWaiting(wait: Boolean) {
        if (wait == waiting) return
        waiting = wait
        ui.playerView.controllerAutoShow = !wait
        if (wait) ui.playerView.hideController() else if (!player.playWhenReady) ui.playerView.showController()
    }

    /** Tell the party what this viewer just did. */
    private fun shareState() {
        pausedToLoad = false
        party?.viewerActed(player.playWhenReady, player.currentPosition)
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED && party != null) {
                if (partnerIsHere) rememberMovie()
                showFaces(true)
            }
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
            if (missing) ui.root.post { switchToVlc() } else showBuiltInSubtitles(tracks)
        }

        override fun onPlayerError(error: PlaybackException) {
            if (party == null || switchToVlc()) return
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

    private fun showStatus(status: Status) {
        val message = when (status) {
            Status.CONNECTING -> R.string.connecting
            Status.WAITING_FOR_PARTNER -> R.string.waiting_partner
            Status.PARTNER_OPENING -> R.string.partner_choosing
            Status.DIFFERENT_LENGTHS -> R.string.different_files
            Status.TOGETHER, Status.ROOM_FULL -> null
        }
        ui.status.visibility = if (message == null) View.GONE else View.VISIBLE
        if (message != null) ui.status.setText(message)
        val warning = status == Status.DIFFERENT_LENGTHS
        ui.status.setBackgroundResource(if (warning) R.drawable.warning else R.drawable.player_pill)
        ui.status.setTextColor(getColor(if (warning) R.color.on_pastel else R.color.white))
    }

    private fun showMessage(message: Int) {
        ui.status.visibility = View.VISIBLE
        ui.status.setText(message)
    }

    private fun savePosition() {
        if (party == null) return
        // A finished movie starts from the beginning next time.
        val position = if (player.playbackState == Player.STATE_ENDED) 0 else player.currentPosition
        prefs.edit().putLong("position:$watched", position).apply()
    }

    private fun leaveParty() {
        val leaving = party ?: return
        val finished = watched.takeIf { !streaming && player.playbackState == Player.STATE_ENDED }
        savePosition()
        showFaces(false)
        call?.end()
        call = null
        presence?.close()
        presence = null
        party = null
        leaving.leave()
        partnerMovie?.close() // first, or VLC would wait for the rest of it
        partnerMovie = null
        player.stop()
        ui.said.removeCallbacks(hideSaid)
        ui.said.animate().cancel()
        ui.said.visibility = View.GONE
        ui.pinned.visibility = View.GONE
        ui.reactions.clear()
        gestures.reset()
        waiting = false
        ui.loader.reset()
        showWatching(false)
        followDarkModeSoon()
        if (finished != null && !isFinishing) offerToDelete(finished)
    }

    private fun showWatching(watching: Boolean) {
        ui.lobby.visibility = if (watching) View.GONE else View.VISIBLE
        ui.watch.visibility = if (watching) View.VISIBLE else View.GONE
        goBack.isEnabled = watching || !pages.isEmpty
        requestedOrientation = if (watching) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        followDarkModeSoon()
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
        link.wake()
        ui.root.post { if (party != null) keepCallGoing(inCall()) }
        call?.pauseCamera(false)
        call?.sendAway(false)
    }

    override fun onStop() {
        super.onStop()
        call?.pauseCamera(true)
        call?.sendAway(true)
        savePosition()
        pausedToLoad = false // or it would go on without anyone watching
        // Leaving the app pauses the movie for both.
        if (party != null && player.playWhenReady) {
            player.pause()
            shareState()
        }
    }

    override fun onDestroy() {
        leaveParty()
        chat.close()
        player.release()
        super.onDestroy()
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private companion object {
        private val PICTURE_SIZES = listOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT to R.string.picture_fit,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM to R.string.picture_fill,
            AspectRatioFrameLayout.RESIZE_MODE_FILL to R.string.picture_stretch,
        )
        private const val GOBLIN = "io.github.artsbyankit.bandwidthgoblin"
        private const val MOVIE_MS = 20 * 60_000L
        val codePattern = Regex("[A-Z0-9]{8}")
        const val MOST_CHAT = 200
        const val ASK_AGAIN_MS = 60_000L
        const val STREAM_AHEAD_MS = 15 * 60 * 1000
        const val RAN_OUT_MS = 700
        const val SAID_MS = 5_000L
        const val MOST_MOVIES = 50
        const val RESUME_WITH_MS = 10_000
        val ALONE = setOf(Status.CONNECTING, Status.WAITING_FOR_PARTNER)
        val WAITING = setOf(Status.CONNECTING, Status.WAITING_FOR_PARTNER, Status.PARTNER_OPENING)
    }
}
