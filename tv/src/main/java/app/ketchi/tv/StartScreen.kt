package app.ketchi.tv

import android.graphics.drawable.Animatable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import app.ketchi.Reach

class StartScreen(tv: MainActivity) : Screen(tv) {
    private var last: Movie? = null

    /** Only when there is a movie they haven't finished. */
    private val carryOn = tv.button(tv.getString(R.string.start_carry_on), R.drawable.play) {
        last?.let { tv.open(PlayerScreen(tv, it, waits = true)) }
    }.apply { visibility = View.GONE }
    private val choose = tv.button(tv.getString(R.string.start_movies), R.drawable.film) { tv.open(MoviesScreen(tv)) }
    private val connect = tv.button("", R.drawable.phone) { tv.open(if (tv.live.isPaired) PhoneScreen(tv) else ConnectScreen(tv)) }
    private val settings = tv.iconButton(R.drawable.settings, R.string.settings_title, size = 56) { tv.open(SettingsScreen(tv)) }
    override val first = choose

    private val title = tv.words(tv.getString(R.string.start_title), 60f).apply {
        letterSpacing = -0.02f
        setLineSpacing(0f, 0.96f)
    }
    private val text = tv.words(tv.getString(R.string.start_text), 22f, quiet = true).apply {
        maxWidth = tv.dp(530)
        maxLines = 3
    }
    private val bunny = ImageView(tv).apply { 
        setImageResource(if (Motion.on) R.drawable.logo_blinking else R.drawable.logo)
        setBackgroundResource(R.drawable.logo_back)
        setPadding(tv.dp(38), tv.dp(38), tv.dp(38), tv.dp(38))
    }
    private val blink: Runnable = object : Runnable {
        override fun run() {
            bunny.removeCallbacks(this)
            if (!Motion.on) return
            (bunny.drawable as? Animatable)?.start()
            bunny.postDelayed(this, 4_200)
        }
    }
    private val buttons = tv.row(carryOn, choose, connect, settings, gap = 14).apply { setPadding(0, tv.dp(12), 0, 0) }

    override val view = FrameLayout(tv).apply {
        clipChildren = false
        addView(bunny, FrameLayout.LayoutParams(tv.dp(248), tv.dp(248), Gravity.END or Gravity.TOP).apply {
            topMargin = tv.dp(84)
            marginEnd = tv.dp(104)
        })
        addView(tv.column(title, text, buttons, gap = 16), FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply {
            marginStart = tv.dp(64)
            bottomMargin = tv.dp(60)
        })
        layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
    }

    override fun onShown() {
        // Asked before the screen is drawn, so that nothing appears later and pushes the rest aside.
        onLink()
        blink.run()
    }

    override fun onLink() {
        val words = when {
            !tv.live.isPaired -> R.string.start_connect
            tv.live.reach == Reach.OFFLINE -> R.string.start_phone_away
            else -> R.string.start_connected
        }
        connect.setText(words)
        offer(tv.places.last(tv.movies, tv.live.canSend))
    }

    override fun onHidden() {
        bunny.removeCallbacks(blink)
    }

    override fun onClosed() = onHidden()

    private fun offer(movie: Movie?) {
        val remoteWaits = choose.isFocused && (last == null || movie == null) || carryOn.isFocused
        last = movie
        carryOn.visibility = if (movie == null) View.GONE else View.VISIBLE
        // Whichever comes first stands exactly below the words.
        (choose.layoutParams as LinearLayout.LayoutParams).marginStart = if (movie == null) 0 else tv.dp(14)
        val start = if (movie == null) choose else carryOn
        keepInside(start, settings)
        text.text = if (movie == null) tv.getString(if (tv.live.isPaired) R.string.start_text else R.string.about)
        else tv.getString(R.string.start_left, movie.title, tv.lengthOf(movie.duration - tv.places.of(movie)))
        if (remoteWaits) start.requestFocus()
    }
}
