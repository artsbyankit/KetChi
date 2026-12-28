package app.ketchi.tv

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** A small feeling to send, as in the phone app. It is an emoji, a [picture] of ours, or bubbles. */
enum class Reaction(val title: Int, val sign: String?, val picture: Int? = null) {
    LOVE(R.string.react_love, null, R.drawable.heart),
    HAPPY(R.string.react_happy, "\uD83D\uDE04"),
    FUNNY(R.string.react_funny, "\uD83D\uDE02"),
    COOL(R.string.react_cool, "\uD83D\uDE0E"),
    SAD(R.string.react_sad, "\uD83D\uDE22"),
    SCARY(R.string.react_scary, "\uD83D\uDC7B"),
    BUBBLES(R.string.react_bubbles, null, R.drawable.bubbles),
}

/**
 * Reactions rise from the middle of the bottom and spread to the far left and right, like the phone app's `fanOut`. A TV
 * has no camera picture for them to rise around, and so no words either. Each kind is painted once and then only moved, as cheap TVs are slow.
 */
class ReactionsView(context: Context) : View(context) {
    private class Piece(
        val picture: Bitmap,
        val x: Float,
        val size: Float,
        val rise: Float,
        val sway: Float,
        val turn: Float,
        val startsAt: Long,
        /** How far it goes to the left (less than 0) or right on its way up. */
        val out: Float,
    )

    private val dp = resources.displayMetrics.density
    private val pieces = mutableListOf<Piece>()
    private val pictures = mutableMapOf<Reaction, Bitmap>()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val place = RectF()
    private val isWeak = context.getSystemService(ActivityManager::class.java).isLowRamDevice

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun fanOut(reaction: Reaction) {
        if (!Motion.on) return showStill(reaction)
        if (pieces.size > MOST_PIECES || width == 0) return // someone is having a lot of fun
        val now = SystemClock.uptimeMillis()
        val bubbles = reaction == Reaction.BUBBLES
        val picture = pictures.getOrPut(reaction) { paint(reaction) }
        val farthest = width / 2 - 48 * dp // what a TV may cut off at the edge
        repeat((if (bubbles) 28 else 18) / if (isWeak) 2 else 1) { index ->
            // Most go far, a few stay nearer, so it opens like a fan.
            val far = 1 - Random.nextFloat() * Random.nextFloat() * 0.75f
            pieces += Piece(
                picture = picture,
                x = width / 2f + (Random.nextFloat() - 0.5f) * 32 * dp,
                size = (if (bubbles) 14 + Random.nextInt(28) else 32 + Random.nextInt(24)) * dp,
                rise = height * (0.5f + Random.nextFloat() * 0.5f),
                sway = (6 + Random.nextInt(10)) * dp,
                turn = Random.nextFloat() * 2 * PI.toFloat(),
                startsAt = now + index * 45L,
                out = farthest * far * if (index % 2 == 0) -1 else 1,
            )
        }
        invalidate()
    }

    private fun paint(reaction: Reaction): Bitmap {
        val side = (56 * dp).toInt()
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val middle = side / 2f
        if (reaction == Reaction.BUBBLES) {
            val brush = Paint(Paint.ANTI_ALIAS_FLAG)
            brush.color = context.getColor(R.color.blue)
            brush.alpha = 60
            canvas.drawCircle(middle, middle, middle - 2 * dp, brush)
            brush.color = Color.WHITE
            brush.alpha = 190
            canvas.drawCircle(middle * 0.68f, middle * 0.68f, middle * 0.15f, brush)
            brush.style = Paint.Style.STROKE
            brush.strokeWidth = 2 * dp
            canvas.drawCircle(middle, middle, middle - 2 * dp, brush)
        } else if (reaction.picture != null) {
            context.getDrawable(reaction.picture)?.apply { setBounds(0, 0, side, side) }?.draw(canvas)
        } else {
            val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                textSize = side * 0.8f
            }
            canvas.drawText(reaction.sign.orEmpty(), middle, middle - (brush.ascent() + brush.descent()) / 2, brush)
        }
        return bitmap
    }

    override fun onDraw(canvas: Canvas) {
        still?.let { return drawStill(canvas, it) }
        val now = SystemClock.uptimeMillis()
        pieces.removeAll { now - it.startsAt > PIECE_MS }
        // With animations turned off in Android's own settings, they appear and fade in one place.
        val moves = ValueAnimator.areAnimatorsEnabled()
        for (piece in pieces) {
            val part = (now - piece.startsAt) / PIECE_MS.toFloat()
            if (part < 0) continue
            val way = if (moves) 1 - (1 - part) * (1 - part) else 0.4f
            val sway = if (moves) sin(piece.turn + part * 5) * piece.sway * minOf(1f, part * 4) else 0f
            val x = piece.x + piece.out * way + sway
            // To the side first and then up, so the middle of the movie stays free.
            val y = height - 6 * dp - piece.rise * if (moves) part * (0.45f + 0.55f * part) else way
            val half = piece.size / 2
            place.set(x - half, y - half, x + half, y + half)
            paint.alpha = (fade(part) * 235).toInt()
            canvas.drawBitmap(piece.picture, null, place, paint)
        }
        if (pieces.isNotEmpty()) postInvalidateOnAnimation()
    }

    private var still: Reaction? = null
    private val away = Runnable {
        still = null
        invalidate()
    }

    /** For slow TVs: painted once, and gone after a moment. */
    private fun showStill(reaction: Reaction) {
        pieces.clear()
        still = reaction
        removeCallbacks(away)
        postDelayed(away, STILL_MS)
        invalidate()
    }

    private fun drawStill(canvas: Canvas, reaction: Reaction) {
        val (x, y) = width / 2f to height * STILL_AT
        paint.alpha = 255
        place.set(x - 28 * dp, y - 28 * dp, x + 28 * dp, y + 28 * dp)
        canvas.drawBitmap(pictures.getOrPut(reaction) { paint(reaction) }, null, place, paint)
    }

    private fun fade(part: Float) = minOf(1f, part / 0.15f, (1 - part) / 0.35f).coerceIn(0f, 1f)

    private companion object {
        /** In the middle, above the player's buttons and the subtitles. */
        const val STILL_AT = 0.47f
        const val PIECE_MS = 2_400L
        const val STILL_MS = 2_200L
        const val MOST_PIECES = 60
    }
}
