package app.ketchi.tv

import android.graphics.drawable.BitmapDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Button
import app.ketchi.LinkState
import app.ketchi.QrCode
import app.ketchi.Reach

/** The code for a phone. Where it's typed there decides whether this TV is a partner or a second screen. */
class ConnectScreen(tv: MainActivity, private val refused: String? = null) : Screen(tv) {
    override val first = tv.button(tv.getString(R.string.connect_new)) { tv.live.link.newCode() }

    private val title = tv.words(tv.getString(R.string.connect_title), 40f)

    private val steps = tv.column(
        *tv.resources.getStringArray(R.array.connect_steps).mapIndexed { index, step ->
            val number = tv.words("${index + 1}", 18f).apply {
                gravity = Gravity.CENTER
                setTextColor(tv.getColor(R.color.accent))
                setBackgroundResource(R.drawable.step)
                layoutParams = LinearLayout.LayoutParams(tv.dp(36), tv.dp(36))
            }
            tv.row(number, tv.words(step, 22f).apply { setTextColor(tv.getColor(R.color.quiet)) })
        }.toTypedArray(),
        gap = 12,
    )

    /** Each letter on its own tile, so nobody loses their place while typing it. */
    private val tiles = List(8) { index ->
        tv.words("", 32f).apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
            setBackgroundResource(R.drawable.tile)
            layoutParams = LinearLayout.LayoutParams(tv.dp(46), tv.dp(60))
        }
    }
    private val code = tv.row(*tiles.toTypedArray(), gap = 0).apply {
        for (index in 1 until childCount) (getChildAt(index).layoutParams as LinearLayout.LayoutParams).marginStart = tv.dp(if (index == 4) 20 else 6)
    }

    private val qr = ImageView(tv).apply {
        contentDescription = tv.getString(R.string.connect_qr)
        setBackgroundResource(R.drawable.round_white)
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(tv.dp(QR_DP), tv.dp(QR_DP))
    }

    override val view: View = tv.row(
        tv.column(title, steps, code, first, gap = 24).apply { layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) },
        qr,
        gap = 40,
    ).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(tv.dp(64), tv.dp(48), tv.dp(72), tv.dp(27))
    }

    private var shown = ""

    override fun onShown() {
        if (!tv.live.link.state().isPairing) tv.live.link.invite()
        onLink()
    }

    override fun onLink() {
        when (val state = tv.live.link.state()) {
            is LinkState.Inviting -> show(state.code)
            // Right after a No, the pictures we refused are still there for a moment.
            is LinkState.Asked -> if (state.pictures != refused) tv.replace(PicturesScreen(tv, state.pictures))
            is LinkState.Paired -> tv.back()
            is LinkState.Failed -> {
                tv.live.link.cancel()
                tv.live.link.invite()
            }
            else -> {}
        }
    }

    private fun show(letters: String) {
        if (letters == shown) return
        shown = letters
        code.contentDescription = letters
        tiles.forEachIndexed { index, tile -> tile.text = letters.getOrNull(index)?.toString() }
        // Without smoothing, so the squares stay sharp.
        qr.setImageDrawable(BitmapDrawable(tv.resources, QrCode.picture("ketchi://tv/$letters")).apply { isFilterBitmap = false })
        Motion.pop(tiles)
    }

    override fun onClosed() {
        if (tv.live.link.state() is LinkState.Inviting) tv.live.link.cancel()
    }

    private companion object {
        const val QR_DP = 297 // nine for each of its 33 squares
    }
}

/** Both compare the pictures, as between two phones, so nobody can get in between. */
class PicturesScreen(tv: MainActivity, private val shown: String) : Screen(tv) {
    private var answered = false
    override val first = tv.button(tv.getString(R.string.pictures_yes)) {
        answered = true
        tv.live.link.answer(true)
    }
    private val no = tv.button(tv.getString(R.string.pictures_no)) {
        answered = true
        tv.live.link.answer(false)
        tv.replace(ConnectScreen(tv, refused = shown))
    }

    private val pictures = shown.split(" ").filter(String::isNotEmpty).map { picture ->
        tv.words(picture, 64f).apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
            setBackgroundResource(R.drawable.round_tile)
            layoutParams = LinearLayout.LayoutParams(tv.dp(132), tv.dp(132))
        }
    }

    override val view = tv.column(
        tv.words(tv.getString(R.string.pictures_title), 40f),
        tv.words(tv.getString(R.string.pictures_text), 22f, quiet = true),
        tv.row(*pictures.toTypedArray(), gap = 20),
        tv.row(first, no),
        gap = 24,
    ).apply { gravity = Gravity.CENTER }

    init {
        Motion.pop(pictures)
    }

    /** Something may have happened while this screen was still coming. */
    override fun onShown() = onLink()

    override fun onLink() {
        when (val state = tv.live.link.state()) {
            is LinkState.Asked -> if (state.pictures != shown) tv.replace(PicturesScreen(tv, state.pictures)) // someone else
            is LinkState.Paired -> {
                tv.say(tv.getString(R.string.start_connected))
                tv.back()
            }
            else -> tv.replace(ConnectScreen(tv)) // the other phone has gone
        }
    }

    override fun onClosed() {
        if (!answered) tv.live.link.answer(false)
    }
}

/** The phone that is connected, and a way to end that. */
class PhoneScreen(tv: MainActivity) : Screen(tv) {
    override val first = tv.button(tv.getString(R.string.phone_done)) { tv.back() }
    private val status = tv.words("", 22f, quiet = true).apply { gravity = Gravity.CENTER }
    private var sure = false
    private val forget: View = tv.button(tv.getString(R.string.phone_forget)) { end() }

    private val note = tv.words(tv.getString(R.string.phone_forget_note), 18f, quiet = true).apply {
        gravity = Gravity.CENTER
        maxWidth = tv.dp(560)
    }

    override val view = tv.column(
        tv.words(tv.getString(R.string.phone_title), 40f), status, tv.row(first, forget), note, gap = 24,
    ).apply { gravity = Gravity.CENTER }

    override fun onShown() = onLink()

    override fun onLink() {
        val live = tv.live
        status.setText(
            when {
                live.reach == Reach.OFFLINE -> R.string.phone_away
                live.isSecondScreen -> R.string.phone_second
                else -> R.string.phone_partner
            },
        )
    }

    private fun end() {
        if (!sure) {
            sure = true
            (forget as Button).setText(R.string.phone_sure)
            return
        }
        tv.live.forget()
        tv.back()
    }
}
