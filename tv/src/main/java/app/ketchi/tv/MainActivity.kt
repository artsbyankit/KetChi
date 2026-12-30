package app.ketchi.tv

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import app.ketchi.Updates
import app.ketchi.Hearts
import app.ketchi.Tick
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : ComponentActivity(), Live.Listener {
    val live by lazy { Live.of(this) }
    val movies by lazy { Movies(this) }
    val places by lazy { Places(this) }
    val languages by lazy { LanguageChoice(this) }

    private class Shown(val screen: Screen) {
        var focused: View? = null
    }

    private val pile = mutableListOf<Shown>()
    private lateinit var root: FrameLayout
    private lateinit var reactions: ReactionsView
    private lateinit var curtain: View

    /** One screen is going and the next one isn't here yet. */
    private var changing = false
    private lateinit var notice: TextView
    private var cameAt = 0L
    private lateinit var goBack: OnBackPressedCallback

    private var answered: (Boolean) -> Unit = {}
    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { answered(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Motion.load(this)
        root = FrameLayout(this)
        reactions = ReactionsView(this)
        root.addView(reactions, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        notice = pill(R.drawable.notice, R.color.on_near)
        root.addView(notice, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(164)
        })
        root.addView(chat, FrameLayout.LayoutParams(dp(480), WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(48)
            bottomMargin = dp(104) // above the time bar
        })
        curtain = View(this).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            visibility = View.GONE
        }
        root.addView(curtain, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)
        Hearts.watch(root)
        @Suppress("DEPRECATION") // only sending it is
        ContextCompat.registerReceiver(this, homeKey, IntentFilter(Intent.ACTION_CLOSE_SYSTEM_DIALOGS), ContextCompat.RECEIVER_EXPORTED)
        // On the first screen Back leaves KetChi, as everywhere on a TV.
        goBack = onBackPressedDispatcher.addCallback(this) {
            when {
                changing -> {}
                pile.size > 1 -> if (!pile.last().screen.onBack()) back()
                // One Back too many out of a movie shouldn't leave KetChi as well.
                SystemClock.elapsedRealtime() - cameAt > JUST_CAME_MS -> finish()
            }
        }
        pile += Shown(StartScreen(this))
        // After a new look was chosen, everything is built again in it.
        if (chosen != null) pile += Shown(SettingsScreen(this, chosen))
        chosen = null
        show()
    }

    private fun Context.pill(back: Int, colour: Int) = words("", 18f).apply {
        setBackgroundResource(back)
        setTextColor(getColor(colour))
        setPadding(dp(20), dp(8), dp(20), dp(8))
        visibility = View.GONE
    }

    fun open(screen: Screen) = open(screen, focused = currentFocus)

    /** Whatever the remote was on is chosen again when they come back. */
    private fun open(screen: Screen, focused: View?) = change(screen, forward = true) {
        pile.last().focused = focused
        pile.last().screen.onHidden()
        pile += Shown(screen)
    }

    /** Puts [screen] in the place of the one on top, so Back doesn't return to it. */
    fun replace(screen: Screen) = change(screen, forward = true) {
        pile.removeAt(pile.lastIndex).screen.onClosed()
        pile += Shown(screen)
    }

    fun back() {
        if (pile.size > 1) change(pile[pile.lastIndex - 1].screen, forward = false) { pile.removeAt(pile.lastIndex).screen.onClosed() }
    }

    private fun change(to: Screen, forward: Boolean, turn: () -> Unit) {
        if (changing) return
        changing = true
        val old = pile.last().screen
        val swap = {
            if (!isDestroyed) {
                root.removeView(old.view)
                turn()
                changing = false
                show()
            }
        }
        if (old.coversAll || to.coversAll) return Motion.throughBlack(curtain, swap)
        Motion.leave(old.view, forward) {
            swap()
            Motion.arrive(to.view, forward)
        }
    }

    private fun show() {
        val (screen, focused) = pile.last().let { it.screen to it.focused }
        root.addView(screen.view, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        cameAt = SystemClock.elapsedRealtime()
        placeNotice()
        showSky(if (screen.coversAll) null else screen.sky)
        val start = focused?.takeIf { it.isAttachedToWindow && it.isShown } ?: screen.first
        start.requestFocus()
        screen.onShown()
    }

    /** Cheap TVs are slow at painting, so nothing is painted behind a movie that covers it. */
    private fun showSky(picture: Int?) {
        if (picture == null) return window.setBackgroundDrawable(null).also { skyShows = false }
        val sky = sky?.apply { turnTo(picture) } ?: MovingSky(this, picture).also { sky = it }
        if (!skyShows) window.setBackgroundDrawable(sky)
        skyShows = true
        moveSky.run()
    }

    private var sky: MovingSky? = null
    private var skyShows = false

    private val moveSky: Runnable = object : Runnable {
        override fun run() {
            root.removeCallbacks(this)
            val sky = sky?.takeIf { skyShows && isStarted } ?: return
            sky.invalidateSelf()
            root.postDelayed(this, if (sky.isChanging) 16 else MovingSky.STEP_MS)
        }
    }

    private var isStarted = false

    /** From a movie to the list, whether they came from there or from "Carry on". */
    fun watchAnother() = if (pile.getOrNull(pile.lastIndex - 1)?.screen is MoviesScreen) back() else replace(MoviesScreen(this))

    /** Hearts for both of them, twice. */
    fun celebrate() {
        if (!Motion.on) return
        reactions.fanOut(Reaction.LOVE)
        reactions.postDelayed({ reactions.fanOut(Reaction.LOVE) }, 700)
    }

    fun isOnTop(screen: Screen) = pile.lastOrNull()?.screen === screen

    /** A few words that go away by themselves. */
    fun say(text: String, millis: Long = 3_500) {
        notice.text = text
        placeNotice()
        notice.removeCallbacks(quiet)
        Motion.fade(notice, true)
        notice.postDelayed(quiet, millis)
    }

    /** Over a movie it's below the title and a pinned message. Elsewhere the top is free. */
    private fun placeNotice() {
        (notice.layoutParams as FrameLayout.LayoutParams).topMargin = dp(if (pile.last().screen.coversAll) 164 else 27)
        notice.requestLayout()
    }

    private val quiet = Runnable { Motion.fade(notice, false) }

    fun chooseLook(dark: Boolean) {
        if (dark == Theme.isDark(this)) return
        Theme.choose(this, dark)
        chosen = SettingsScreen.LOOK
        recreate()
    }

    fun chooseMotion(on: Boolean) {
        if (on == Motion.on) return
        Motion.choose(this, on)
        chosen = SettingsScreen.MOTION
        recreate()
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        applyOverrideConfiguration(Theme.settings(Theme.isDark(newBase)))
    }

    /** From us. One from the partner looks the same. */
    fun react(reaction: Reaction) {
        reactions.fanOut(reaction)
        live.react(reaction)
    }

    // ---- What comes from the phone ----

    private val player get() = pile.lastOrNull()?.screen as? PlayerScreen

    override fun onReaction(reaction: Reaction) = reactions.fanOut(reaction)
    override fun onMessage(words: String, ours: Boolean) = chat.add(words, ours)

    /** Over everything, so a message is seen on every screen. */
    val chat by lazy { ChatView(this).apply { onAcross = { player?.makeWay() } } }

    /** Android's own page for listening, with the remote's microphone. What they say is sent as it was understood. */
    private var speaking = false
    private val listen = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { answer ->
        speaking = false
        val words = answer.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        if (words.isNotEmpty()) live.say(words)
    }

    /** Home on that page: nobody comes back from it, so the movie mustn't go on. Some TVs don't tell, so it waits only for a while. */
    private val goneHome = Runnable {
        speaking = false
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) && isStarted) leaveNow()
    }
    private val homeKey = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (speaking && intent.getStringExtra("reason") in listOf("homekey", "recentapps")) goneHome.run()
        }
    }

    fun speak() {
        if (!live.isPaired) return
        val page = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.speak_now))
        try {
            speaking = true
            listen.launch(page)
        } catch (_: ActivityNotFoundException) {
            speaking = false
            say(getString(R.string.speak_missing))
        }
    }
    override fun position() = player?.position() ?: 0
    override fun isLoading() = player?.isLoading() == true

    override fun onStateChanged() {
        if (!changing) pile.last().screen.onLink()
    }

    private var toldAt = 0L

    override fun onTick(tick: Tick) {
        player?.follow(tick)
        val now = SystemClock.elapsedRealtime()
        if (live.isSecondScreen && now - toldAt >= 500) tell()
    }

    /** The phone in their hand shows what this TV does. */
    fun tell() {
        toldAt = SystemClock.elapsedRealtime()
        val sound = getSystemService(AudioManager::class.java)
        live.sendPhone("tv") {
            player?.describe(this)
            live.describe(this)
            live.movie?.let { put("info", it.toJson()) }
            put("volume", sound.getStreamVolume(AudioManager.STREAM_MUSIC))
            put("loudest", sound.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
        }
    }

    private var listed = emptyList<Movie>()

    override fun onTogether(on: Boolean) = player?.showTogether(on) ?: Unit
    override fun onAskLighter() = player?.makeLighter() ?: Unit
    override fun onAsleep(at: Long) = player?.partnerAsleep(at) ?: Unit

    override fun onCommand(command: JSONObject) {
        val player = player
        player?.sign() // whoever uses the phone as a remote is awake
        when (command.getString("do")) {
            "key" -> press(command.getString("key"))
            "play" -> player?.play(true)
            "pause" -> player?.play(false)
            "jump" -> player?.jump(command.getLong("by"))
            "seek" -> player?.seek(command.getLong("to"))
            "close" -> if (player != null) back()
            "volume" -> {
                val way = command.getInt("by").coerceIn(-1, 1) // 0 only shows it
                getSystemService(AudioManager::class.java).adjustStreamVolume(AudioManager.STREAM_MUSIC, way, AudioManager.FLAG_SHOW_UI)
            }
            "movies" -> thread { sendMovies(movies.all().take(MOST_LISTED)) }
            "open" -> listed.getOrNull(command.getInt("index"))?.let { movie ->
                if (changing) return
                if (player != null) replace(PlayerScreen(this, movie)) else open(PlayerScreen(this, movie))
            }
        }
        tell()
    }

    private fun sendMovies(all: List<Movie>) = runOnUiThread {
        listed = all
        all.chunked(12).forEachIndexed { part, some ->
            live.sendPhone("movies") {
                put("from", part * 12)
                put("list", JSONArray(some.mapIndexed { at, movie ->
                    JSONObject().put("index", part * 12 + at).put("title", movie.title.take(120)).put("duration", movie.duration)
                }))
            }
        }
    }

    /** As if it came from the TV's own remote. */
    private fun press(key: String) {
        if (key == "back") return onBackPressedDispatcher.onBackPressed()
        val code = when (key) {
            "up" -> KeyEvent.KEYCODE_DPAD_UP
            "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "left" -> KeyEvent.KEYCODE_DPAD_LEFT
            "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "ok" -> KeyEvent.KEYCODE_DPAD_CENTER
            else -> return
        }
        // After a touch Android forgets what was chosen.
        if (currentFocus == null) pile.last().screen.first.requestFocusFromTouch()
        val now = SystemClock.uptimeMillis()
        val used = dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
        // For a real remote, Android itself then goes on to the next button.
        val way = WAYS[code]
        if (!used && way != null && !changing) currentFocus?.focusSearch(way)?.requestFocus(way)
    }

    fun askForMovies(then: () -> Unit) {
        val couldAskBefore = shouldShowRequestPermissionRationale(movies.permission)
        answered = { yes ->
            // After two refusals Android doesn't show the question any more.
            if (!yes && !couldAskBefore && !shouldShowRequestPermissionRationale(movies.permission)) openSettings()
            then()
        }
        ask.launch(movies.permission)
    }

    private fun openSettings() {
        say(getString(R.string.movies_settings))
        val page = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        if (page.resolveActivity(packageManager) != null) startActivity(page)
    }

    @SuppressLint("RestrictedApi") // the usual way to see keys; the library marks its own copy by mistake
    override fun dispatchKeyEvent(event: KeyEvent) =
        changing || pile.last().screen.onKey(event) || super.dispatchKeyEvent(event)

    private var askedUpdate = false

    /** Once each time KetChi is opened, and only on the first screen, never over a movie. */
    private fun lookForUpdate() {
        if (askedUpdate) return
        askedUpdate = true
        thread {
            val newer = Updates.newer(applicationContext) ?: return@thread
            runOnUiThread { if (isStarted && !changing && pile.size == 1) open(UpdateScreen(this, newer)) }
        }
    }

    override fun onStart() {
        super.onStart()
        lookForUpdate()
        if (pile.size > 1) pile.last().screen.onLink() // they may have allowed something meanwhile
        root.removeCallbacks(goneHome)
        isStarted = true
        moveSky.run()
        live.listener = this
        live.start()
    }

    override fun onStop() {
        super.onStop()
        if (speaking) return root.postDelayed(goneHome, SPEAKS_MS).let {} // the movie goes on behind that page
        leaveNow()
    }

    private fun leaveNow() {
        pile.last().screen.onLeft()
        isStarted = false
        // Built again in another look, the new one has already taken over.
        if (live.listener === this) {
            live.stop()
            live.listener = null
        }
    }

    override fun onDestroy() {
        root.removeCallbacks(moveSky)
        root.removeCallbacks(goneHome)
        unregisterReceiver(homeKey)
        pile.forEach { it.screen.onClosed() }
        super.onDestroy()
    }

    private companion object {
        /** Outlives the activity when it's built again in another look. */
        var chosen: Int? = null
        const val MOST_LISTED = 60
        const val JUST_CAME_MS = 1_500L
        const val SPEAKS_MS = 30_000L
        val WAYS = mapOf(
            KeyEvent.KEYCODE_DPAD_UP to View.FOCUS_UP, KeyEvent.KEYCODE_DPAD_DOWN to View.FOCUS_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT to View.FOCUS_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT to View.FOCUS_RIGHT,
        )
    }
}
