package app.ketchi

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.animation.ValueAnimator
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView

/**
 * How things move in KetChi: quick to answer, soft to settle, and a little past their goal before they rest.
 * Phones with animations turned off skip all of it, as Android then gives every animation no time.
 */
object Motion {
    /** Overshoots a little, like something soft. */
    val SPRING = PathInterpolator(0.3f, 1.5f, 0.5f, 1f)
    val GLIDE = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)
    val LEAVE = PathInterpolator(0.4f, 0f, 1f, 1f)

    /** Everything that can be tapped inside [root] gives way under the finger. */
    fun giveLife(root: View) {
        if (root.isClickable && root !is EditText && root !is Still && (root is ImageButton || root.stateListAnimator == null)) {
            // Wide things need less, or their edges would travel far.
            root.stateListAnimator = press(if (root.layoutParams?.width == ViewGroup.LayoutParams.MATCH_PARENT) 0.97f else 0.82f)
        }
        if (root is ViewGroup) for (index in 0 until root.childCount) giveLife(root.getChildAt(index))
    }

    /** For views that are clickable only to catch taps, or move by themselves. */
    interface Still

    private fun press(to: Float) = StateListAnimator().apply {
        addState(intArrayOf(android.R.attr.state_pressed), scale(to, 90, GLIDE))
        addState(intArrayOf(), scale(1f, 380, SPRING))
    }

    private fun scale(to: Float, millis: Long, how: PathInterpolator) = AnimatorSet().apply {
        playTogether(ObjectAnimator.ofFloat(null, View.SCALE_X, to), ObjectAnimator.ofFloat(null, View.SCALE_Y, to))
        duration = millis
        interpolator = how
    }

    /** The parts of a page or list arrive one after the other. */
    fun flowIn(group: ViewGroup, delay: Long = 0) {
        for (index in 0 until minOf(group.childCount, MOST_FLOWING)) {
            val child = group.getChildAt(index)
            if (child.visibility != View.VISIBLE) continue
            child.alpha = 0f
            child.translationY = 22 * child.dp
            child.animate().alpha(1f).translationY(0f).setStartDelay(delay + index * 34L).setDuration(340)
                .setInterpolator(GLIDE).withEndAction { child.animate().startDelay = 0 }
        }
    }

    /** Appears out of a point, for example a sign that was not there before. */
    fun pop(view: View, delay: Long = 0, from: Float = 0.4f) {
        view.animate().cancel()
        view.visibility = View.VISIBLE
        view.alpha = 0f
        view.scaleX = from
        view.scaleY = from
        view.translationY = 0f // it may have been on its way in
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(delay).setDuration(420).setInterpolator(SPRING)
            .withEndAction { view.animate().startDelay = 0 }
    }

    /** One beat, to answer something that just happened. */
    fun beat(view: View, to: Float = 1.25f) {
        // Without cancel(), which would leave something that is still coming in half transparent.
        view.animate().scaleX(to).scaleY(to).setDuration(110).setInterpolator(GLIDE).withEndAction {
            view.animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(SPRING)
        }
    }

    /** New words glide in where the old ones were. */
    fun say(view: TextView, words: CharSequence) {
        if (view.text.toString() == words.toString()) return
        if (!view.isShown || view.text.isEmpty()) {
            view.text = words
            return
        }
        view.animate().cancel()
        view.animate().alpha(0f).translationY(-8 * view.dp).setDuration(120).setInterpolator(LEAVE).withEndAction {
            view.text = words
            view.translationY = 10 * view.dp
            view.animate().alpha(1f).translationY(0f).setDuration(300).setInterpolator(GLIDE)
        }
    }

    /** Appears or goes without the rest jumping: the space opens softly. */
    fun show(view: View, visible: Boolean) {
        if (visible == (view.visibility == View.VISIBLE)) return
        if (visible) pop(view, from = 0.9f) else view.visibility = View.GONE
    }

    /** Slow clouds: cheap, as only the finished picture moves. */
    fun drift(view: View): ObjectAnimator {
        view.scaleX = 1.18f
        view.scaleY = 1.12f
        return ObjectAnimator.ofFloat(view, View.TRANSLATION_X, -26 * view.dp, 26 * view.dp).apply {
            duration = 11_000
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }
    }

    private val View.dp get() = resources.displayMetrics.density
    private const val MOST_FLOWING = 14
}
