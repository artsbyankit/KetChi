package app.ketchi

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.annotation.RequiresApi

/** The soft sky behind the first screen, in the colour of the moment. It fades into the sheet's colour at the bottom. */
class GradientView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    /** How much of the height the colours take up. */
    private val reach = if (tag == "short") 0.55f else 1f
    private val paints = List(5) { Paint(Paint.DITHER_FLAG) }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private var turned = 0f
    private val moves = !Strength.goEasy(context) && ValueAnimator.areAnimatorsEnabled()
    private val again = Runnable(::follow)

    /** Whether the sky already moves by itself. */
    val isWindy get() = wind != null

    /** Clouds that a light wind moves and swirls. Only newer phones can paint this, and only strong ones should. */
    private val wind = if (moves && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Wind() else null

    /** A tiny step every two seconds. Slower phones get the colour of the moment when the sky appears. */
    private fun follow() {
        removeCallbacks(again)
        if (!isAttachedToWindow || windowVisibility != VISIBLE) return
        if (isShown && width > 0) {
            paint(width, height)
            invalidate()
        }
        if (moves) postDelayed(again, if (wind == null) 2_000 else 40)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        follow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        follow()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(again)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = paint(w, h)

    private fun sky(colour: Int) = SkyColour.turn(context.getColor(colour), turned)

    private fun paint(w: Int, h: Int) {
        turned = SkyColour.turned()
        if (wind != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return wind.blow(w.toFloat(), h * reach)
        val (width, height) = w.toFloat() to h * reach
        val sky = intArrayOf(sky(R.color.sky_top), sky(R.color.sky_middle))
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
        val middle = sky(colour)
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

    override fun onDraw(canvas: Canvas) {
        if (wind != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) canvas.drawPaint(wind.paint) else paints.forEach(canvas::drawPaint)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private inner class Wind {
        private val shader = RuntimeShader(CLOUDS)
        val paint = Paint(Paint.DITHER_FLAG)

        fun blow(width: Float, height: Float) {
            shader.setFloatUniform("size", width, height)
            // Starts over after some hours, as large numbers would make it jerk.
            shader.setFloatUniform("time", SystemClock.uptimeMillis() % 7_200_000L / 1_000f)
            shader.setColorUniform("top", sky(R.color.sky_top))
            shader.setColorUniform("middle", sky(R.color.sky_middle))
            shader.setColorUniform("pale", sky(R.color.sky_pale))
            shader.setColorUniform("deep", sky(R.color.sky_deep))
            shader.setColorUniform("end", context.getColor(R.color.sheet))
            paint.shader = shader
        }
    }

    private companion object {
        /** Soft noise, bent by more soft noise: that is what makes it swirl like smoke instead of sliding by. */
        const val CLOUDS = """
            uniform float2 size;
            uniform float time;
            layout(color) uniform half4 top;
            layout(color) uniform half4 middle;
            layout(color) uniform half4 pale;
            layout(color) uniform half4 deep;
            layout(color) uniform half4 end;

            // Whole numbers only, so every graphics chip gets exactly the same. Otherwise edges show between the cells.
            float mixed(float n) { return mod((n * 34.0 + 1.0) * n, 289.0); }
            float chance(float2 cell) { return mixed(mixed(mod(cell.x, 289.0)) + mod(cell.y, 289.0)) / 289.0; }

            float soft(float2 p) {
                float2 cell = floor(p);
                float2 f = fract(p);
                f = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
                return mix(mix(chance(cell), chance(cell + float2(1, 0)), f.x),
                           mix(chance(cell + float2(0, 1)), chance(cell + float2(1, 1)), f.x), f.y);
            }

            float cloud(float2 p) {
                return soft(p) * 0.80 + soft(p * 1.9 + 7.1) * 0.20;
            }

            half4 main(float2 at) {
                float2 p = at / size;
                if (p.y > 0.66) return half4(end.rgb, 1);
                // The wind comes from the left, now a little stronger, now a little weaker.
                float2 q = float2(p.x * 1.05, p.y * 1.9) + 40.0;
                q.x -= time * 0.035 + 0.12 * sin(time * 0.11);
                float2 bend = float2(cloud(q + float2(0, time * 0.030)), cloud(q + float2(5.2, 1.3 - time * 0.024)));
                float c = cloud(q + 1.7 * (bend - 0.5) + float2(time * 0.012, 0));
                half3 colour = mix(top.rgb, middle.rgb, half(min(p.y / 0.7, 1.0)));
                colour = mix(colour, deep.rgb, deep.a * half(smoothstep(0.62, 0.18, c)));
                colour = mix(colour, pale.rgb, pale.a * half(smoothstep(0.42, 0.88, c)));
                float hide = smoothstep(0.24, 0.66, p.y);
                // A trace of noise hides the steps between colours that lie close together.
                float grain = (chance(floor(at)) - 0.5) / 160.0;
                return half4(mix(colour, end.rgb, half(hide)) + half3(grain * (1.0 - hide)), 1);
            }
        """
    }
}
