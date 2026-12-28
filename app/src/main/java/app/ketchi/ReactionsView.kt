package app.ketchi

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** A small feeling to send. It is an emoji, a [picture] of ours, or bubbles. */
enum class Reaction(val title: Int, val sign: String?, val callout: Int?, val picture: Int? = null) {
    // Older phones have no sky blue heart among their emojis.
    LOVE(R.string.react_love, null, R.string.callout_love, R.drawable.heart),
    HAPPY(R.string.react_happy, "\uD83D\uDE04", R.string.callout_happy),
    FUNNY(R.string.react_funny, "\uD83D\uDE02", R.string.callout_funny),
    COOL(R.string.react_cool, "\uD83D\uDE0E", R.string.callout_cool),
    SAD(R.string.react_sad, "\uD83D\uDE22", R.string.callout_sad),
    SCARY(R.string.react_scary, "\uD83D\uDC7B", R.string.callout_scary),
    BUBBLES(R.string.react_bubbles, null, null),
}

/** Lets reactions float up around the call for a moment. It never takes a touch. */
class ReactionsView(context: Context, attrs: AttributeSet) : View(context, attrs) {
    private class Piece(
        val sign: String?,
        val picture: Drawable?,
        val x: Float,
        val y: Float,
        val size: Float,
        val rise: Float,
        val sway: Float,
        val turn: Float,
        val startsAt: Long,
        /** How far it goes to the left (less than 0) or right on its way up. */
        val out: Float = 0f,
    )

    private class Callout(val words: String, val color: Int, val x: Float, val y: Float, val startsAt: Long)

    private val dp = resources.displayMetrics.density
    private val pieces = mutableListOf<Piece>()
    private val callouts = mutableListOf<Callout>()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val bubble = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pill = RectF()

    /**
     * Without a call: up from the middle of the bottom, and out to the far left and right like a fountain. The
     * words, such as "Love you", belong to the partner's picture, so there are none here.
     */
    fun fanOut(reaction: Reaction) {
        if (pieces.size > MOST_PIECES || width == 0) return
        val now = SystemClock.uptimeMillis()
        val bubbles = reaction == Reaction.BUBBLES
        val picture = reaction.picture?.let(context::getDrawable)?.mutate()
        val count = (if (bubbles) 28 else 18) / if (Strength.goEasy(context)) 2 else 1
        val farthest = width / 2 - 28 * dp
        repeat(count) { index ->
            // Most go far, a few stay nearer, so it opens like a fan.
            val far = 1 - Random.nextFloat() * Random.nextFloat() * 0.75f
            pieces += Piece(
                sign = reaction.sign,
                picture = picture,
                x = width / 2f + (Random.nextFloat() - 0.5f) * 24 * dp,
                y = height - 6 * dp,
                size = (if (bubbles) 8 + Random.nextInt(18) else 20 + Random.nextInt(16)) * dp,
                rise = height * (0.5f + Random.nextFloat() * 0.5f),
                sway = (4 + Random.nextInt(8)) * dp,
                turn = Random.nextFloat() * 2 * PI.toFloat(),
                startsAt = now + index * 45L,
                out = farthest * far * if (index % 2 == 0) -1 else 1,
            )
        }
        invalidate()
    }

    /** Plays [reaction] around [area], which is where the call is on the screen. */
    fun play(reaction: Reaction, area: RectF) {
        if (pieces.size > MOST_PIECES || width == 0) return // someone is having a lot of fun
        val now = SystemClock.uptimeMillis()
        val bubbles = reaction == Reaction.BUBBLES
        val picture = reaction.picture?.let(context::getDrawable)?.mutate()
        val count = (if (bubbles) 14 else 8) / if (Strength.goEasy(context)) 2 else 1
        repeat(count) { index ->
            // Mostly at the sides, so the face stays visible.
            val side = if (index % 2 == 0) Random.nextFloat() * 0.3f else 0.7f + Random.nextFloat() * 0.3f
            pieces += Piece(
                sign = reaction.sign,
                picture = picture,
                x = (area.left + area.width() * side).coerceIn(24 * dp, width - 24 * dp),
                y = area.bottom - Random.nextFloat() * area.height() * 0.3f,
                size = (if (bubbles) 8 + Random.nextInt(18) else 20 + Random.nextInt(14)) * dp,
                rise = area.height() * (0.7f + Random.nextFloat() * 0.5f),
                sway = (6 + Random.nextInt(12)) * dp,
                turn = Random.nextFloat() * 2 * PI.toFloat(),
                startsAt = now + index * 90L,
            )
        }
        callOut(reaction, area.centerX(), area.top - 6 * dp, now + 150)
        invalidate()
    }

    private fun callOut(reaction: Reaction, x: Float, y: Float, at: Long) {
        val words = context.getString(reaction.callout ?: return)
        val color = context.getColor(if (reaction == Reaction.LOVE) R.color.heart else R.color.pink)
        callouts += Callout(words, color, x.coerceIn(60 * dp, width - 60 * dp), y.coerceAtLeast(40 * dp), at)
    }

    fun clear() {
        pieces.clear()
        callouts.clear()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        pieces.removeAll { now - it.startsAt > PIECE_MS }
        callouts.removeAll { now - it.startsAt > CALLOUT_MS }
        // With animations turned off on this phone, they appear and fade in one place.
        val moves = ValueAnimator.areAnimatorsEnabled()
        for (piece in pieces) {
            val part = (now - piece.startsAt) / PIECE_MS.toFloat()
            if (part < 0) continue
            val alpha = fade(part)
            val way = if (moves) 1 - (1 - part) * (1 - part) else 0.4f
            val sway = if (moves) sin(piece.turn + part * 5) * piece.sway * (if (piece.out != 0f) minOf(1f, part * 4) else 1f) else 0f
            val x = piece.x + piece.out * way + sway
            // Those that fan out go to the side first and then up, so the middle of the picture stays free.
            val y = piece.y - piece.rise * if (piece.out != 0f && moves) part * (0.45f + 0.55f * part) else way
            if (piece.picture != null) {
                val half = (piece.size / 2).toInt()
                piece.picture.setBounds(x.toInt() - half, y.toInt() - half, x.toInt() + half, y.toInt() + half)
                piece.picture.alpha = (alpha * 235).toInt()
                piece.picture.draw(canvas)
            } else if (piece.sign == null) {
                drawBubble(canvas, x, y, piece.size / 2, alpha)
            } else {
                ink.textSize = piece.size
                ink.color = Color.WHITE
                ink.alpha = (alpha * 235).toInt()
                canvas.drawText(piece.sign, x, y, ink)
            }
        }
        for (callout in callouts) {
            val part = (now - callout.startsAt) / CALLOUT_MS.toFloat()
            if (part >= 0) drawCallout(canvas, callout, fade(part))
        }
        if (pieces.isNotEmpty() || callouts.isNotEmpty()) postInvalidateOnAnimation()
    }

    private fun fade(part: Float) = minOf(1f, part / 0.15f, (1 - part) / 0.35f).coerceIn(0f, 1f)

    private fun drawBubble(canvas: Canvas, x: Float, y: Float, radius: Float, alpha: Float) {
        bubble.style = Paint.Style.FILL
        bubble.color = context.getColor(R.color.blue)
        bubble.alpha = (alpha * 60).toInt()
        canvas.drawCircle(x, y, radius, bubble)
        bubble.style = Paint.Style.STROKE
        bubble.strokeWidth = 1.2f * dp
        bubble.color = Color.WHITE
        bubble.alpha = (alpha * 190).toInt()
        canvas.drawCircle(x, y, radius, bubble)
        bubble.style = Paint.Style.FILL
        canvas.drawCircle(x - radius * 0.35f, y - radius * 0.35f, radius * 0.16f, bubble)
    }

    private fun drawCallout(canvas: Canvas, callout: Callout, alpha: Float) {
        ink.textSize = 15 * dp
        val half = ink.measureText(callout.words) / 2 + 14 * dp
        pill.set(callout.x - half, callout.y - 16 * dp, callout.x + half, callout.y + 16 * dp)
        bubble.style = Paint.Style.FILL
        bubble.color = callout.color
        bubble.alpha = (alpha * 235).toInt()
        canvas.drawRoundRect(pill, 16 * dp, 16 * dp, bubble)
        canvas.drawCircle(callout.x + half * 0.4f, callout.y + 18 * dp, 4 * dp, bubble)
        ink.color = context.getColor(R.color.on_pastel)
        ink.alpha = (alpha * 255).toInt()
        canvas.drawText(callout.words, callout.x, callout.y + 5 * dp, ink)
    }

    private companion object {
        const val PIECE_MS = 2_400L
        const val CALLOUT_MS = 2_200L
        const val MOST_PIECES = 60
    }
}
