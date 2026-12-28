package app.ketchi

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Both can draw on the movie with a finger. The lines show on the other phone while they are drawn, in the same
 * place of the picture, and fade by themselves.
 */
class DrawView(context: Context, attrs: AttributeSet?) : View(context, attrs), Motion.Still {
    /** One line. Its points are parts of the picture's width and height, as the phones have different screens. */
    private class Stroke(val ours: Boolean) {
        val points = ArrayList<Float>()
        var touchedAt = SystemClock.uptimeMillis()
        var done = false
    }

    private val dp = resources.displayMetrics.density
    private val strokes = ArrayList<Stroke>()
    private var current: Stroke? = null
    private var theirs: Stroke? = null
    private var unsent = ArrayList<Float>()
    private var sentAt = 0L
    private val path = Path()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 5 * dp
        setShadowLayer(8 * dp, 0f, 0f, 0x66000000)
    }

    /** Where the movie's picture is right now. */
    var picture = { RectF(0f, 0f, width.toFloat(), height.toFloat()) }

    /** New points of our line, and whether it ends with them. */
    var onDraw = { _: List<Float>, _: Boolean -> }

    /** While on, fingers draw instead of reaching the movie. */
    var isDrawing = false

    @SuppressLint("ClickableViewAccessibility") // there is nothing to click
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isDrawing) return false
        val place = picture()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> current = Stroke(ours = true).also(strokes::add)
            MotionEvent.ACTION_MOVE -> for (index in 0 until event.historySize) add(event.getHistoricalX(index), event.getHistoricalY(index), place)
        }
        add(event.x, event.y, place)
        val ends = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
        if (ends || SystemClock.uptimeMillis() - sentAt > SEND_EVERY_MS) {
            sentAt = SystemClock.uptimeMillis()
            onDraw(unsent, ends)
            unsent = ArrayList()
        }
        if (ends) {
            current?.done = true
            current = null
        }
        invalidate()
        return true
    }

    private fun add(x: Float, y: Float, place: RectF) {
        val stroke = current ?: return
        val part = listOf((x - place.left) / place.width(), (y - place.top) / place.height())
        stroke.points += part
        unsent += part
        stroke.touchedAt = SystemClock.uptimeMillis()
    }

    /** The partner draws. */
    fun follow(points: List<Float>, ends: Boolean) {
        val stroke = theirs ?: Stroke(ours = false).also {
            strokes += it
            theirs = it
        }
        stroke.points += points
        stroke.touchedAt = SystemClock.uptimeMillis()
        if (ends) {
            stroke.done = true
            theirs = null
        }
        if (strokes.size > MOST) strokes.removeAt(0)
        invalidate()
    }

    fun clear() {
        strokes.clear()
        current = null
        theirs = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (strokes.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        strokes.removeAll { (it.done || !it.ours) && now - it.touchedAt > STAYS_MS + FADES_MS }
        val place = picture()
        for (stroke in strokes) {
            val points = stroke.points
            if (points.size < 2) continue
            path.rewind()
            var x = place.left + points[0] * place.width()
            var y = place.top + points[1] * place.height()
            path.moveTo(x, y)
            path.lineTo(x + 0.1f, y)
            for (index in 2 until points.size - 1 step 2) {
                val nextX = place.left + points[index] * place.width()
                val nextY = place.top + points[index + 1] * place.height()
                path.quadTo(x, y, (x + nextX) / 2, (y + nextY) / 2)
                x = nextX
                y = nextY
            }
            path.lineTo(x, y)
            val fade = 1 - ((now - stroke.touchedAt - STAYS_MS) / FADES_MS.toFloat()).coerceIn(0f, 1f)
            ink.color = context.getColor(if (stroke.ours) R.color.heart else R.color.pink)
            ink.alpha = (255 * fade).toInt()
            canvas.drawPath(path, ink)
        }
        if (strokes.isNotEmpty()) postInvalidateOnAnimation()
    }

    private companion object {
        const val SEND_EVERY_MS = 60L
        const val STAYS_MS = 4_000L
        const val FADES_MS = 1_200L
        const val MOST = 60
    }
}
