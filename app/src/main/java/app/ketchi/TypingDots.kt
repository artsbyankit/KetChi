package app.ketchi

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.max
import kotlin.math.sin

/** Three dots that hop one after the other while the partner writes. */
class TypingDots @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    private val bubble = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Bubble.theirs(dark = true) }
    var dark = true
        set(value) {
            field = value
            bubble.color = Bubble.theirs(value)
        }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = RectF()

    init {
        contentDescription = context.getString(R.string.chat_typing)
    }

    override fun onMeasure(width: Int, height: Int) = setMeasuredDimension((58 * dp).toInt(), (34 * dp).toInt())

    override fun onDraw(canvas: Canvas) {
        shape.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(shape, 17 * dp, 17 * dp, bubble)
        val now = SystemClock.uptimeMillis() / 1_000f
        for (index in 0..2) {
            val hop = if (ValueAnimator.areAnimatorsEnabled()) max(0f, sin(now * 7f - index * 0.9f)) else 0.5f
            dot.color = if (dark) 0xFFFFFFFF.toInt() else 0xFF141414.toInt()
            dot.alpha = (110 + 145 * hop).toInt()
            canvas.drawCircle(width / 2f + (index - 1) * 12 * dp, height / 2f + 2 * dp - hop * 6 * dp, 3.4f * dp, dot)
        }
        if (isShown) postInvalidateOnAnimation()
    }
}
