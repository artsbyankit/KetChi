package app.ketchi

import android.content.Context
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.TextView

/** Three, two, one: the same on both phones, just before the movie starts. */
class CountView(context: Context, attrs: AttributeSet?) : TextView(context, attrs) {
    private var left = 0
    private var done = {}
    val isCounting get() = left > 0

    fun start(done: () -> Unit) {
        this.done = done
        left = 3
        removeCallbacks(next)
        show()
    }

    fun stop() {
        left = 0
        removeCallbacks(next)
        animate().cancel()
        visibility = View.GONE
    }

    private val next = Runnable {
        left--
        if (left > 0) return@Runnable show()
        visibility = View.GONE
        done()
    }

    private fun show() {
        text = left.toString()
        visibility = View.VISIBLE
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        animate().cancel()
        alpha = 1f
        scaleX = 1.6f
        scaleY = 1.6f
        animate().scaleX(1f).scaleY(1f).alpha(0.8f).setDuration(STEP_MS - 100).setInterpolator(DecelerateInterpolator())
        // Not as part of the animation, which phones can have turned off.
        postDelayed(next, STEP_MS)
    }

    private companion object {
        const val STEP_MS = 850L
    }
}
