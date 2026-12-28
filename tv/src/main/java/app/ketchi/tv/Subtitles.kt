package app.ketchi.tv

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

/**
 * The movie's subtitles, in the phone app's soft look: white, a thin edge, a soft shadow and no box. They are always in the same
 * place, wherever the file wants them, and the player's buttons leave that place free.
 */
@UnstableApi
class SubtitlesView(context: Context) : View(context) {
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private var words: CharSequence = ""
    private var lines: StaticLayout? = null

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
        lines = null
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        lines = null
    }

    override fun onDraw(canvas: Canvas) {
        if (words.isEmpty() || width == 0) return
        val size = height * 0.056f
        val room = (width * 0.8f).toInt()
        paint.textSize = size
        val lines = lines ?: StaticLayout.Builder.obtain(words, 0, words.length, paint, room)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_BALANCED)
            .setLineSpacing(0f, 1.08f)
            .setUseLineSpacingFromFallbacks(true) // Thai, Burmese or Khmer are taller than Latin letters, and would be cut off
            .build().also { lines = it }
        canvas.translate((width - room) / 2f, height - context.dp(BOTTOM_DP).toFloat() - lines.height)
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = size * 0.07f
        paint.color = 0x66000000
        paint.setShadowLayer(size * 0.22f, 0f, size * 0.05f, 0xCC000000.toInt())
        lines.draw(canvas)
        paint.style = Paint.Style.FILL
        paint.clearShadowLayer()
        paint.color = Color.WHITE
        lines.draw(canvas)
    }

    private companion object {
        /** Just above the time. */
        const val BOTTOM_DP = 58
    }
}
