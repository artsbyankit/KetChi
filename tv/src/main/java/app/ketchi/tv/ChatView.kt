package app.ketchi.tv

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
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
        Motion.pop(listOf(bubble))
        if (!isOpen) leaveSoon(bubble, words)
    }

    /** The messages are open, or closed again. */
    fun open(on: Boolean) {
        if (on == isOpen) return
        isOpen = on
        removeAllViews()
        if (on) lines.takeLast(MOST_OPEN).forEach(::show)
    }

    private fun leaveSoon(bubble: View, words: String) {
        // Long enough to look up from the movie and read it twice.
        bubble.postDelayed({ if (!isOpen && bubble.parent === this) removeView(bubble) }, STAYS_MS + words.length * LETTER_MS)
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
            maxLines = 5
        }
        addView(bubble, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            topMargin = context.dp(8)
            // Ours are further in, so it's clear at a glance who wrote.
            marginEnd = if (line.ours) 0 else context.dp(44)
            gravity = Gravity.END
        })
        return bubble
    }

    private companion object {
        const val MOST_KEPT = 30
        const val MOST_OPEN = 6
        const val MOST_NEW = 3
        const val STAYS_MS = 9_000L
        const val LETTER_MS = 70L
    }
}
