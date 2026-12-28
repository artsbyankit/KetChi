package app.ketchi

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.animation.OvershootInterpolator
import android.widget.TextView

/** A chat bubble. The last one in a row has a tail that points to whoever wrote it. */
class Bubble(private val dp: Float, colour: Int, private val ours: Boolean, private val heart: Drawable?) : Drawable() {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colour }
    private val path = Path()
    private val tailPath = Path()

    var tail = true
        set(value) {
            field = value
            shape()
            invalidateSelf()
        }

    /** Someone gave it a heart, which sits on its upper corner. */
    var loved = false
        set(value) {
            if (value == field) return
            field = value
            // The heart grows a little too large before it settles.
            ValueAnimator.ofFloat(heartSize, if (value) 1f else 0f).setDuration(if (value) 460 else 160).apply {
                interpolator = if (value) OvershootInterpolator(3f) else null
                addUpdateListener {
                    heartSize = it.animatedValue as Float
                    invalidateSelf()
                }
            }.start()
        }

    private var heartSize = 0f

    override fun onBoundsChange(bounds: android.graphics.Rect) = shape()

    private fun shape() {
        val side = TAIL * dp
        val body = RectF(bounds)
        if (ours) body.right -= side else body.left += side
        val round = minOf(18 * dp, body.height() / 2)
        path.rewind()
        path.addRoundRect(body, round, round, Path.Direction.CW)
        if (!tail) return
        // From the lower part of the side, out to the corner and back under the bubble.
        val edge = if (ours) body.right else body.left
        val out = if (ours) 1 else -1
        tailPath.rewind()
        tailPath.moveTo(edge, body.bottom - 16 * dp)
        tailPath.quadTo(edge, body.bottom - 4 * dp, edge + out * side, body.bottom)
        tailPath.quadTo(edge - out * 3 * dp, body.bottom + 0.5f * dp, edge - out * 11 * dp, body.bottom - 4 * dp)
        tailPath.close()
        path.op(tailPath, Path.Op.UNION)
    }

    override fun draw(canvas: Canvas) {
        canvas.drawPath(path, ink)
        if (heartSize <= 0f || heart == null) return
        // On the side away from its writer. The chat lets it stick out a little.
        val x = if (ours) bounds.left + 1 * dp else bounds.right - 1 * dp
        val y = bounds.top + 1 * dp
        canvas.drawCircle(x, y, 11 * dp * heartSize, badge)
        val half = (7 * dp * heartSize).toInt()
        heart.setBounds(x.toInt() - half, y.toInt() - half, x.toInt() + half, y.toInt() + half)
        heart.draw(canvas)
    }

    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF262628.toInt() }

    override fun setAlpha(alpha: Int) {
        ink.alpha = alpha
    }

    override fun setColorFilter(filter: ColorFilter?) {
        ink.colorFilter = filter
    }

    @Deprecated("Android still asks for it")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        /** The partner's bubble. */
        fun theirs(dark: Boolean) = if (dark) 0xFF3A3A3C.toInt() else 0xFFE9E9EB.toInt()

        /** How far the tail sticks out. */
        const val TAIL = 6f

        /** A few emoji and nothing else are shown large, without a bubble. */
        private fun isOnlySigns(words: String) = words.codePointCount(0, words.length) <= 6 &&
            words.isNotBlank() && words.none { it.isLetterOrDigit() || it.code in 0x21..0x7E || it == '•' }

        fun view(context: Context, words: String, ours: Boolean, dark: Boolean = true) = TextView(context).apply {
            val dp = resources.displayMetrics.density
            text = words
            textSize = 16f
            setTextColor(context.getColor(if (ours || !dark) R.color.on_pastel else R.color.white))
            contentDescription = if (ours) resources.getString(R.string.said_sent, words) else words
            val signs = isOnlySigns(words)
            if (signs) textSize = 34f
            val colour = if (ours) context.getColor(R.color.heart) else theirs(dark)
            background = Bubble(dp, if (signs) Color.TRANSPARENT else colour, ours, context.getDrawable(R.drawable.heart))
            val (left, right) = if (ours) 13f to 13 + TAIL else 13 + TAIL to 13f
            val (top, bottom) = if (signs) 0f to 0f else 7f to 8f
            setPadding((left * dp).toInt(), (top * dp).toInt(), (right * dp).toInt(), (bottom * dp).toInt())
        }
    }
}
