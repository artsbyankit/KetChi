package app.ketchi

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout

/** The newest messages, floating over the movie for a few seconds. A tap on them answers. */
class TalkView(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private val dp = resources.displayMetrics.density
    private var typing: View? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.BOTTOM
    }

    fun show(words: String, ours: Boolean) {
        showTyping(false)
        while (childCount >= MOST) removeViewAt(0)
        val last = getChildAt(childCount - 1)
        if (last != null && last.tag == ours) (last.background as? Bubble)?.tail = false
        val bubble = Bubble.view(context, words, ours).apply { tag = ours }
        add(bubble)
        // Not as part of the animation, which phones can have turned off.
        postDelayed({ hide(bubble) }, STAYS_MS)
    }

    /** Dots while the partner writes. */
    fun showTyping(on: Boolean) {
        if (on == (typing != null)) return
        typing?.let(::removeView)
        typing = if (on) TypingDots(context).also(::add) else null
    }

    fun clear() {
        removeAllViews()
        typing = null
    }

    private fun add(bubble: View) {
        val place = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = (3 * dp).toInt() }
        addView(bubble, place)
        bubble.alpha = 0f
        bubble.translationY = 12 * dp
        bubble.animate().alpha(0.94f).translationY(0f).setDuration(220).setInterpolator(OvershootInterpolator(1.2f))
    }

    private fun hide(bubble: View) {
        if (bubble.parent !== this) return
        bubble.animate().alpha(0f).setDuration(400).withEndAction { removeView(bubble) }
    }

    private companion object {
        const val MOST = 3
        const val STAYS_MS = 7_000L
    }
}
