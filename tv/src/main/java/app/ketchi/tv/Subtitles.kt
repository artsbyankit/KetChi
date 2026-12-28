package app.ketchi.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.StyleSpan
import android.view.View
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import app.ketchi.SpokenWords

/**
 * The movie's subtitles, in the phone app's soft look: white, a thin edge, a soft shadow and no box. They are close to the lower
 * edge, wherever the file wants them, and below the picture if there is a black bar with room for all of them.
 */
@UnstableApi
class SubtitlesView(context: Context) : View(context) {
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private var words: CharSequence = ""
    private var lines: StaticLayout? = null

    /** How much of the screen's lower end is black, in pixels. */
    var bar = 0
        set(value) {
            if (value == field) return
            field = value
            lines = null // they may fit now, or no longer
            invalidate()
        }

    /** Whether words light up, see [SpokenWords]. */
    var lightsUp = false
        set(value) {
            field = value
            invalidate()
        }

    /** Where the movie is. */
    var clock = { 0L }
    private var began = 0L

    /** Above the time bar, while that is there. */
    var isLifted = false
        set(value) {
            if (value == field) return
            field = value
            lifting?.cancel()
            val end = if (value) 1f else 0f
            if (!Motion.on || words.isEmpty()) {
                lift = end
                return invalidate()
            }
            lifting = ValueAnimator.ofFloat(lift, end).setDuration(180).apply {
                addUpdateListener {
                    lift = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    private var lift = 0f
    private var lifting: ValueAnimator? = null

    /** From the lower edge of the screen to the lowest line. */
    private fun bottom(text: Int): Float {
        val usual = height * BOTTOM
        val room = (bar - text).toFloat()
        val rest = if (room >= height * LEAST) minOf(room, usual) else usual
        return rest + (maxOf(rest, context.dp(LIFTED_DP).toFloat()) - rest) * lift
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun show(cues: List<Cue>) {
        val all = SpannableStringBuilder()
        for (text in cues.mapNotNull(Cue::text).filter(CharSequence::isNotBlank)) {
            if (all.isNotEmpty()) all.append("\n")
            all.append(text)
        }
        // Italics may mean something. The file's own font, size and colours don't.
        for (span in all.getSpans(0, all.length, CharacterStyle::class.java)) if (span !is StyleSpan) all.removeSpan(span)
        if (all.toString() == words.toString()) return
        words = all
        began = clock()
        lines = null
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        lines = null
    }

    /** As large as usual, or a bit smaller if they then fit into the black bar instead of covering the picture. */
    private fun lay(room: Int): StaticLayout {
        for (part in FITTING) lay(room, height * SIZE * part).let { if (bar - it.height >= height * LEAST) return it }
        return lay(room, height * SIZE)
    }

    private fun lay(room: Int, size: Float): StaticLayout {
        paint.textSize = size
        return StaticLayout.Builder.obtain(words, 0, words.length, paint, room)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_BALANCED)
            .setLineSpacing(0f, 1.08f)
            .setUseLineSpacingFromFallbacks(true) // Thai, Burmese or Khmer are taller than Latin letters, and would be cut off
            .build()
    }

    override fun onDraw(canvas: Canvas) {
        if (words.isEmpty() || width == 0) return
        val room = (width * 0.8f).toInt()
        val lines = lines ?: lay(room).also { lines = it }
        val size = paint.textSize
        canvas.translate((width - room) / 2f, height - bottom(lines.height) - lines.height)
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = size * 0.07f
        paint.color = 0x66000000
        paint.setShadowLayer(size * 0.22f, 0f, size * 0.05f, 0xCC000000.toInt())
        lines.draw(canvas)
        paint.style = Paint.Style.FILL
        paint.clearShadowLayer()
        paint.color = Color.WHITE
        val lit = if (lightsUp) SpokenWords.after(clock() - began) else Float.MAX_VALUE
        if (lit >= words.length) return lines.draw(canvas)
        paint.alpha = SpokenWords.WAITING
        lines.draw(canvas)
        paint.alpha = 255
        SpokenWords.light(canvas, lines, lit)
        postInvalidateDelayed(40)
    }

    private companion object {
        const val SIZE = 0.056f
        val FITTING = listOf(1f, 0.87f, 0.75f)

        /** Shares of the screen's height. The user may still want 0.025. */
        const val BOTTOM = 0.05f

        /** In a black bar that is only just high enough, they may be closer to the edge than usual. */
        const val LEAST = 0.015f

        /** Just above the time. */
        const val LIFTED_DP = 58
    }
}
