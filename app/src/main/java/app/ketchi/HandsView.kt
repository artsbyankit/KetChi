package app.ketchi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.AttributeSet
import android.view.View
import kotlin.math.exp
import kotlin.math.hypot

/**
 * Holding hands: both rest a finger on the movie, and see where the other one's is. When the two meet, a heart beats
 * between them, and both phones beat with it until one lets go.
 */
class HandsView(context: Context, attrs: AttributeSet?) : View(context, attrs), Motion.Still {
    /** One finger. Its place is a part of the picture's width and height, as the phones have different screens. */
    private class Hand {
        var on = false
        val place = PointF()
        /** Where it is drawn, which follows a little behind and so looks soft. */
        val shown = PointF()
        var light = 0f
    }

    private val dp = resources.displayMetrics.density
    private val ours = Hand()
    private val theirs = Hand()
    private var heardAt = 0L
    private var sentAt = 0L
    private var metAt = 0L
    private var drawnAt = 0L
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val heart = context.getDrawable(R.drawable.heart)!!.mutate()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.white)
        textSize = 15 * dp
        textAlign = Paint.Align.CENTER
        setShadowLayer(6 * dp, 0f, 0f, 0xAA000000.toInt())
    }
    private val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java).defaultVibrator
    } else {
        @Suppress("DEPRECATION") // the new way needs Android 12
        context.getSystemService(Vibrator::class.java)
    }

    /** Where the movie's picture is right now. */
    var picture = { RectF(0f, 0f, width.toFloat(), height.toFloat()) }

    /** Our finger: its place, and whether it is still there. */
    var onHand = { _: Float, _: Float, _: Boolean -> }

    val isHolding get() = ours.on
    val isTogether get() = metAt > 0

    /** Our finger rests at this place of the screen, or moves there. */
    fun hold(x: Float, y: Float) {
        val area = picture()
        if (area.width() <= 0 || area.height() <= 0) return
        val begins = !ours.on
        ours.on = true
        ours.place.set(((x - area.left) / area.width()).coerceIn(0f, 1f), ((y - area.top) / area.height()).coerceIn(0f, 1f))
        if (begins) {
            ours.shown.set(ours.place)
            sentAt = 0
        }
        tell(SEND_EVERY_MS)
        postInvalidateOnAnimation()
    }

    fun letGo() {
        if (!ours.on) return
        ours.on = false
        onHand(ours.place.x, ours.place.y, false)
        postInvalidateOnAnimation()
    }

    /** The partner's finger. */
    fun follow(x: Float, y: Float, on: Boolean) {
        if (on && !theirs.on && theirs.light < 0.05f) theirs.shown.set(x, y)
        theirs.on = on
        theirs.place.set(x, y)
        heardAt = SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
    }

    fun clear() {
        letGo()
        theirs.on = false
        ours.light = 0f
        theirs.light = 0f
        beat(false)
        invalidate()
    }

    /** Another app is in front, or the screen is off. Nothing draws then, so nothing would end the heartbeat. */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) clear()
    }

    override fun onDetachedFromWindow() {
        beat(false)
        super.onDetachedFromWindow()
    }

    private fun tell(every: Long) {
        val now = SystemClock.uptimeMillis()
        if (now - sentAt < every) return
        sentAt = now
        onHand(ours.place.x, ours.place.y, true)
    }

    private fun beat(on: Boolean) {
        if (on == (metAt > 0)) return
        metAt = if (on) SystemClock.uptimeMillis() else 0
        // lub-dub, and a pause
        if (on) vibrator?.vibrate(VibrationEffect.createWaveform(BEAT_MS, BEAT_STRENGTH, 0)) else vibrator?.cancel()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val passed = (now - drawnAt).coerceIn(0, 50)
        drawnAt = now
        if (ours.on) tell(STILL_HERE_MS) // also when it doesn't move
        if (theirs.on && now - heardAt > GONE_MS) theirs.on = false // their phone went away
        val area = picture()
        for (hand in listOf(ours, theirs)) {
            val soft = 1 - exp(-passed / 60f)
            hand.shown.x += (hand.place.x - hand.shown.x) * soft
            hand.shown.y += (hand.place.y - hand.shown.y) * soft
            hand.light += ((if (hand.on) 1f else 0f) - hand.light) * (1 - exp(-passed / 120f))
        }
        if (!ours.on && !theirs.on && ours.light < 0.02f && theirs.light < 0.02f) return beat(false)

        // The same sum on both phones, so they meet on both or on neither.
        val apart = hypot((ours.place.x - theirs.place.x) * SHAPE, ours.place.y - theirs.place.y)
        beat(ours.on && theirs.on && apart < if (metAt > 0) PART else MEET)

        val (x, y) = area.left + ours.shown.x * area.width() to area.top + ours.shown.y * area.height()
        val (theirX, theirY) = area.left + theirs.shown.x * area.width() to area.top + theirs.shown.y * area.height()
        light(canvas, x, y, R.color.heart, ours.light)
        light(canvas, theirX, theirY, R.color.pink, theirs.light)
        if (metAt > 0) {
            val at = (now - metAt) % BEAT_LENGTH
            val swell = bump(at, 35f) * 0.16f + bump(at, 225f) * 0.26f
            val side = 30 * dp * (1 + swell) * minOf(1f, (now - metAt) / 250f)
            val (midX, midY) = (x + theirX) / 2 to (y + theirY) / 2
            heart.setBounds((midX - side).toInt(), (midY - side).toInt(), (midX + side).toInt(), (midY + side).toInt())
            heart.draw(canvas)
        } else if (theirs.on && !ours.on) {
            words(canvas, R.string.hands_theirs, theirX, theirY, area)
        } else if (ours.on && !theirs.on) {
            words(canvas, R.string.hands_ours, x, y, area)
        }
        postInvalidateOnAnimation()
    }

    /** Up and down again within a tenth of a second or two, around [middle]. */
    private fun bump(at: Long, middle: Float): Float {
        val away = (at - middle) / 60f
        return exp(-away * away)
    }

    private fun light(canvas: Canvas, x: Float, y: Float, color: Int, light: Float) {
        if (light < 0.02f) return
        val radius = 58 * dp
        val tone = context.getColor(color) and 0xFFFFFF
        glow.shader = RadialGradient(
            x, y, radius, intArrayOf(tone or 0xE6000000.toInt(), tone or 0x73000000, tone), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
        )
        glow.alpha = (255 * light).toInt().coerceIn(0, 255)
        canvas.drawCircle(x, y, radius, glow)
    }

    /** Above the finger, or it would hide them. */
    private fun words(canvas: Canvas, words: Int, x: Float, y: Float, area: RectF) {
        val text = context.getString(words)
        val half = ink.measureText(text) / 2 + 12 * dp
        val above = y - 72 * dp
        val left = maxOf(half, 0f)
        canvas.drawText(text, if (width > 2 * half) x.coerceIn(left, width - half) else width / 2f, if (above > 24 * dp) above else y + 84 * dp, ink)
    }

    private companion object {
        const val SEND_EVERY_MS = 60L
        const val STILL_HERE_MS = 500L
        const val GONE_MS = 2_500L

        /** Parts of the picture's height, for a picture that is about this much wider than high. */
        const val SHAPE = 2f
        const val MEET = 0.2f
        const val PART = 0.3f // a finger isn't quite still

        val BEAT_MS = longArrayOf(0, 70, 120, 90, 620)
        val BEAT_STRENGTH = intArrayOf(0, 150, 0, 230, 0)
        const val BEAT_LENGTH = 900L
    }
}
