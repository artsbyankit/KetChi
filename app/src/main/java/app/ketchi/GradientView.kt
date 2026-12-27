package app.ketchi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/** The soft blues behind the first screen. They fade into the sheet's colour at the bottom. */
class GradientView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    /** How much of the height the colours take up. */
    private val reach = if (tag == "short") 0.55f else 1f
    private val paints = List(5) { Paint(Paint.DITHER_FLAG) }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val (width, height) = w.toFloat() to h * reach
        val sky = intArrayOf(context.getColor(R.color.sky_top), context.getColor(R.color.sky_middle))
        paints[0].shader = LinearGradient(0f, 0f, 0f, height * 0.7f, sky, null, Shader.TileMode.CLAMP)
        // A pale band runs down from the top left, with a deep blue to its right.
        paints[1].shader = blur(width * 0.12f, height * 0.10f, width * 0.75f, height * 0.26f, -35f, R.color.sky_pale)
        paints[2].shader = blur(width * 1.02f, height * 0.30f, width * 0.72f, height * 0.24f, 20f, R.color.sky_deep)
        paints[3].shader = blur(width * 0.55f, height * 0.47f, width * 0.80f, height * 0.13f, 18f, R.color.sky_pale)
        val end = context.getColor(R.color.sheet)
        paints[4].shader = LinearGradient(
            0f, height * 0.36f, 0f, height * 0.66f, intArrayOf(clear(end), half(end), end), null, Shader.TileMode.CLAMP,
        )
    }

    private fun blur(x: Float, y: Float, across: Float, down: Float, degrees: Float, colour: Int): Shader {
        val middle = context.getColor(colour)
        // The uneven steps follow a bell curve, so no edge shows.
        val colours = intArrayOf(middle, part(middle, 0.78f), part(middle, 0.37f), part(middle, 0.1f), clear(middle))
        val steps = floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        return RadialGradient(0f, 0f, 1f, colours, steps, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(
                Matrix().apply {
                    setScale(across, down)
                    postRotate(degrees)
                    postTranslate(x, y)
                },
            )
        }
    }

    private fun part(colour: Int, part: Float) =
        Color.argb((Color.alpha(colour) * part).toInt(), Color.red(colour), Color.green(colour), Color.blue(colour))

    private fun half(colour: Int) = part(colour, 0.6f)

    private fun clear(colour: Int) = part(colour, 0f)

    override fun onDraw(canvas: Canvas) = paints.forEach(canvas::drawPaint)
}
