package app.ketchi

import android.annotation.SuppressLint
import android.app.Activity
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/** Connects our own TV with its code, and is a remote for it afterwards. */
class TvPages(private val activity: Activity, private val pages: Pages, private val codeIn: (String) -> String?) {
    private val tv = OwnTv.of(activity)
    private var page: Page? = null
    private var shown: Any? = null
    private var remote: Remote? = null

    /** The TV's movies, on top of the remote, and which ones they were. */
    private var list: Page? = null
    private var listed: List<TvMovie>? = null

    /** Call it about once a second, and whenever something changes. */
    fun follow() {
        val page = page ?: return
        if (list?.isInFront == true) {
            if (tv.movies !== listed) chooseMovie(replace = true) // they have arrived
            return
        }
        list = null
        if (!page.isInFront) {
            if (tv.link.state().isPairing) tv.link.cancel() // they went back
            this.page = null
            remote = null
            return
        }
        if (key() != shown) show(replace = true)
        remote?.show(tv)
    }

    private fun key(): Any = when (val state = tv.link.state()) {
        is LinkState.Paired -> standing()
        else -> state
    }

    /** How far the TV is with connecting to the partner itself. */
    private enum class Standing { NEW, ASKED, KNOWN }

    private fun standing() = when {
        Introduction.answer(activity) != null -> Standing.KNOWN
        Introduction.isAsked(activity) -> Standing.ASKED
        else -> Standing.NEW
    }

    fun join(code: String) {
        tv.start()
        tv.link.join(code)
        show()
    }

    fun show(replace: Boolean = false) {
        tv.start()
        val state = tv.link.state()
        shown = key()
        remote = null
        val new = when (state) {
            is LinkState.AwaitingYes -> Page(pages, text(R.string.tv_pictures), text(R.string.tv_pictures_text)).large(state.pictures)
            LinkState.Looking -> Page(pages, text(R.string.tv_looking), text(R.string.tv_looking_text))
            is LinkState.Failed -> Page(pages, text(R.string.pair_failed), text(R.string.tv_failed))
                .primary(R.string.pair_again, stay = true) { tv.link.cancel() }
            is LinkState.Paired -> Page(pages, text(R.string.tv_title)).apply {
                val remote = Remote(activity, tv) {
                    tv.askForMovies() // there may be new ones
                    chooseMovie()
                }
                custom(remote)
                holdCorner(
                    R.string.tv_forget, Contents.HOLD_TO_FORGET_MS,
                    tapped = { Toast.makeText(activity, R.string.tv_forget_hold, Toast.LENGTH_LONG).show() },
                ) { tv.forget() }
                this@TvPages.remote = remote
                if (PhoneLink.of(activity).state() is LinkState.Paired) {
                    val (title, detail) = when (standing()) {
                        Standing.KNOWN -> R.string.tv_direct_done to R.string.tv_direct_done_text
                        Standing.ASKED -> R.string.tv_direct_asked to R.string.tv_direct_asked_text
                        Standing.NEW -> R.string.tv_direct to R.string.tv_direct_text
                    }
                    item(text(title), text(detail), stay = true) {
                        if (standing() == Standing.KNOWN) return@item
                        if (!tv.isThere) return@item Toast.makeText(activity, R.string.tv_away_text, Toast.LENGTH_LONG).show()
                        tv.letItFindPartner()
                    }
                }
            }
            else -> Page(pages, text(R.string.tv_connect), text(R.string.tv_connect_text))
                .field("", R.string.tv_code, InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, R.string.code_yes, stay = true, code = true) { typed ->
                    val code = codeIn(typed)
                    if (code != null) tv.link.join(code)
                    code != null
                }
        }
        page = new
        new.show(replace)
        remote?.show(tv)
    }

    private fun text(id: Int) = activity.getString(id)

    private fun chooseMovie(replace: Boolean = false) {
        if (!tv.isThere) return
        listed = tv.movies
        val list = Page(pages, text(R.string.tv_movies), if (tv.movies.isEmpty()) text(R.string.tv_movies_none) else null)
        for (movie in tv.movies) {
            val length = if (movie.duration > 0) DateUtils.formatElapsedTime(movie.duration / 1000) else null
            list.item(movie.title, length) { tv.open(movie) }
        }
        this.list = list
        list.show(replace)
    }

    /** The buttons, and what the TV shows right now. */
    @SuppressLint("ViewConstructor") // only made here
    private class Remote(activity: Activity, private val tv: OwnTv, movies: () -> Unit) : LinearLayout(activity) {
        private val dp = resources.displayMetrics.density
        private val movie = words(17f, R.color.text)
        private val status = words(14f, R.color.text_quiet)
        private val at = words(13f, R.color.text_quiet)
        private val rest = words(13f, R.color.text_quiet)
        private var dragging = false
        private val bar = SeekBar(activity).apply {
            max = 1_000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, now: Int, byHand: Boolean) {
                    if (byHand) at.text = clock((tv.state?.duration ?: 0) * now / 1_000)
                }
                override fun onStartTrackingTouch(bar: SeekBar) {
                    dragging = true
                }
                override fun onStopTrackingTouch(bar: SeekBar) {
                    dragging = false
                    tv.seek((tv.state?.duration ?: 0) * bar.progress / 1_000)
                }
            })
        }
        private val play = button(R.drawable.play, R.string.tv_play, 72) { tv.toggle() }

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(status, wide())
            addView(movie, wide(top = 4))
            addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(at)
                addView(bar, LayoutParams(0, WRAP_CONTENT, 1f))
                addView(rest)
            }, wide(top = 12))
            addView(row(
                button(R.drawable.small_back, R.string.tv_back_10, 56) { tv.jump(-10_000) },
                play,
                button(R.drawable.small_forward, R.string.tv_forward_10, 56) { tv.jump(10_000) },
            ), wide(top = 4))
            addView(ring(), LayoutParams((220 * dp).toInt(), (220 * dp).toInt()).apply { topMargin = (14 * dp).toInt() })
            addView(row(
                button(R.drawable.back, R.string.tv_back, 52) { tv.press("back") },
                sign("−", R.string.tv_quieter) { tv.volume(-1) },
                button(R.drawable.volume, R.string.tv_volume, 52) { tv.volume(0) },
                sign("+", R.string.tv_louder) { tv.volume(1) },
                button(R.drawable.tv_film, R.string.tv_movies, 52, movies),
            ), wide(top = 14))
            val feelings = LinearLayout(activity)
            for (reaction in Reaction.entries) {
                val view = Contents.sign(activity, reaction)
                view.setOnClickListener {
                    Motion.beat(view, 1.5f)
                    tv.react(reaction)
                }
                feelings.addView(view, LayoutParams(0, (48 * dp).toInt(), 1f))
            }
            addView(feelings, wide(top = 10))
        }

        private fun wide(top: Int = 0) = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (top * dp).toInt() }

        private fun words(size: Float, color: Int) = TextView(context).apply {
            textSize = size
            setTextColor(context.getColor(color))
            gravity = Gravity.CENTER
            maxLines = 2
        }

        private fun row(vararg views: View) = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            for (view in views) {
                val side = view.layoutParams.width
                addView(view, LayoutParams(side, side).apply { marginStart = (8 * dp).toInt(); marginEnd = (8 * dp).toInt() })
            }
        }

        /** Holding it repeats, as on a real remote. */
        @SuppressLint("ClickableViewAccessibility") // a click still works
        private fun View.act(action: () -> Unit) {
            val again = object : Runnable {
                override fun run() {
                    action()
                    postDelayed(this, 160)
                }
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                action()
            }
            setOnLongClickListener {
                again.run()
                true
            }
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) removeCallbacks(again)
                false
            }
        }

        private fun button(picture: Int, name: Int, size: Int, action: () -> Unit) = ImageButton(context).apply {
            setImageResource(picture)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            imageTintList = context.getColorStateList(R.color.text)
            setBackgroundResource(R.drawable.tv_key)
            contentDescription = resources.getString(name)
            layoutParams = LayoutParams((size * dp).toInt(), (size * dp).toInt())
            act(action)
        }

        private fun sign(sign: String, name: Int, action: () -> Unit) = TextView(context).apply {
            text = sign
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(context.getColor(R.color.text))
            setBackgroundResource(R.drawable.tv_key)
            contentDescription = resources.getString(name)
            layoutParams = LayoutParams((52 * dp).toInt(), (52 * dp).toInt())
            act(action)
        }

        /** Up, down, left, right, and OK in the middle. */
        private fun ring() = FrameLayout(context).apply {
            setBackgroundResource(R.drawable.tv_ring)
            fun arrow(turned: Float, name: Int, key: String, place: Int) = addView(
                ImageButton(context).apply {
                    setImageResource(R.drawable.chevron)
                    imageTintList = context.getColorStateList(R.color.text)
                    rotation = turned
                    setBackgroundResource(R.drawable.round_ripple)
                    contentDescription = resources.getString(name)
                    act { tv.press(key) }
                },
                FrameLayout.LayoutParams((68 * dp).toInt(), (68 * dp).toInt(), place),
            )
            arrow(-90f, R.string.tv_up, "up", Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            arrow(90f, R.string.tv_down, "down", Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            arrow(180f, R.string.tv_left, "left", Gravity.LEFT or Gravity.CENTER_VERTICAL)
            arrow(0f, R.string.tv_right, "right", Gravity.RIGHT or Gravity.CENTER_VERTICAL)
            addView(
                TextView(context).apply {
                    text = resources.getString(R.string.tv_ok)
                    textSize = 18f
                    gravity = Gravity.CENTER
                    setTextColor(context.getColor(R.color.on_ink))
                    setBackgroundResource(R.drawable.tv_ok)
                    act { tv.press("ok") }
                },
                FrameLayout.LayoutParams((78 * dp).toInt(), (78 * dp).toInt(), Gravity.CENTER),
            )
        }

        fun show(tv: OwnTv) {
            val now = tv.state
            status.setText(
                when {
                    !tv.isThere -> R.string.tv_away
                    tv.isDetour -> R.string.tv_detour
                    tv.isTogether -> R.string.tv_together
                    now?.movie != null -> R.string.tv_alone
                    else -> R.string.tv_ready
                },
            )
            movie.text = if (tv.isThere) now?.movie ?: resources.getString(R.string.tv_no_movie) else resources.getString(R.string.tv_away_text)
            alpha = if (tv.isThere) 1f else 0.5f
            val length = now?.duration ?: 0
            bar.isEnabled = length > 0
            rest.text = if (length > 0) clock(length) else ""
            showPlace()
        }

        /** The same second as on the TV, also right after somebody jumps, pauses or plays. */
        private fun showPlace() {
            val sign = if (tv.isPlaying) R.drawable.pause else R.drawable.play
            if (sign != playSign) play.setImageResource(sign)
            playSign = sign
            if (dragging) return
            val length = tv.state?.duration ?: 0
            bar.progress = if (length > 0) (tv.placeNow * 1_000 / length).toInt() else 0
            val words = if (length > 0) clock(tv.placeNow) else ""
            if (at.text.toString() != words) at.text = words
        }

        private var playSign = 0
        private val follow = object : Runnable {
            override fun run() {
                showPlace()
                postDelayed(this, 200)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            post(follow)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(follow)
            super.onDetachedFromWindow()
        }

        private fun clock(time: Long) = DateUtils.formatElapsedTime(time / 1000)
    }
}
