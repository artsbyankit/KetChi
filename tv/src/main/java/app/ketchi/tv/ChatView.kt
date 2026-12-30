package app.ketchi.tv

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * What the two write to each other, in bubbles at the lower right. New ones stay for a while over the movie; with the messages
 * open, the last few are all there. The TV forgets them when KetChi closes: the phones keep them.
 */
class ChatView(context: Context) : LinearLayout(context) {
    private class Line(val words: String, val ours: Boolean)

    private val lines = ArrayDeque<Line>()
    private var isOpen = false

    /** How high the bubbles may reach, so they never cover a button. */
    private var room = context.dp(ROOM_DP)

    /** How much of the right side they take, up to the screen's edge. */
    var across = 0
        private set
    var onAcross = {}

    init {
        orientation = VERTICAL
        gravity = Gravity.BOTTOM or Gravity.END
        clipChildren = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun add(words: String, ours: Boolean) {
        val line = Line(words.trim().take(500).ifEmpty { return }, ours)
        lines += line
        while (lines.size > MOST_KEPT) lines.removeFirst()
        val bubble = show(line)
        while (childCount > if (isOpen) MOST_OPEN else MOST_NEW) removeViewAt(0)
        fit()
        Motion.pop(listOf(bubble))
        if (!isOpen) leaveSoon(bubble, words)
    }

    /** The messages are open, or closed again. */
    fun open(on: Boolean) {
        if (on == isOpen) return
        isOpen = on
        removeAllViews()
        if (on) lines.takeLast(MOST_OPEN).forEach(::show)
        fit()
    }

    /** Where there is nothing else: [bottom] above the screen's edge, and up to [height] high. */
    fun place(bottom: Int, height: Int) {
        val place = layoutParams as FrameLayout.LayoutParams
        if (place.bottomMargin != context.dp(bottom)) {
            place.bottomMargin = context.dp(bottom)
            layoutParams = place
        }
        room = context.dp(height)
        fit()
    }

    /** The oldest go first. What is left of a long message is cut to the room. */
    private fun fit() {
        val wide = MeasureSpec.makeMeasureSpec(context.dp(WIDTH_DP), MeasureSpec.AT_MOST)
        val high = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (at in 0 until childCount) (getChildAt(at) as TextView).run {
            maxLines = ((room - paddingTop - paddingBottom - context.dp(8)) / lineHeight).coerceIn(1, MOST_LINES)
        }
        measure(wide, high)
        while (childCount > 1 && measuredHeight > room) {
            removeViewAt(0)
            measure(wide, high)
        }
        requestLayout()
        val now = if (childCount == 0) 0 else measuredWidth + (layoutParams as FrameLayout.LayoutParams).marginEnd
        if (now == across) return
        across = now
        onAcross()
    }

    private fun leaveSoon(bubble: View, words: String) {
        // Long enough to look up from the movie and read it twice.
        bubble.postDelayed({ 
            if (!isOpen && bubble.parent === this) {
                removeView(bubble)
                fit()
            }
        }, STAYS_MS + words.length * LETTER_MS)
    }

    private fun show(line: Line): TextView {
        val bubble = context.words(line.words, 22f).apply {
            setTextColor(context.getColor(R.color.on_pastel))
            background = GradientDrawable().apply {
                cornerRadius = context.dp(24).toFloat()
                setColor(context.getColor(if (line.ours) R.color.heart else R.color.pink))
            }
            setPadding(context.dp(20), context.dp(11), context.dp(20), context.dp(11))
            maxWidth = context.dp(430)
            maxLines = MOST_LINES
            ellipsize = TextUtils.TruncateAt.END
        }
        addView(bubble, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            topMargin = context.dp(8)
            // Ours are further in, so it's clear at a glance who wrote.
            marginEnd = if (line.ours) 0 else context.dp(44)
            gravity = Gravity.END
        })
        return bubble
    }

    companion object {
        const val WIDTH_DP = 480
        const val ROOM_DP = 270
        private const val MOST_LINES = 5
        private const val MOST_KEPT = 30
        private const val MOST_OPEN = 6
        private const val MOST_NEW = 3
        private const val STAYS_MS = 9_000L
        private const val LETTER_MS = 70L
    }
}
