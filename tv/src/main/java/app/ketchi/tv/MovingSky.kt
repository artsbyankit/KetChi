package app.ketchi.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import app.ketchi.SkyColour
import kotlin.math.PI
import kotlin.math.sin

/**
 * The sky behind the screens. Its blur is painted once, in two pictures: the sky itself, and one soft light. They drift past
 * each other, so the colours seem to move behind the blur, though the TV only has to place two finished pictures. Twelve times
 * a second is enough for something this slow, in every mode.
 */
class MovingSky(private val context: Context, picture: Int) : Drawable() {
    private class Picture(val id: Int, val bitmap: Bitmap)

    private var sky = read(picture)
    private var before: Picture? = null
    private var changedAt = 0L
    private val glow = BitmapFactory.decodeResource(context.resources, R.drawable.glow, plain)

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val light = Paint(Paint.FILTER_BITMAP_FLAG)
    private val place = RectF()
    private var colouredAt = 0L

    private fun read(id: Int) = Picture(id, BitmapFactory.decodeResource(context.resources, id, plain))

    /** The next screen may have another sky. It comes softly, unless nothing should move. */
    fun turnTo(picture: Int) {
        if (picture == sky.id) return
        before = sky.takeIf { Motion.on }
        sky = read(picture)
        changedAt = SystemClock.uptimeMillis()
        invalidateSelf()
    }

    /** Whether it's changing into another one right now, which needs more than twelve pictures a second. */
    val isChanging get() = before != null

    override fun draw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        if (colouredAt == 0L || now - colouredAt > COLOUR_MS) {
            colouredAt = now
            paint.colorFilter = Sky.filter(context)
            val colour = SkyColour.turn(if (Theme.isDark(context)) DARK_GLOW else LIGHT_GLOW, SkyColour.turned())
            light.colorFilter = PorterDuffColorFilter(colour, PorterDuff.Mode.SRC_IN)
        }
        val part = ((now - changedAt) / CHANGE_MS).coerceIn(0f, 1f)
        val old = before
        if (old != null && part < 1) draw(canvas, old.bitmap, 255, now)
        draw(canvas, sky.bitmap, if (old == null) 255 else (part * 255).toInt(), now)
        if (part >= 1) before = null

        // The light is on the side without words, and goes the other way.
        val (width, height) = bounds.width().toFloat() to bounds.height().toFloat()
        val radius = height * 0.75f
        val x = width * (0.74f - 0.12f * wave(now, 53_000))
        val y = height * ((if (sky.id == R.drawable.sky_low) -0.05f else 0.30f) + 0.16f * wave(now, 37_000))
        place.set(x - radius, y - radius, x + radius, y + radius)
        light.alpha = if (sky.id == R.drawable.sky_low) 60 else 95
        canvas.drawBitmap(glow, null, place, light)
    }

    /** A little larger than the screen, so that no edge shows while it drifts. */
    private fun draw(canvas: Canvas, bitmap: Bitmap, alpha: Int, now: Long) {
        val (width, height) = bounds.width().toFloat() to bounds.height().toFloat()
        val (x, y) = width * 0.06f * wave(now, 47_000) to height * 0.04f * wave(now, 31_000)
        place.set(x - width * 0.07f, y - height * 0.05f, x + width * 1.07f, y + height * 1.05f)
        paint.alpha = alpha
        canvas.drawBitmap(bitmap, null, place, paint)
    }

    /** Between -1 and 1, there and back in [period] milliseconds. */
    private fun wave(now: Long, period: Long) = sin(2 * PI * (now % period) / period).toFloat()

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Android still asks for it")
    override fun getOpacity() = PixelFormat.OPAQUE

    companion object {
        /** Twelve pictures a second. */
        const val STEP_MS = 83L
        private const val CHANGE_MS = 360f
        private const val COLOUR_MS = 2_000L
        private const val DARK_GLOW = 0xFF4F7BFF.toInt()
        private const val LIGHT_GLOW = 0xFFA9CBFF.toInt()
        private val plain = BitmapFactory.Options().apply { inScaled = false }
    }
}
