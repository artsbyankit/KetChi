package app.ketchi.tv

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout

/** How KetChi looks and moves. Each choice shows what it means: a dark or a light sky, a heart that beats or rests. */
class SettingsScreen(tv: MainActivity, chosen: Int? = null) : Screen(tv) {
    override val sky = R.drawable.sky_low
    private val isDark = Theme.isDark(tv)
    private val beating = heart()

    private val dark = option(sky(0xFF1951FC.toInt(), 0xFF05060E.toInt()), R.string.look_dark, R.string.look_dark_text, isDark) { tv.chooseLook(dark = true) }
    private val light = option(sky(0xFF3781FC.toInt(), 0xFFFFFFFF.toInt()), R.string.look_light, R.string.look_light_text, !isDark) { tv.chooseLook(dark = false) }
    private val normal = option(beating, R.string.motion_normal, R.string.motion_normal_text, Motion.on) { tv.chooseMotion(on = true) }
    private val performance = option(heart(), R.string.motion_performance, R.string.motion_performance_text, !Motion.on) { tv.chooseMotion(on = false) }

    /** After a choice the remote is still where it was. */
    override val first = if (chosen == MOTION) (if (Motion.on) normal else performance) else if (isDark) dark else light

    private fun heart() = ImageView(tv).apply {
        setImageResource(R.drawable.heart)
        setPadding(tv.dp(8), tv.dp(8), tv.dp(8), tv.dp(8))
    }

    private fun sky(top: Int, bottom: Int) = ImageView(tv).apply {
        setImageDrawable(GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, bottom)).apply { cornerRadius = tv.dp(16).toFloat() })
    }

    private fun option(picture: View, title: Int, text: Int, on: Boolean, choose: () -> Unit) = tv.row(
        picture.apply { layoutParams = LinearLayout.LayoutParams(tv.dp(64), tv.dp(64)) },
        tv.column(
            tv.words(tv.getString(title), 24f),
            tv.words(tv.getString(if (on) R.string.chosen else text), 18f, quiet = true).apply {
                if (on) setTextColor(tv.getColor(R.color.accent))
            },
            gap = 2,
        ),
        gap = 20,
    ).apply {
        isFocusable = true
        isClickable = true
        setBackgroundResource(R.drawable.option)
        setPadding(tv.dp(22), tv.dp(20), tv.dp(22), tv.dp(20))
        layoutParams = LinearLayout.LayoutParams(tv.dp(418), WRAP_CONTENT)
        setOnClickListener { choose() }
        Motion.giveLife(this, 1.03f)
    }

    override val view = tv.column(
        tv.words(tv.getString(R.string.settings_title), 40f),
        tv.column(tv.words(tv.getString(R.string.settings_look), 20f, quiet = true), tv.row(dark, light, gap = 28), gap = 12),
        tv.column(tv.words(tv.getString(R.string.settings_motion), 20f, quiet = true), tv.row(normal, performance, gap = 28), gap = 12),
        tv.words(tv.getString(R.string.about), 18f, quiet = true).apply { maxWidth = tv.dp(700) },
        gap = 30,
    ).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(tv.dp(48), 0, tv.dp(48), 0)
    }

    private val beat = Motion.beat(beating)

    override fun onClosed() {
        beat?.cancel()
    }

    companion object {
        const val LOOK = 1
        const val MOTION = 2
    }
}
