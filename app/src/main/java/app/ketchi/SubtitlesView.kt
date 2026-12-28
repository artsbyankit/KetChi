package app.ketchi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.util.AttributeSet
import android.view.View
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi

/** How the subtitles look. The first one is what everybody starts with. */
enum class SubtitleLook(val title: Int, val detail: Int, val text: Int, val box: Int, val font: Typeface) {
    SOFT(R.string.look_soft, R.string.look_soft_text, Color.WHITE, Color.TRANSPARENT, Fonts.medium),
    CLOUD(R.string.look_cloud, R.string.look_cloud_text, Color.WHITE, 0x73101A2B, Fonts.medium),
    CREAM(R.string.look_cream, R.string.look_cream_text, 0xFFFFEFCF.toInt(), Color.TRANSPARENT, Fonts.serif),
    SKY(R.string.look_sky, R.string.look_sky_text, 0xFF141414.toInt(), 0xE6B9D2F5.toInt(), Fonts.medium),
}

private object Fonts {
    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val serif: Typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
}

/** [height] is how much of the screen's height a line takes. */
enum class SubtitleSize(val title: Int, val height: Float) {
    MEDIUM(R.string.size_medium, 0.056f),
    LARGE(R.string.size_large, 0.072f),
    SMALL(R.string.size_small, 0.044f),
}

/** Draws words the way the viewer likes them, in the middle and near the bottom. */
private class Lettering(private val look: SubtitleLook) {
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = look.font }
    private val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = look.box }

    /** Returns how tall it is. */
    fun draw(canvas: Canvas, words: CharSequence, size: Float, width: Int, bottom: Float): Int {
        paint.textSize = size
        val room = (width * 0.8f).toInt()
        if (room <= 0) return 0
        val lines = StaticLayout.Builder.obtain(words, 0, words.length, paint, room)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_BALANCED)
            .setLineSpacing(0f, 1.08f)
                .setUseLineSpacingFromFallbacks(true)
            .build()
        canvas.save()
        canvas.translate((width - room) / 2f, bottom - lines.height)
        if (look.box != Color.TRANSPARENT) {
            val left = (0 until lines.lineCount).minOf(lines::getLineLeft) - size * 0.6f
            val right = (0 until lines.lineCount).maxOf(lines::getLineRight) + size * 0.6f
            val round = size * 0.6f
            canvas.drawRoundRect(left, -size * 0.25f, right, lines.height + size * 0.25f, round, round, box)
        } else {
            // A thin edge and a soft shadow, so it can be read on snow as well.
            paint.style = Paint.Style.STROKE
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = size * 0.07f
            paint.color = 0x66000000
            paint.setShadowLayer(size * 0.22f, 0f, size * 0.05f, 0xCC000000.toInt())
            lines.draw(canvas)
            paint.style = Paint.Style.FILL
            paint.clearShadowLayer()
        }
        paint.color = look.text
        lines.draw(canvas)
        canvas.restore()
        return lines.height
    }
}

/** The movie's subtitles. They stay on the screen, even where the picture is cut off. */
@UnstableApi
class SubtitlesView(context: Context, attrs: AttributeSet) : View(context, attrs) {
    private var lettering = Lettering(SubtitleLook.SOFT)
    private var size = SubtitleSize.MEDIUM
    private var words: CharSequence = ""

    /** Another language, from [SecondSubtitles]. */
    var second: String = ""
        set(value) {
            if (value == field) return
            field = value
            invalidate()
        }

    fun dress(look: SubtitleLook, size: SubtitleSize) {
        lettering = Lettering(look)
        this.size = size
        invalidate()
    }

    /** Shows the ordinary ones. Returns the others: pictures, and words with a place of their own. */
    fun show(cues: List<Cue>): List<Cue> {
        val (ordinary, special) = cues.partition { it.text != null && it.isAtBottom() }
        words = plain(android.text.TextUtils.concat(
            *ordinary.flatMapIndexed { i, cue -> if (i == 0) listOf(cue.text) else listOf("\n", cue.text) }.toTypedArray(),
        ) ?: "")
        invalidate()
        return special
    }

    /** Keeps bold and italics, but not the file's own font, size and colours: the viewer chose those. */
    private fun plain(words: CharSequence): CharSequence {
        val text = SpannableString(words)
        for (span in text.getSpans(0, text.length, CharacterStyle::class.java)) {
            if (span !is StyleSpan && span !is UnderlineSpan) text.removeSpan(span)
        }
        return text
    }

    private fun Cue.isAtBottom() = verticalType == Cue.TYPE_UNSET && when {
        line == Cue.DIMEN_UNSET -> true
        lineType == Cue.LINE_TYPE_NUMBER -> line == -1f
        else -> line >= 0.85f && (position == Cue.DIMEN_UNSET || position in 0.45f..0.55f)
    }

    override fun onDraw(canvas: Canvas) {
        var bottom = height * 0.93f
        val tall = height * size.height
        // The second language is smaller and below, so the eye finds the first one where it always is.
        if (second.isNotBlank()) bottom -= lettering.draw(canvas, second, tall * 0.8f, width, bottom) + tall * 0.55f
        if (words.isNotBlank()) lettering.draw(canvas, words, tall, width, bottom)
    }

    companion object {
        /** A small example of a look. */
        fun example(context: Context, look: SubtitleLook, size: SubtitleSize): Bitmap {
            val picture = Bitmap.createBitmap(448, 256, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(picture)
            val sky = Paint()
            sky.shader = LinearGradient(
                0f, 0f, 448f, 256f, context.getColor(R.color.sky_top), context.getColor(R.color.blue), Shader.TileMode.CLAMP,
            )
            canvas.drawPaint(sky)
            val height = 256 * size.height * 4
            Lettering(look).draw(canvas, context.getString(R.string.look_example), height, 448, 128 + height * 0.6f)
            return picture
        }
    }
}
