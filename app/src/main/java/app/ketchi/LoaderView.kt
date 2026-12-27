package app.ketchi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The one shape in the middle of the player. It is the play button, the pause button and the
 * loader, and melts from one into the next. The real button lies underneath and takes the taps.
 *
 * As a loader it turns while it morphs between a star, a clover, an egg, a flower and more;
 * brand/ketchi-loader.svg is the same animation. Those outlines come from res/raw/loader.bin.
 */
class LoaderView(context: Context, attrs: AttributeSet?) : View(context, attrs), ViewTreeObserver.OnPreDrawListener {
    enum class Shape { PLAY, PAUSE, LOADING }

    /** The shape comes and goes with these controls, and also shows by itself while loading. */
    var controls: View? = null

    private val density = resources.displayMetrics.density
    private val frames: Int
    private val points: Int
    private val seconds: Float
    private val fullTurn: Float
    private val turns: FloatArray

    /** Distances from the middle, frame after frame, where 1 is the largest. */
    private val outlines: FloatArray

    init {
        val data = ByteBuffer.wrap(resources.openRawResource(R.raw.loader).use { it.readBytes() })
        frames = data.short.toInt()
        points = data.short.toInt()
        seconds = data.float
        fullTurn = data.float
        turns = FloatArray(frames)
        outlines = FloatArray(frames * points)
        for (frame in 0 until frames) {
            turns[frame] = (data.short.toInt() and 0xFFFF) / 20f
            for (point in 0 until points) {
                outlines[frame * points + point] = (data.get().toInt() and 0xFF) / 3f / LARGEST
            }
        }
    }

    /**
     * Every shape is a right and a left half with the same number of points, each from top to
     * bottom. The halves touch in the middle, except in the pause sign, where they are the bars.
     */
    private val play = playShape()
    private val pause = pauseShape()
    private val loading = FloatArray(SIZE)
    private val from = play.copyOf()
    private val drawn = play.copyOf()

    private var shape = Shape.PLAY
    private var changedAt = 0L
    private var position = 0f
    private var drawnAt = 0L

    /** How visible the shape is by itself, without the controls. */
    private var own = 0f
    private var ownUntil = 0L

    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.white)
        setShadowLayer(10 * density, 0f, 0f, 0x59000000) // to stand out in bright scenes
    }

    init {
        alpha = 0f
    }

    /** Asking for the same shape again is fine. */
    fun show(new: Shape) {
        if (new == shape) return
        val now = System.nanoTime()
        drawn.copyInto(from)
        // After loading, the shape stays until it has become the button again.
        if (shape == Shape.LOADING) ownUntil = now + STAY_NS
        // If the button was already there, it stays when the controls go.
        if (new == Shape.LOADING) own = max(own, alpha)
        shape = new
        changedAt = now
        invalidate()
    }

    /** For the next movie. */
    fun reset() {
        shape = Shape.PLAY
        changedAt = 0
        own = 0f
        ownUntil = 0
        play.copyInto(drawn)
        alpha = 0f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(this)
        super.onDetachedFromWindow()
    }

    /** Runs before each frame of the whole screen, so the shape fades exactly with the controls. */
    override fun onPreDraw(): Boolean {
        val controls = controls
        val shown = if (controls != null && controls.isShown) controls.alpha else 0f
        val visible = max(shown, own)
        if (visible != alpha) alpha = visible
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        val passed = if (drawnAt == 0L) 0f else min((now - drawnAt) / 1e9f, 0.1f)
        drawnAt = now

        val alone = shape == Shape.LOADING || now < ownUntil
        own = (own + (if (alone) passed else -passed) / FADE_SECONDS).coerceIn(0f, 1f)

        if (shape == Shape.LOADING) {
            position = (position + passed) % seconds
            turnLoader()
        }
        val target = when (shape) {
            Shape.PLAY -> play
            Shape.PAUSE -> pause
            Shape.LOADING -> loading
        }
        val progress = min((now - changedAt) / 1e9f / MORPH_SECONDS, 1f)
        val part = EASE.getInterpolation(progress)
        for (i in 0 until SIZE) drawn[i] = from[i] + (target[i] - from[i]) * part

        path.rewind()
        for (point in 0 until HALF) addPoint(point, point == 0)
        path.close()
        // The other way round, so that both halves turn the same way and may overlap.
        for (point in SIZE / 2 - 1 downTo HALF) addPoint(point, point == SIZE / 2 - 1)
        path.close()
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.drawPath(path, paint)
        canvas.restore()

        if (shape == Shape.LOADING || progress < 1f || own > 0f) invalidate() else drawnAt = 0
    }

    private fun addPoint(point: Int, first: Boolean) {
        // Half a pixel past the middle, so no line shows between the halves.
        val x = drawn[2 * point] + if (point < HALF) -0.5f else 0.5f
        val y = drawn[2 * point + 1]
        if (first) path.moveTo(x, y) else path.lineTo(x, y)
    }

    private fun turnLoader() {
        val exact = position / seconds * frames
        val frame = exact.toInt().coerceAtMost(frames - 1)
        val next = (frame + 1) % frames
        val part = exact - frame
        val turn = turns[frame] + ((if (next == 0) fullTurn else turns[next]) - turns[frame]) * part
        fun distance(point: Int): Float {
            val before = outlines[frame * points + point]
            return before + (outlines[next * points + point] - before) * part
        }
        fill(loading) { angle ->
            val around = (angle / (2 * PI) - turn / 360).let { it - floor(it) } * points
            val point = around.toInt() % points
            val rest = (around - around.toInt()).toFloat()
            val here = distance(point)
            LOADER_RADIUS * density * (here + (distance((point + 1) % points) - here) * rest)
        }
    }

    /** Fills both halves of a shape by its distance from the middle in each direction. */
    private inline fun fill(shape: FloatArray, distance: (Double) -> Float) {
        for (point in 0 until 2 * HALF) {
            val down = PI * (point % HALF) / (HALF - 1) - PI / 2
            val angle = if (point < HALF) down else PI - down
            val far = distance(angle)
            shape[2 * point] = (far * cos(angle)).toFloat()
            shape[2 * point + 1] = (far * sin(angle)).toFloat()
        }
    }

    /** A triangle with round corners: a smaller one, with a circle around each corner. */
    private fun playShape(): FloatArray {
        val corners = arrayOf(-3.2 to -7.0, 7.4 to 0.0, -3.2 to 7.0)
        val outline = buildList {
            for (step in 0 until 360) {
                val angle = 2 * PI * step / 360
                val x = cos(angle)
                val y = sin(angle)
                // The corner that lies furthest this way.
                val corner = corners.maxBy { it.first * x + it.second * y }
                add(corner.first + CORNER * x to corner.second + CORNER * y)
            }
        }
        val shape = FloatArray(SIZE)
        fill(shape) { angle ->
            val x = cos(angle)
            val y = sin(angle)
            var far = 0.0
            for (i in outline.indices) {
                val (ax, ay) = outline[i]
                val (bx, by) = outline[(i + 1) % outline.size]
                // Where the line from the middle crosses this side.
                val across = x * (by - ay) - y * (bx - ax)
                if (across == 0.0) continue
                val out = (ax * (by - ay) - ay * (bx - ax)) / across
                val along = (ax * y - ay * x) / across
                if (out > 0 && along in -1e-9..1.0 + 1e-9) far = max(far, out)
            }
            (far * ICON * density).toFloat()
        }
        return shape
    }

    private fun pauseShape(): FloatArray {
        val shape = FloatArray(SIZE)
        val cap = HALF / 3
        for (point in 0 until HALF) {
            // Over the top from the inside, down the outside, and back in below.
            val top = min(point, cap - 1)
            val bottom = max(point - (HALF - cap), 0)
            val angle = PI + PI / 2 * 2 * top / (cap - 1) + PI * bottom / (cap - 1)
            val side = ((point - cap + 1f) / (HALF - 2 * cap + 1)).coerceIn(0f, 1f)
            val x = (4 + BAR * cos(angle)) * ICON * density
            val y = (-6.4 + 12.8 * side + BAR * sin(angle)) * ICON * density
            shape[2 * point] = x.toFloat()
            shape[2 * point + 1] = y.toFloat()
            shape[2 * (HALF + point)] = -x.toFloat()
            shape[2 * (HALF + point) + 1] = y.toFloat()
        }
        return shape
    }

    private companion object {
        const val LARGEST = 72f
        const val HALF = 72
        const val SIZE = 4 * HALF
        const val LOADER_RADIUS = 27f
        const val ICON = 2.5
        const val CORNER = 1.5
        const val BAR = 1.7
        const val MORPH_SECONDS = 0.45f
        const val FADE_SECONDS = 0.3f
        const val STAY_NS = 700_000_000L
        val EASE = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    }
}
