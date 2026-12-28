package app.ketchi.tv

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.StateListAnimator
import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.view.View
import android.view.animation.PathInterpolator

/**
 * The small movements. Screens and words stay where they are; only the thing the remote is on, or that just changed, moves.
 * There are two ways: normal, with all of it, and performance, where nothing moves at all. The viewer chooses.
 */
object Motion {
    /** The same as in the phone app: a little past the goal, like something soft. */
    private val SPRING = PathInterpolator(0.3f, 1.5f, 0.5f, 1f)
    private val GLIDE = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)
    private val AWAY = PathInterpolator(0.4f, 0f, 1f, 1f)
    private const val KEY = "motion"

    var on = true
        private set

    fun load(context: Context) {
        val kept = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        on = kept.getBoolean(KEY, !isWeak(context))
    }

    fun choose(context: Context, on: Boolean) {
        this.on = on
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
    }

    private fun isWeak(context: Context): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java)
        return manager.isLowRamDevice || ActivityManager.MemoryInfo().also(manager::getMemoryInfo).totalMem < 1_300_000_000
    }

    /** Comes a little [near]er when the remote is on it, and gives way when it's pressed. */
    fun giveLife(view: View, near: Float) {
        view.stateListAnimator = if (!on) null else StateListAnimator().apply {
            addState(intArrayOf(android.R.attr.state_pressed), scale(near * 0.9f, 80, GLIDE))
            addState(intArrayOf(android.R.attr.state_focused), scale(near, 340, SPRING))
            addState(intArrayOf(), scale(1f, 220, GLIDE))
        }
    }

    private fun scale(to: Float, millis: Long, how: PathInterpolator) = AnimatorSet().apply {
        playTogether(ObjectAnimator.ofFloat(null, View.SCALE_X, to), ObjectAnimator.ofFloat(null, View.SCALE_Y, to))
        duration = millis
        interpolator = how
    }

    /** Appears or goes where it is. */
    fun fade(view: View, visible: Boolean) {
        view.animate().cancel()
        if (!on) {
            view.alpha = 1f
            view.visibility = if (visible) View.VISIBLE else View.GONE
        } else if (visible) {
            if (view.visibility != View.VISIBLE) view.alpha = 0f
            view.visibility = View.VISIBLE
            view.animate().alpha(1f).setStartDelay(0).setDuration(180)
        } else if (view.visibility == View.VISIBLE) {
            view.animate().alpha(0f).setStartDelay(0).setDuration(140).withEndAction { view.visibility = View.GONE }
        }
    }

    /** A screen goes: a little nearer when going on, a little farther away when going back. Then [then]. */
    fun leave(view: View, forward: Boolean, then: () -> Unit) {
        if (!on) return then()
        val size = if (forward) 1.02f else 0.98f
        view.animate().alpha(0f).scaleX(size).scaleY(size).setStartDelay(0).setDuration(150).setInterpolator(AWAY).withLayer().withEndAction {
            view.alpha = 1f
            view.scaleX = 1f
            view.scaleY = 1f
            then()
        }
    }

    /** The next one settles in its place, without going past it. */
    fun arrive(view: View, forward: Boolean) {
        if (!on) return
        val size = if (forward) 0.98f else 1.02f
        view.alpha = 0f
        view.scaleX = size
        view.scaleY = size
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(0).setDuration(320).setInterpolator(GLIDE).withLayer()
    }

    /** Into and out of a movie the lights go down and up again. The movie's own picture can't fade, so black passes over it. */
    fun throughBlack(curtain: View, then: () -> Unit) {
        if (!on) return then()
        curtain.visibility = View.VISIBLE
        curtain.animate().alpha(1f).setStartDelay(0).setDuration(220).withEndAction {
            then()
            curtain.animate().alpha(0f).setStartDelay(80).setDuration(380).withEndAction { curtain.visibility = View.GONE }
        }
    }

    /** Small things, one after the other, each in its own place. */
    fun pop(views: List<View>) {
        if (on) views.forEachIndexed { index, view ->
            view.scaleX = 0.7f
            view.scaleY = 0.7f
            view.alpha = 0f
            view.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(60 + index * 45L).setDuration(380).setInterpolator(SPRING)
                .withEndAction { view.animate().startDelay = 0 }
        }
    }

    /** Swings back from [degrees], to answer the remote. */
    fun swing(view: View, degrees: Float) {
        if (!on) return
        view.rotation = degrees
        view.animate().rotation(0f).setDuration(520).setInterpolator(SPRING)
    }

    /** A new sign in an old place. */
    fun turnInto(view: View, change: () -> Unit) {
        change()
        if (!on || !view.isShown) return
        view.alpha = 0.3f
        view.animate().alpha(1f).setStartDelay(0).setDuration(220)
    }

    /** Beats like a heart until it is cancelled. Only moves a finished picture, which even a cheap TV does easily. */
    fun beat(view: View): ValueAnimator? = if (!on) null else ObjectAnimator.ofPropertyValuesHolder(
        view,
        PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.13f),
        PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.13f),
    ).apply {
        duration = 850
        repeatCount = ValueAnimator.INFINITE
        repeatMode = ValueAnimator.REVERSE
        start()
    }
}
