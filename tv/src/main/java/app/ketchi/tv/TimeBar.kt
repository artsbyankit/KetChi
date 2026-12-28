package app.ketchi.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** How far the movie is. With a [knob] it is the player's, white like the phone's, and needs some space around the line. */
class TimeBar(context: Context, private val knob: Boolean) : View(context) {
    /** From 0 to 1. */
    var part = 0f
        set(value) {
            if (value == field) return
            field = value
            invalidate()
        }

    /** What is ready to play, from 0 to 1. */
    var ready = 0f
        set(value) {
            if (value == field) return
            field = value
            invalidate()
        }

    /** The knob and the line are larger while the remote moves them. */
    var held = false
        set(value) {
            if (value == field) return
            field = value
            if (!Motion.on) {
                size = if (value) 1f else REST
                return invalidate()
            }
            ValueAnimator.ofFloat(size, if (value) 1f else REST).setDuration(180).apply {
                addUpdateListener {
                    size = it.animatedValue as Float
                    invalidate()
                }
            }.start()
        }
    private var size = REST

    private val back = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF }
    private val seen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.white) }
    private val loaded = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFFFFF }
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.white) }

    override fun onDraw(canvas: Canvas) {
        val radius = height / 2f
        // Twice as thick when held, so it's clear from the sofa that the remote is here.
        val line = if (knob) context.dp(5) / 2f * (1 + (size - REST) / (1 - REST)) else radius
        val (from, to) = if (knob) radius to width - radius else 0f to width.toFloat()
        val at = from + (to - from) * part
        canvas.drawRoundRect(from, radius - line, to, radius + line, line, line, back)
        if (ready > part) canvas.drawRoundRect(from, radius - line, from + (to - from) * ready, radius + line, line, line, loaded)
        canvas.drawRoundRect(from, radius - line, maxOf(at, from + 2 * line), radius + line, line, line, seen)
        if (knob) canvas.drawCircle(at, radius, radius * size, white)
    }

    private companion object {
        const val REST = 0.72f
    }
}
